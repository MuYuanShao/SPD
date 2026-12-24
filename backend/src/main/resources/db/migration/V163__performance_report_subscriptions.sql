CREATE TABLE supplier_performance (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    supplier_id BIGINT UNSIGNED NOT NULL,
    period_key CHAR(7) NOT NULL,
    score TINYINT UNSIGNED NOT NULL,
    explanation VARCHAR(500) NOT NULL,
    audience VARCHAR(16) NOT NULL,
    recipient_id BIGINT UNSIGNED,
    appeal_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    state VARCHAR(16) NOT NULL DEFAULT 'pending',
    creator_id BIGINT UNSIGNED NOT NULL,
    reviewer_id BIGINT UNSIGNED,
    reviewed_at DATETIME,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    appeal_text VARCHAR(500),
    appealed_at DATETIME,
    FOREIGN KEY (supplier_id) REFERENCES supplier(supplier_id),
    FOREIGN KEY (recipient_id) REFERENCES sys_user(user_id),
    KEY ix_performance_recipient (recipient_id,state,id),
    KEY ix_performance_period (supplier_id,period_key),
    CHECK (score<=100),
    CHECK ((audience='internal' AND recipient_id IS NULL AND appeal_enabled=0)
        OR (audience='supplier' AND recipient_id IS NOT NULL)),
    CHECK (state IN ('pending','published','rejected'))
);

-- 每位接收人每种报表仅保留最近一次生成的文件，停订后禁止访问。
CREATE TABLE report_subscription (
    user_id BIGINT UNSIGNED NOT NULL,
    report_code VARCHAR(64) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    generated_on DATE,
    scope_key TEXT,
    workbook LONGBLOB,
    PRIMARY KEY(user_id,report_code),
    FOREIGN KEY (user_id) REFERENCES sys_user(user_id),
    KEY ix_report_schedule(enabled,generated_on)
);

INSERT INTO sys_permission(parent_id,perm_name,perm_code,perm_type,path,component,sort_order)
SELECT COALESCE(MAX(parent_id),0),'供应商绩效','supplier-performance',1,
       '/features/supplier-performance','operations/SupplierPerformanceView',615
FROM sys_permission WHERE perm_code='supplier-delivery-ledger-report';

INSERT INTO sys_permission(parent_id,perm_name,perm_code,perm_type,sort_order)
SELECT p.perm_id,a.label,a.code,2,a.position_no FROM sys_permission p CROSS JOIN (
 SELECT '绩效提报' label,'supplier-performance:write' code,1 position_no
 UNION ALL SELECT '绩效审核发布','supplier-performance:review',2
) a WHERE p.perm_code='supplier-performance';

INSERT INTO sys_role_perm(role_id,perm_id)
SELECT r.role_id,p.perm_id FROM sys_role r CROSS JOIN sys_permission p
WHERE r.role_code='admin' AND r.deleted=0
  AND p.perm_code IN ('supplier-performance','supplier-performance:write','supplier-performance:review');
