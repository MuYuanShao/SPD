ALTER TABLE inventory_stocktaking_item
    ADD COLUMN scan_mode VARCHAR(12) NOT NULL DEFAULT 'manual' COMMENT 'manual 手录 high 高值 quota 定数包';

CREATE TABLE inventory_stocktaking_scan (
    scan_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    stocktaking_id BIGINT UNSIGNED NOT NULL,
    item_id BIGINT UNSIGNED NOT NULL,
    trace_code_id BIGINT UNSIGNED NOT NULL,
    scanned_code VARCHAR(512) NOT NULL,
    quantity DECIMAL(18,4) NOT NULL,
    operator_id BIGINT UNSIGNED NOT NULL,
    scanned_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_sheet_trace (stocktaking_id, trace_code_id),
    KEY idx_scan_item (item_id),
    CONSTRAINT fk_stocktaking_scan_trace FOREIGN KEY (trace_code_id) REFERENCES udi_trace_code(trace_code_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 旧单保留原始盘点结果，未完成单据必须重新以扫码记录核对。
UPDATE inventory_stocktaking_item i
JOIN inventory_stocktaking s ON s.stocktaking_id = i.stocktaking_id
JOIN product p ON p.product_id = i.product_id
SET i.scan_mode = IF(p.is_high_value = 1, 'high', 'quota')
WHERE s.status IN ('draft','pending') AND (p.is_high_value = 1 OR p.is_quota_managed = 1);
