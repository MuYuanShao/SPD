package com.hospital.spd.supplychain.service;

import com.hospital.spd.masterdata.service.CampusSupplyPolicy;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

/** Require a live local route or an explicit, current supply grant. History remains readable. */
public final class RequisitionRoute {
    private RequisitionRoute() {}

    private static final String SOURCE_JOIN = " JOIN warehouse source ON source.warehouse_id <> target.warehouse_id "
            + CampusSupplyPolicy.SOURCE;
    static final String SOURCE = SOURCE_JOIN + CampusSupplyPolicy.allowed(false);

    static final String TARGET = """
              JOIN sys_dept sd ON sd.dept_id = target.dept_id AND sd.campus_name = target.campus_name
               AND sd.status = 1 AND sd.deleted = 0
              JOIN campus ca ON ca.campus_name = target.campus_name AND TRIM(ca.campus_name) <> ''
               AND ca.status = 1 AND ca.deleted = 0 AND target.status = 1 AND target.deleted = 0
            """;

    private static final String SAVED_TARGET = """
              JOIN warehouse target ON target.warehouse_id = dr.warehouse_id
              JOIN sys_dept recipient ON recipient.dept_id=dr.dept_id AND recipient.status=1 AND recipient.deleted=0
               AND recipient.campus_name=target.campus_name
            """ + TARGET + SOURCE_JOIN + """
               AND source.warehouse_id = dr.source_warehouse_id
               AND (target.dept_id=dr.dept_id OR (
                    source.campus_name=target.campus_name
                    AND EXISTS (SELECT 1 FROM department_requisition_item line WHERE line.requisition_id=dr.requisition_id)
                    AND NOT EXISTS (
                        SELECT 1 FROM department_requisition_item line
                         WHERE line.requisition_id=dr.requisition_id AND NOT EXISTS (
                            SELECT 1 FROM department_warehouse_catalog binding
                             WHERE binding.dept_id=dr.dept_id AND binding.warehouse_id=target.warehouse_id
                               AND binding.product_id=line.product_id AND binding.status=1 AND binding.deleted=0
                               AND binding.source_type='manual'))))
            """;
    static final String JOINS = SAVED_TARGET + CampusSupplyPolicy.allowed(false);

    /** Mobile task queries use r for the outer requisition and retain completed history. */
    public static final String MOBILE_ELIGIBLE = "EXISTS (SELECT 1 FROM department_requisition dr "
            + JOINS + " WHERE dr.requisition_id = r.requisition_id)";

    static Long resolveSource(JdbcTemplate jdbc, Long targetId, Long requestedId) {
        String sql = "SELECT source.warehouse_id FROM warehouse target " + TARGET + SOURCE
                + " WHERE target.warehouse_id = ?";
        List<Long> ids = requestedId == null
                ? jdbc.queryForList(sql, Long.class, targetId)
                : jdbc.queryForList(sql + " AND source.warehouse_id = ?", Long.class, targetId, requestedId);
        return uniqueSource(ids, requestedId);
    }

    static Long lockSource(JdbcTemplate jdbc, Long targetId, Long deptId, Long requestedId) {
        String sql = "SELECT source.warehouse_id FROM warehouse target " + TARGET + SOURCE_JOIN
                + CampusSupplyPolicy.allowed(true) + " WHERE target.warehouse_id = ? AND target.dept_id = ?";
        List<Long> ids = requestedId == null
                ? jdbc.queryForList(sql + " FOR SHARE", Long.class, targetId, deptId)
                : jdbc.queryForList(sql + " AND source.warehouse_id = ? FOR SHARE", Long.class, targetId, deptId, requestedId);
        return uniqueSource(ids, requestedId);
    }

    private static Long uniqueSource(List<Long> ids, Long requestedId) {
        if (requestedId == null && ids.isEmpty()) throw new IllegalArgumentException("没有可用的本院区或跨院区授权供货库房");
        if (requestedId == null && ids.size() > 1) throw new IllegalArgumentException("存在多个可用供货库房，请选择供货库房（sourceWarehouseId）");
        if (ids.size() != 1) throw new IllegalArgumentException("请选择启用的本院区供货库或有效授权的跨院区供货库");
        return ids.get(0);
    }

    static Map<String, Object> lock(JdbcTemplate jdbc, String requisitionNo) {
        List<Map<String, Object>> routes = jdbc.queryForList("""
                SELECT dr.source_warehouse_id AS sourceWarehouseId, dr.warehouse_id AS destinationWarehouseId,
                       dr.dept_id AS deptId, source.warehouse_name AS sourceWarehouseName
                  FROM department_requisition dr
                """ + SAVED_TARGET + CampusSupplyPolicy.allowed(true) + " WHERE dr.requisition_no = ? FOR UPDATE", requisitionNo);
        if (routes.size() != 1) throw new IllegalArgumentException("科室与收货库须同属启用院区，供货库须同院区或具备有效跨院区授权");
        return routes.get(0);
    }
}
