ALTER TABLE warehouse ADD COLUMN separate_receipt TINYINT NOT NULL DEFAULT 0;
ALTER TABLE receiving_order ADD COLUMN accepted_at DATETIME NULL;
CREATE TABLE receipt_refusal (
 item_id BIGINT UNSIGNED PRIMARY KEY, outcome VARCHAR(20) NOT NULL,
 quantity DECIMAL(18,4) NOT NULL, reference_no VARCHAR(100) NULL,
 operator_id BIGINT UNSIGNED NOT NULL, handled_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CHECK(outcome IN ('redeliver','closed','repool')), CHECK(quantity>0)
) ENGINE=InnoDB;
CREATE TABLE putaway_allocation (
 allocation_id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
 batch_id BIGINT UNSIGNED NOT NULL, location_id BIGINT UNSIGNED NOT NULL,
 quantity BIGINT NOT NULL, operator_id BIGINT UNSIGNED NOT NULL,
 request_no VARCHAR(80) NOT NULL UNIQUE, allocated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY ix_allocation_batch(batch_id), CHECK(quantity>0)
) ENGINE=InnoDB;
