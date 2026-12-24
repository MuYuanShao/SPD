CREATE TABLE supplier_return_handoff (
 return_id BIGINT UNSIGNED PRIMARY KEY,
 operator_id BIGINT UNSIGNED NOT NULL,
 scanned_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 scanned_items JSON NOT NULL,
 FOREIGN KEY(return_id) REFERENCES stock_return_order(return_id)
) ENGINE=InnoDB;
