CREATE TABLE system_config_review (
 review_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 config_id BIGINT UNSIGNED NULL, config_key VARCHAR(100) NOT NULL,
 action_kind VARCHAR(16) NOT NULL, proposed JSON NOT NULL,
 before_hash CHAR(64) NULL, applicant BIGINT UNSIGNED NOT NULL,
 state VARCHAR(16) NOT NULL DEFAULT 'pending', reviewer BIGINT UNSIGNED NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, reviewed_at DATETIME NULL,
 INDEX ix_config_review(state,config_key)
) ENGINE=InnoDB;

INSERT INTO sys_permission(parent_id,perm_name,perm_code,perm_type,path,sort_order,status,deleted)
SELECT 0,'高风险参数审批','system-config:approve',2,NULL,298,1,0
WHERE NOT EXISTS(SELECT 1 FROM sys_permission WHERE perm_code='system-config:approve');
