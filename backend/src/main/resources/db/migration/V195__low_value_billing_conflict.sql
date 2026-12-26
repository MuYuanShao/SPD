-- Persist conflicts independently of the rejected transaction. An FK would wait
-- on its locked receipt. Only committed, already bound charge ids are recorded.
CREATE TABLE low_value_billing_conflict (
    charge_detail_id BIGINT UNSIGNED NOT NULL,
    kind VARCHAR(32) NOT NULL,
    occurrences INT UNSIGNED NOT NULL DEFAULT 1,
    reviewed_count INT UNSIGNED NOT NULL DEFAULT 0,
    first_seen DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_seen DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (charge_detail_id,kind),
    CONSTRAINT chk_low_billing_counts CHECK (occurrences>0 AND reviewed_count<=occurrences)
) ENGINE=InnoDB;
