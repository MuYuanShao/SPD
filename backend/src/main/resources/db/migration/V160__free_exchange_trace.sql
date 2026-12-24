ALTER TABLE free_exchange
 ADD COLUMN trace_code_id BIGINT UNSIGNED NULL,
 ADD COLUMN label_id BIGINT UNSIGNED NULL,
 ADD COLUMN original_udi VARCHAR(255) NULL,
 ADD COLUMN replacement_udi VARCHAR(255) NULL,
 ADD INDEX idx_exchange_trace(trace_code_id),
 ADD FOREIGN KEY(trace_code_id) REFERENCES udi_trace_code(trace_code_id),
 ADD FOREIGN KEY(label_id) REFERENCES quota_package_label(label_id);
