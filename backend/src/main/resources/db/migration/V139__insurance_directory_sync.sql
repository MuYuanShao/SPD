CREATE TABLE insurance_sync_config (
    singleton TINYINT PRIMARY KEY,
    enabled INT NOT NULL DEFAULT 0,
    folder VARCHAR(160) NOT NULL DEFAULT '',
    frequency VARCHAR(12) NOT NULL DEFAULT 'daily',
    run_time CHAR(5) NOT NULL DEFAULT '02:00',
    notify_admin INT NOT NULL DEFAULT 1,
    last_scheduled DATE NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO insurance_sync_config(singleton) VALUES (1);

CREATE TABLE insurance_sync_log (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    executed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    trigger_type VARCHAR(12) NOT NULL,
    operator_name VARCHAR(128) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    batch_id BIGINT NULL,
    outcome VARCHAR(16) NOT NULL,
    detail VARCHAR(500) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE system_notice ADD COLUMN recipient_id BIGINT UNSIGNED NULL COMMENT '指定接收人，空表示全员',
    ADD INDEX idx_system_notice_recipient (recipient_id, notice_id);
