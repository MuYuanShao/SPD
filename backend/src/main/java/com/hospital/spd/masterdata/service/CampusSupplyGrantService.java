package com.hospital.spd.masterdata.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.masterdata.CampusSupplyGrantRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Map;

@Service
public class CampusSupplyGrantService {
    private final JdbcTemplate jdbc;
    private final OperatorContextProvider operator;
    private final AuditLogService audit;

    public CampusSupplyGrantService(JdbcTemplate jdbc, OperatorContextProvider operator, AuditLogService audit) {
        this.jdbc = jdbc;
        this.operator = operator;
        this.audit = audit;
    }

    private static final String RECEIVERS = """
            FROM sys_dept d JOIN campus ca ON ca.campus_name=d.campus_name
              AND ca.deleted=0 AND ca.status=1 AND TRIM(ca.campus_name)<>''
              AND d.status=1 AND d.deleted=0
            """;
    private static final String WAREHOUSES = """
            JOIN warehouse w ON w.dept_id=d.dept_id AND w.campus_name=d.campus_name
              AND w.status=1 AND w.deleted=0
              AND (w.warehouse_type='department' OR w.warehouse_type LIKE '%二级%'
                OR w.warehouse_type LIKE '%三级%' OR w.warehouse_type LIKE '%科室库%')
            """;

    public Map<String, Object> options() {
        return Map.of("sources", jdbc.queryForList("""
                SELECT source.warehouse_id AS id, source.warehouse_code AS code, source.warehouse_name AS name,
                       sc.campus_id AS campusId, sc.campus_name AS campus FROM warehouse source
                """ + CampusSupplyPolicy.SOURCE + " ORDER BY sc.campus_id, source.warehouse_id"),
                "campuses", jdbc.queryForList("""
                SELECT campus_id AS id, campus_name AS name FROM campus
                WHERE status=1 AND deleted=0 AND TRIM(campus_name)<>'' ORDER BY sort_order,campus_id
                """),
                "departments", jdbc.queryForList("""
                SELECT d.dept_id AS id, d.dept_name AS name, d.dept_code AS code, ca.campus_id AS campusId
                """ + RECEIVERS + " ORDER BY d.dept_code"),
                "warehouses", jdbc.queryForList("""
                SELECT w.warehouse_id AS id, w.warehouse_name AS name, w.warehouse_code AS code, d.dept_id AS deptId
                """ + RECEIVERS + WAREHOUSES + " ORDER BY w.warehouse_code"));
    }

    public Map<String, Object> list(PageRequest page) {
        var rows = jdbc.queryForList("""
                SELECT g.grant_id AS id, sc.campus_name AS sourceCampus, src.warehouse_name AS sourceName,
                       src.warehouse_code AS sourceCode, ca.campus_name AS targetCampus,
                       g.scope_type AS scope, d.dept_name AS department, w.warehouse_name AS warehouse,
                       g.valid_from AS validFrom, g.valid_until AS validUntil, g.approval_ref AS approvalRef,
                       CASE WHEN g.revoked_at IS NOT NULL THEN '已撤销'
                            WHEN CURRENT_DATE > g.valid_until THEN '已到期'
                            WHEN CURRENT_DATE < g.valid_from THEN '未生效'
                            WHEN live.warehouse_id IS NULL OR ca.deleted<>0 OR ca.status<>1
                              OR (g.target_dept_id IS NOT NULL AND NOT EXISTS (
                                  SELECT 1 FROM sys_dept td WHERE td.dept_id=g.target_dept_id AND td.status=1
                                    AND td.deleted=0 AND td.campus_name=ca.campus_name))
                              OR (g.target_warehouse_id IS NOT NULL AND NOT EXISTS (
                                  SELECT 1 FROM warehouse tw WHERE tw.warehouse_id=g.target_warehouse_id AND tw.status=1
                                    AND tw.deleted=0 AND tw.dept_id=g.target_dept_id AND tw.campus_name=ca.campus_name))
                              THEN '归属异常'
                            ELSE '生效中' END AS state
                FROM campus_supply_grant g
                JOIN warehouse src ON src.warehouse_id=g.source_warehouse_id
                JOIN campus sc ON sc.campus_id=g.source_campus_id
                JOIN campus ca ON ca.campus_id=g.target_campus_id
                LEFT JOIN sys_dept d ON d.dept_id=g.target_dept_id
                LEFT JOIN warehouse w ON w.warehouse_id=g.target_warehouse_id
                LEFT JOIN (SELECT source.warehouse_id, sc.campus_id FROM warehouse source
                """ + CampusSupplyPolicy.SOURCE + """
                ) live ON live.warehouse_id=g.source_warehouse_id AND live.campus_id=g.source_campus_id
                ORDER BY g.grant_id DESC LIMIT ? OFFSET ?
                """, page.size(), page.offset());
        return PageResponse.of(rows, jdbc.queryForObject("SELECT COUNT(*) FROM campus_supply_grant", Long.class), page);
    }

