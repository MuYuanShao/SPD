INSERT INTO system_config (config_type, scope_type, scope_id, config_key, config_value, effective_mode, risk_level)
VALUES ('parameter','global','default','inventory.issue_strategy',JSON_QUOTE('FEFO'),'realtime','medium')
ON DUPLICATE KEY UPDATE config_id=config_id;
