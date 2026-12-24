ALTER TABLE institution_transfer ADD COLUMN high_value BOOLEAN NOT NULL DEFAULT FALSE;
CREATE TABLE institution_transfer_trace (
    transfer_id BIGINT UNSIGNED NOT NULL,
    trace_code_id BIGINT UNSIGNED NOT NULL,
    batch_id BIGINT UNSIGNED NOT NULL,
    unique_code VARCHAR(120) NOT NULL COMMENT '授权时扫码值',
    PRIMARY KEY (transfer_id,trace_code_id),
    KEY idx_institution_transfer_unit (trace_code_id),
    FOREIGN KEY (transfer_id) REFERENCES institution_transfer(transfer_id),
    FOREIGN KEY (trace_code_id) REFERENCES udi_trace_code(trace_code_id),
    FOREIGN KEY (batch_id) REFERENCES inventory_batch(batch_id)
) ENGINE=InnoDB COMMENT='跨机构高值调拨逐件授权';
