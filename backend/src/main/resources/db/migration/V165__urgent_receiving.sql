ALTER TABLE procurement_dispatch ADD COLUMN rejected_qty BIGINT UNSIGNED NOT NULL DEFAULT 0;
CREATE TABLE urgent_receiving_order (
    receiving_order_id BIGINT UNSIGNED PRIMARY KEY,
    dispatch_id BIGINT UNSIGNED NOT NULL,
    purchase_order_id BIGINT UNSIGNED NULL UNIQUE,
    accepted_qty BIGINT UNSIGNED NOT NULL,
    rejected_qty BIGINT UNSIGNED NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_urgent_receiving_dispatch(dispatch_id)
) ENGINE=InnoDB;
