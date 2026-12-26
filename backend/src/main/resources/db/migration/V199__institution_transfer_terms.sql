CREATE TABLE institution_transfer_terms (
    terms_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    institution_code VARCHAR(48) NOT NULL,
    product_id BIGINT UNSIGNED NOT NULL,
    unit_price DECIMAL(18,6) NOT NULL,
    settlement_scope VARCHAR(16) NOT NULL,
    operator_id BIGINT UNSIGNED NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY idx_org_product_terms(institution_code,product_id,terms_id),
    CHECK(unit_price>0 AND settlement_scope IN ('campus','institution'))
) ENGINE=InnoDB COMMENT='跨机构调拨按机构和耗材独立维护的单价、结算范围版本';

ALTER TABLE institution_transfer
    ADD COLUMN source_terms_id BIGINT UNSIGNED NULL,
    ADD COLUMN target_terms_id BIGINT UNSIGNED NULL,
    ADD FOREIGN KEY(source_terms_id) REFERENCES institution_transfer_terms(terms_id),
    ADD FOREIGN KEY(target_terms_id) REFERENCES institution_transfer_terms(terms_id);
CREATE TABLE institution_transfer_settlement (
    transfer_id BIGINT UNSIGNED NOT NULL,
    direction VARCHAR(8) NOT NULL,
    terms_id BIGINT UNSIGNED NOT NULL,
    warehouse_id BIGINT UNSIGNED NOT NULL,
    campus_name VARCHAR(255) NOT NULL,
    manager_id BIGINT UNSIGNED NOT NULL,
    amount DECIMAL(30,2) NOT NULL,
    PRIMARY KEY(transfer_id,direction),
    FOREIGN KEY(transfer_id) REFERENCES institution_transfer(transfer_id),
    FOREIGN KEY(terms_id) REFERENCES institution_transfer_terms(terms_id),
    CHECK(direction IN ('out','in'))
) ENGINE=InnoDB COMMENT='跨机构调拨双方独立结算明细，不生成供应商应付';
