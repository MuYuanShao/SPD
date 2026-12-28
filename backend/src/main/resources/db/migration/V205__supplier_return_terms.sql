-- Batch-specific terms are registered from the original supply contract.
-- No default notice period or fallback to the current product catalogue.
CREATE TABLE supplier_return_terms (
    batch_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
    contract_code VARCHAR(80) NOT NULL,
    notice_months SMALLINT UNSIGNED NOT NULL,
    FOREIGN KEY (batch_id) REFERENCES inventory_batch(batch_id),
    CHECK (CHAR_LENGTH(TRIM(contract_code)) > 0),
    CHECK (notice_months > 0)
);
ALTER TABLE stock_return_order ADD COLUMN near_expiry_deadline DATE NULL COMMENT '近效期申请时各批次最早的合同截止日';
