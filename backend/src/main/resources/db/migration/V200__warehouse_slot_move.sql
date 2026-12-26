CREATE TABLE warehouse_slot_move (
    move_id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
    request_no VARCHAR(80) NOT NULL UNIQUE,
    warehouse_id BIGINT UNSIGNED NOT NULL,
    batch_id BIGINT UNSIGNED NOT NULL,
    from_location BIGINT UNSIGNED NOT NULL,
    to_location BIGINT UNSIGNED NOT NULL,
    quantity BIGINT NOT NULL,
    operator_id BIGINT UNSIGNED NOT NULL,
    moved_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (quantity>0 AND from_location<>to_location)
) ENGINE=InnoDB;
