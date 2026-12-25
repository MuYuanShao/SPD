CREATE TABLE low_unit_package (
    parent_trace_id BIGINT UNSIGNED NOT NULL,
    child_trace_id BIGINT UNSIGNED NOT NULL,
    batch_id BIGINT UNSIGNED NOT NULL,
    bound_by BIGINT UNSIGNED NOT NULL,
    bound_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    released_at DATETIME(6),
    active_child BIGINT UNSIGNED GENERATED ALWAYS AS (IF(released_at IS NULL,child_trace_id,NULL)) STORED UNIQUE,
    PRIMARY KEY(parent_trace_id,child_trace_id),
    FOREIGN KEY(parent_trace_id) REFERENCES udi_trace_code(trace_code_id),
    FOREIGN KEY(child_trace_id) REFERENCES udi_trace_code(trace_code_id),
    FOREIGN KEY(batch_id) REFERENCES inventory_batch(batch_id),
    INDEX ix_unit_history(child_trace_id,bound_at),
    CHECK (parent_trace_id<>child_trace_id)
);

CREATE TABLE low_unit_correction (
    correction_id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
    trace_code_id BIGINT UNSIGNED NOT NULL,
    old_code VARCHAR(120) NOT NULL,
    proposed_code VARCHAR(120) NOT NULL,
    reason VARCHAR(200) NOT NULL,
    applicant BIGINT UNSIGNED NOT NULL,
    requested_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6),
    state VARCHAR(20) NOT NULL DEFAULT 'pending',
    reviewer BIGINT UNSIGNED,
    reviewed_at DATETIME(6),
    pending_trace BIGINT UNSIGNED GENERATED ALWAYS AS (IF(state='pending',trace_code_id,NULL)) STORED UNIQUE,
    CHECK (reviewer IS NULL OR reviewer<>applicant),
    FOREIGN KEY(trace_code_id) REFERENCES udi_trace_code(trace_code_id),
    INDEX ix_changed_code(old_code,state)
);
