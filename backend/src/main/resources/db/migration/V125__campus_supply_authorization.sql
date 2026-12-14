-- No grants are inferred from historical warehouse or delivery records.
CREATE TABLE campus_supply_grant (
    grant_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    source_warehouse_id BIGINT UNSIGNED NOT NULL,
    source_campus_id BIGINT UNSIGNED NOT NULL,
    target_campus_id BIGINT UNSIGNED NOT NULL,
    scope_type VARCHAR(16) NOT NULL COMMENT 'campus/department/warehouse',
    target_dept_id BIGINT UNSIGNED NULL,
    target_warehouse_id BIGINT UNSIGNED NULL,
    valid_from DATE NOT NULL,
    valid_until DATE NOT NULL,
    approval_ref VARCHAR(200) NOT NULL COMMENT '审批依据',
    created_by BIGINT UNSIGNED NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    revoked_by BIGINT UNSIGNED NULL,
    revoked_at DATETIME NULL,
    INDEX idx_supply_route (source_warehouse_id, target_campus_id, revoked_at, valid_until),
    CHECK (source_campus_id <> target_campus_id AND valid_from <= valid_until),
    CHECK ((scope_type='campus' AND target_dept_id IS NULL AND target_warehouse_id IS NULL)
        OR (scope_type='department' AND target_dept_id IS NOT NULL AND target_warehouse_id IS NULL)
        OR (scope_type='warehouse' AND target_dept_id IS NOT NULL AND target_warehouse_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='跨院区申领配送授权';

INSERT INTO sys_permission (parent_id,perm_name,perm_code,perm_type,sort_order,status,deleted)
SELECT perm_id,'跨院区供货授权','warehouse-location-management:authorize',2,285,1,0
FROM sys_permission WHERE perm_code='warehouse-location-management' AND deleted=0;

INSERT INTO sys_role_perm (role_id,perm_id)
SELECT r.role_id,p.perm_id FROM sys_role r JOIN sys_permission p ON p.perm_code='warehouse-location-management:authorize'
WHERE r.role_code IN ('admin','ROLE_ADMIN') AND r.deleted=0;
