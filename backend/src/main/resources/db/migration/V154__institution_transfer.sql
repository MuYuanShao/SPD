ALTER TABLE campus ADD COLUMN institution_code VARCHAR(48) NOT NULL DEFAULT 'HOSPITAL' COMMENT '机构主体编码';

CREATE TABLE institution_transfer (
    transfer_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    source_id BIGINT UNSIGNED NOT NULL, target_id BIGINT UNSIGNED NOT NULL,
    source_org VARCHAR(48) NOT NULL, target_org VARCHAR(48) NOT NULL,
    source_manager BIGINT UNSIGNED NOT NULL, target_manager BIGINT UNSIGNED NOT NULL,
    product_id BIGINT UNSIGNED NOT NULL, quantity DECIMAL(18,4) NOT NULL,
    authorized_by BIGINT UNSIGNED NOT NULL, approved_by BIGINT UNSIGNED,
    source_confirmed_by BIGINT UNSIGNED, target_confirmed_by BIGINT UNSIGNED,
    authorized_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid_until DATE NOT NULL, executed_at DATETIME, cancelled_at DATETIME,
    KEY idx_transfer_source(source_id,executed_at), KEY idx_transfer_target(target_id,executed_at),
    CHECK(source_org<>target_org AND source_manager<>target_manager AND quantity>0),
    CHECK(approved_by IS NULL OR approved_by<>authorized_by)
) ENGINE=InnoDB COMMENT='跨机构逐单授权与双方交接';