    @Transactional
    public long create(CampusSupplyGrantRequest r) {
        boolean validScope = switch (r.scope()) {
            case "campus" -> r.targetDeptId() == null && r.targetWarehouseId() == null;
            case "department" -> r.targetDeptId() != null && r.targetWarehouseId() == null;
            case "warehouse" -> r.targetDeptId() != null && r.targetWarehouseId() != null;
            default -> false;
        };
        if (!validScope) throw new IllegalArgumentException("授权范围与所选科室、库房不一致");
        if (r.sourceCampusId().equals(r.targetCampusId())) throw new IllegalArgumentException("同院区供货无需授权");
        if (r.validFrom().isAfter(r.validUntil()) || r.validUntil().isBefore(
                jdbc.queryForObject("SELECT CURRENT_DATE", LocalDate.class))) {
            throw new IllegalArgumentException("授权结束日期不得早于开始日期或今天");
        }
        // Serialize overlapping grants on the same supplying warehouse.
        if (jdbc.queryForList("SELECT source.warehouse_id FROM warehouse source " + CampusSupplyPolicy.SOURCE
                + " WHERE source.warehouse_id=? AND sc.campus_id=? FOR UPDATE",
                Long.class, r.sourceWarehouseId(), r.sourceCampusId()).isEmpty()) {
            throw new IllegalArgumentException("供货库已停用、院区归属异常或不是一级库");
        }
        boolean targetValid = switch (r.scope()) {
            case "campus" -> !jdbc.queryForList("""
                    SELECT campus_id FROM campus WHERE campus_id=? AND status=1 AND deleted=0
                      AND TRIM(campus_name)<>'' FOR SHARE
                    """, Long.class, r.targetCampusId()).isEmpty();
            case "department" -> !jdbc.queryForList("SELECT d.dept_id " + RECEIVERS
                    + " WHERE ca.campus_id=? AND d.dept_id=? FOR SHARE", Long.class,
                    r.targetCampusId(), r.targetDeptId()).isEmpty();
            default -> !jdbc.queryForList("SELECT w.warehouse_id " + RECEIVERS + WAREHOUSES
                    + " WHERE ca.campus_id=? AND d.dept_id=? AND w.warehouse_id=? FOR SHARE", Long.class,
                    r.targetCampusId(), r.targetDeptId(), r.targetWarehouseId()).isEmpty();
        };
        if (!targetValid) throw new IllegalArgumentException("收货院区、科室或库房不可用或归属不符");
        if (!jdbc.queryForList("""
                SELECT grant_id FROM campus_supply_grant WHERE source_warehouse_id=? AND source_campus_id=?
                  AND target_campus_id=? AND revoked_at IS NULL AND valid_from<=? AND valid_until>=?
                  AND (target_dept_id IS NULL OR ? IS NULL OR target_dept_id=?)
                  AND (target_warehouse_id IS NULL OR ? IS NULL OR target_warehouse_id=?)
                LIMIT 1 FOR UPDATE
                """, Long.class, r.sourceWarehouseId(), r.sourceCampusId(), r.targetCampusId(),
                r.validUntil(), r.validFrom(), r.targetDeptId(), r.targetDeptId(),
                r.targetWarehouseId(), r.targetWarehouseId()).isEmpty()) {
            throw new IllegalArgumentException("已有授权覆盖该范围和时段，请核对后再提交");
        }
        jdbc.update("""
                INSERT INTO campus_supply_grant(source_warehouse_id, source_campus_id, target_campus_id,
                    scope_type, target_dept_id, target_warehouse_id, valid_from, valid_until, approval_ref, created_by)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, r.sourceWarehouseId(), r.sourceCampusId(), r.targetCampusId(), r.scope(),
                r.targetDeptId(), r.targetWarehouseId(), r.validFrom(), r.validUntil(),
                r.approvalRef().trim(), operator.current().userId());
        long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        audit.record("campus_supply_grant", "create", id, String.valueOf(id), "新增跨院区供货授权");
        return id;
    }

    @Transactional
    public void revoke(long id) {
        int updated = jdbc.update("""
                UPDATE campus_supply_grant SET revoked_at=NOW(), revoked_by=?
                WHERE grant_id=? AND revoked_at IS NULL AND valid_until>=CURRENT_DATE
                """, operator.current().userId(), id);
        if (updated != 1) throw new IllegalArgumentException("授权不存在、已撤销或已到期");
        audit.record("campus_supply_grant", "revoke", id, String.valueOf(id), "撤销跨院区供货授权");
    }
}
