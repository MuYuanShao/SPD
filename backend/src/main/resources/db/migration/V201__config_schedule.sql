ALTER TABLE system_config_review
    ADD COLUMN scheduled_at DATETIME NULL,
    ADD COLUMN applied_at DATETIME NULL,
    ADD INDEX ix_config_due(state,scheduled_at);
