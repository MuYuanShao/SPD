-- Keep the existing approval-flow role eligible without granting it creation or picking actions.
INSERT IGNORE INTO sys_role_perm (role_id, perm_id)
SELECT r.role_id, p.perm_id
  FROM sys_role r
  JOIN sys_permission p ON p.perm_code IN (
    'department-requisition', 'department-requisition:read', 'department-requisition:approve',
    'purchase-management', 'purchase-order:read', 'purchase-order:approve', 'purchase-order:reject',
    'receiving-acceptance', 'receiving-order:read', 'receiving-order:approve', 'receiving-order:reject'
  )
 WHERE r.role_code = 'approver' AND r.deleted = 0
   AND p.status = 1 AND p.deleted = 0;

DELETE rp FROM sys_role_perm rp
JOIN sys_role r ON r.role_id = rp.role_id
JOIN sys_permission p ON p.perm_id = rp.perm_id
WHERE (r.role_code IN ('dept_user', 'doctor') AND p.perm_code = 'department-requisition:approve')
   OR (r.role_code = 'purchaser' AND p.perm_code IN ('purchase-order:approve', 'purchase-order:reject'))
   OR (r.role_code IN ('purchaser', 'warehouse') AND p.perm_code IN ('receiving-order:approve', 'receiving-order:reject'));
