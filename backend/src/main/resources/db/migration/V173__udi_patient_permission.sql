INSERT INTO sys_permission(parent_id,perm_name,perm_code,perm_type,path,sort_order,status,deleted)
VALUES (0,'UDI追溯患者信息','udi-traceability:patient',2,NULL,41,1,0)
ON DUPLICATE KEY UPDATE status=1,deleted=0;

INSERT IGNORE INTO sys_role_perm(role_id,perm_id)
SELECT r.role_id,p.perm_id FROM sys_role r JOIN sys_permission p ON p.perm_code='udi-traceability:patient'
WHERE r.role_code='admin' AND r.deleted=0 AND r.status=1;
