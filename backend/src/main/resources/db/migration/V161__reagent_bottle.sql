CREATE TABLE reagent_rule (
 product_id BIGINT UNSIGNED PRIMARY KEY, enabled BOOLEAN NOT NULL,
 trigger_point VARCHAR(16) NOT NULL, capacity DECIMAL(15,4) NOT NULL,
 open_hours INT NOT NULL, machine_hours INT NOT NULL,
 CHECK(trigger_point IN ('sign','open','load','use') AND capacity>0 AND open_hours>0 AND machine_hours>0)
) ENGINE=InnoDB;
CREATE TABLE reagent_batch (
 batch_id BIGINT UNSIGNED PRIMARY KEY, trigger_point VARCHAR(16) NOT NULL, capacity DECIMAL(15,4) NOT NULL,
 open_hours INT NOT NULL, machine_hours INT NOT NULL,
 FOREIGN KEY(batch_id) REFERENCES inventory_batch(batch_id)
) ENGINE=InnoDB;
CREATE TABLE reagent_bottle (
 bottle_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, code VARCHAR(80) NOT NULL UNIQUE,
 sign_event BIGINT UNSIGNED NOT NULL, sequence_no INT NOT NULL,
 batch_id BIGINT UNSIGNED NOT NULL, warehouse_id BIGINT UNSIGNED NOT NULL, balance_id BIGINT UNSIGNED NOT NULL,
 remaining DECIMAL(15,4) NOT NULL, opened_at DATETIME NULL, loaded_at DATETIME NULL, instrument VARCHAR(100),
 used_qty DECIMAL(15,4) NOT NULL DEFAULT 0, qc_qty DECIMAL(15,4) NOT NULL DEFAULT 0,
 issued_event BIGINT UNSIGNED NULL UNIQUE,
 UNIQUE KEY uk_reagent_sign(sign_event,sequence_no),
 FOREIGN KEY(batch_id) REFERENCES reagent_batch(batch_id),
 FOREIGN KEY(sign_event) REFERENCES inventory_event(event_id),
 FOREIGN KEY(issued_event) REFERENCES inventory_event(event_id),
 CHECK(remaining>=0 AND used_qty>=0 AND qc_qty>=0)
) ENGINE=InnoDB;
CREATE TABLE reagent_operation (
 request_key VARCHAR(64) PRIMARY KEY, bottle_id BIGINT UNSIGNED NOT NULL,
 action_name VARCHAR(16) NOT NULL, operator_id BIGINT UNSIGNED NOT NULL,
 quantity DECIMAL(15,4) NOT NULL, instrument VARCHAR(100),
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(bottle_id) REFERENCES reagent_bottle(bottle_id)
) ENGINE=InnoDB;
