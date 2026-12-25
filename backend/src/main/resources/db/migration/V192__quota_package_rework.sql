-- Keep the original label and its source rows immutable after unpacking.
CREATE TABLE quota_package_rework (
    label_id BIGINT UNSIGNED PRIMARY KEY,
    task_id BIGINT UNSIGNED NULL UNIQUE,
    reason VARCHAR(500) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_rework_original FOREIGN KEY (label_id) REFERENCES quota_package_label(label_id),
    CONSTRAINT fk_rework_task FOREIGN KEY (task_id) REFERENCES quota_packing_task(task_id)
) ENGINE=InnoDB;
