ALTER TABLE recall_event
 ADD COLUMN freeze_kind VARCHAR(16) NOT NULL DEFAULT 'quality',
 ADD COLUMN release_requested_by BIGINT UNSIGNED NULL,
 ADD COLUMN release_approved_by BIGINT UNSIGNED NULL,
 ADD COLUMN release_time DATETIME NULL;
CREATE TABLE management_freeze_trace (
 recall_id BIGINT UNSIGNED NOT NULL, trace_code_id BIGINT UNSIGNED NOT NULL,
 lifecycle VARCHAR(64) NOT NULL, previous_status VARCHAR(64) NOT NULL, previous_risk VARCHAR(64),
 PRIMARY KEY(recall_id,trace_code_id)
);
