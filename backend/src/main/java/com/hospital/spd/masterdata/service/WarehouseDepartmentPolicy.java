package com.hospital.spd.masterdata.service;

import com.hospital.spd.masterdata.WarehouseUpsertRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

import static com.hospital.spd.common.SqlHelper.isBlank;

/** Resolves and validates the single department owner of a warehouse. */
@Service
public class WarehouseDepartmentPolicy {

    private final JdbcTemplate jdbcTemplate;

    public WarehouseDepartmentPolicy(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Long resolveDepartmentId(WarehouseUpsertRequest request) {
        String deptCode = trimToNull(request.deptCode());
        String deptName = trimToNull(request.deptName());
        if (deptCode != null) {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                    SELECT dept_id, dept_name
                      FROM sys_dept
                     WHERE dept_code = ? AND deleted = 0 AND status = 1
                    """, deptCode);
            if (rows.isEmpty()) {
                throw new IllegalArgumentException("科室不存在、已停用或已删除");
            }
            String actualName = String.valueOf(rows.get(0).get("dept_name"));
            if (deptName != null && !actualName.equals(deptName)) {
                throw new IllegalArgumentException("科室编码与科室名称不匹配");
            }
            return ((Number) rows.get(0).get("dept_id")).longValue();
        }

        if (deptName == null) {
            if (requiresDepartment(request.warehouseType())) {
                throw new IllegalArgumentException("二级库、三级库和科室库必须关联有效科室");
            }
            return null;
        }

        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT dept_id FROM sys_dept WHERE dept_name = ? AND deleted = 0 AND status = 1",
                Long.class, deptName);
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("科室不存在、已停用或已删除");
        }
        if (ids.size() > 1) {
            throw new IllegalArgumentException("科室名称不唯一，请使用科室编码");
        }
        return ids.get(0);
    }

    public static boolean requiresDepartment(String warehouseType) {
        if (isBlank(warehouseType)) {
            return false;
        }
        String type = warehouseType.trim();
        return "department".equalsIgnoreCase(type) || type.contains("二级") || type.contains("三级") || type.contains("科室库");
    }

    static void requireActiveCampus(JdbcTemplate jdbcTemplate, String campusName) {
        if (isBlank(campusName)) throw new IllegalArgumentException("请选择所属院区");
        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM campus WHERE campus_name = ? AND deleted = 0 AND status = 1
                """, Long.class, campusName.trim());
        if (count == null || count != 1) throw new IllegalArgumentException("所属院区不存在、已停用或名称不唯一");
    }

    static void requireReceivingWarehouseSetup(JdbcTemplate jdbcTemplate, Long deptId, String campusName,
                                               String warehouseCode) {
        if (deptId == null) throw new IllegalArgumentException("二级库、三级库和科室库必须关联有效科室");
        requireSameCampus(jdbcTemplate, deptId, campusName);
        Long supplyCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM warehouse source
                JOIN campus ca ON ca.campus_name=? AND ca.deleted=0 AND ca.status=1
                JOIN (SELECT ? AS dept_id, 'department' AS warehouse_type,
                       (SELECT warehouse_id FROM warehouse WHERE warehouse_code=? AND deleted=0) AS warehouse_id) target ON TRUE
                """ + CampusSupplyPolicy.SOURCE + CampusSupplyPolicy.allowed(false) + " WHERE source.warehouse_code <> ?",
                Long.class, campusName, deptId, warehouseCode, warehouseCode);
        if (supplyCount == null || supplyCount == 0) {
            throw new IllegalArgumentException("请先在所属院区建立并启用一级库或中心库，或取得跨院区供货授权");
        }
    }

    static void requireSameCampus(JdbcTemplate jdbcTemplate, Long deptId, String campusName) {
        Long departmentCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM sys_dept
                 WHERE dept_id = ? AND campus_name = ? AND deleted = 0 AND status = 1
                """, Long.class, deptId, campusName);
        if (departmentCount == null || departmentCount != 1) {
            throw new IllegalArgumentException("库房必须与关联科室属于同一院区，请先维护科室所属院区");
        }
    }

    private static String trimToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }
}
