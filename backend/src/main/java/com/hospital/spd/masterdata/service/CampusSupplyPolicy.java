package com.hospital.spd.masterdata.service;

/** Shared SQL for warehouse setup, authorized choices and locked business transitions. */
public final class CampusSupplyPolicy {
    private CampusSupplyPolicy() {}

    public static final String SOURCE = """
            JOIN campus sc ON sc.campus_name=source.campus_name AND sc.deleted=0 AND sc.status=1
              AND TRIM(sc.campus_name)<>'' AND source.status=1 AND source.deleted=0
              AND (source.warehouse_type='central' OR source.warehouse_type LIKE '%一级%' OR source.warehouse_type LIKE '%中心%')
              AND (source.dept_id IS NULL OR EXISTS (
                  SELECT 1 FROM sys_dept owner_dept WHERE owner_dept.dept_id=source.dept_id
                    AND owner_dept.campus_name=source.campus_name AND owner_dept.deleted=0 AND owner_dept.status=1))
            """;

    // ca identifies the current receiving campus. A warehouse grant also pins the department.
    public static String allowed(boolean lock) {
        return """
                AND sc.institution_code=ca.institution_code
                AND (sc.campus_id=ca.campus_id OR (
                    (target.warehouse_type='department' OR target.warehouse_type LIKE '%二级%'
                     OR target.warehouse_type LIKE '%三级%' OR target.warehouse_type LIKE '%科室库%')
                    AND EXISTS (
                    SELECT 1 FROM campus_supply_grant g
                    WHERE g.source_warehouse_id=source.warehouse_id AND g.source_campus_id=sc.campus_id
                      AND g.target_campus_id=ca.campus_id AND g.revoked_at IS NULL
                      AND CURRENT_DATE BETWEEN g.valid_from AND g.valid_until
                      AND (g.target_dept_id IS NULL OR g.target_dept_id=target.dept_id)
                      AND (g.target_warehouse_id IS NULL OR g.target_warehouse_id=target.warehouse_id)
                """ + (lock ? " FOR SHARE" : "") + "))) ";
    }
}
