CREATE TABLE spd_job_watch (
 job_key VARCHAR(48) NOT NULL PRIMARY KEY, label VARCHAR(80) NOT NULL,
 recipient_id BIGINT UNSIGNED, escalation_id BIGINT UNSIGNED,
 heartbeat DATETIME, alarm_at DATETIME, last_escalation DATETIME,
 enabled_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO spd_job_watch(job_key,label) VALUES
 ('scheduler','调度心跳'),('summary','库存日结'),('quota','定数统计'),
 ('purchase','一级库采购预警'),('expiry','临期提醒'),('picking','拣货超时');

CREATE TABLE spd_job_run (
 job_key VARCHAR(48) NOT NULL, period_key VARCHAR(32) NOT NULL, state VARCHAR(16) NOT NULL,
 started_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, ended_at DATETIME,
 error_at DATETIME, error_text VARCHAR(500), attempts INT NOT NULL DEFAULT 1,
 PRIMARY KEY(job_key,period_key), KEY ix_job_time(started_at)
);
CREATE TABLE spd_job_message (
 id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT, job_key VARCHAR(48) NOT NULL,
 period_key VARCHAR(32) NOT NULL, kind VARCHAR(32) NOT NULL, message VARCHAR(500) NOT NULL,
 recipient_id BIGINT UNSIGNED, notice_id BIGINT UNSIGNED, warehouse_id BIGINT UNSIGNED,
 batch_id BIGINT UNSIGNED, created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_notice(notice_id), KEY ix_expiry(warehouse_id,batch_id,created_at)
);
CREATE TABLE spd_expiry_loss (
 loss_id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT, warehouse_id BIGINT UNSIGNED NOT NULL,
 product_id BIGINT UNSIGNED NOT NULL, batch_id BIGINT UNSIGNED NOT NULL, quantity DECIMAL(18,4) NOT NULL,
 operator_id BIGINT UNSIGNED NOT NULL, reason VARCHAR(300) NOT NULL, evidence_count INT NOT NULL,
 responsibility VARCHAR(24) NOT NULL, conclusion VARCHAR(500), investigator_id BIGINT UNSIGNED,
 created_at DATETIME DEFAULT CURRENT_TIMESTAMP, reviewed_at DATETIME,
 UNIQUE KEY uk_loss_request(warehouse_id,batch_id,loss_id), CHECK(quantity>0)
);
