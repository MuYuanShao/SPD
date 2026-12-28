ALTER TABLE mcp_phase3_outbox
    ADD COLUMN alert_opened_at DATETIME(6),
    ADD COLUMN alert_closed_at DATETIME(6),
    ADD COLUMN manual_retries INT NOT NULL DEFAULT 0,
    ADD COLUMN last_manual_retry_at DATETIME(6),
    ADD INDEX ix_phase3_alert (alert_opened_at, state, created_at);
