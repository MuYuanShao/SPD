-- Opt-in only. No role assignment or access to the detailed cockpit.
INSERT INTO sys_permission(parent_id,perm_name,perm_code,perm_type,path,sort_order)
VALUES (0,'运营只读大屏','operation-display',1,'/features/operation-display',61);

INSERT INTO sys_permission(parent_id,perm_name,perm_code,perm_type,path,sort_order)
SELECT perm_id,'查看脱敏大屏','operation-display:read',2,NULL,1
FROM sys_permission WHERE perm_code='operation-display';
