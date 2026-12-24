CREATE TABLE sys_emergency_grant (
  grant_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT UNSIGNED NOT NULL,
  role_id BIGINT UNSIGNED NOT NULL,
  requester_id BIGINT UNSIGNED NOT NULL,
  reviewer_id BIGINT UNSIGNED,
  requested_minutes INT NOT NULL,
  reason VARCHAR(500) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'pending',
  requested_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  reviewed_at DATETIME(6),
  expires_at DATETIME(6),
  revoked_at DATETIME(6),
  KEY idx_emergency_user(user_id,status,expires_at),
  CHECK (requested_minutes BETWEEN 1 AND 1440),
  CHECK (status IN ('pending','active','rejected','revoked'))
) ENGINE=InnoDB;

CREATE VIEW sys_role_duty AS
SELECT r.role_id,r.role_name,
       CASE WHEN LOWER(r.role_code) IN ('admin','role_admin','system','system_admin')
                   OR EXISTS (SELECT 1 FROM sys_role_perm rp JOIN sys_permission p ON p.perm_id=rp.perm_id
                               WHERE rp.role_id=r.role_id AND p.deleted=0 AND
                               (p.perm_code IN ('role-permission','system-config','user-management')
                                OR p.perm_code LIKE 'role:%' OR p.perm_code LIKE 'user:%')) THEN 'system'
            WHEN LOWER(r.role_code) IN ('audit','auditor','role_auditor') OR r.role_name LIKE '%审计%' THEN 'audit'
            ELSE 'business' END AS duty
  FROM sys_role r WHERE r.deleted=0;

CREATE VIEW sys_user_role_effective AS
SELECT user_id,role_id FROM sys_user_role
UNION
SELECT g.user_id,g.role_id FROM sys_emergency_grant g
 JOIN sys_role_duty d ON d.role_id=g.role_id AND d.duty='business'
 WHERE g.status='active' AND g.expires_at>CURRENT_TIMESTAMP(6);
