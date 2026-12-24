CREATE TABLE spd_dept_kind (
 kind_name VARCHAR(60) PRIMARY KEY, receipt_consume BOOLEAN NOT NULL
);
INSERT INTO spd_dept_kind VALUES ('门诊',1),('住院',0);
CREATE TABLE spd_dept_rule (
 dept_id BIGINT UNSIGNED PRIMARY KEY, kind_name VARCHAR(60) NOT NULL,
 max_qty DECIMAL(18,4), max_amount DECIMAL(18,4), limit_mode VARCHAR(16) NOT NULL,
 FOREIGN KEY(kind_name) REFERENCES spd_dept_kind(kind_name)
);
CREATE TABLE spd_warehouse_rule (
 warehouse_id BIGINT UNSIGNED PRIMARY KEY, consume_mode VARCHAR(16) NOT NULL,
 manager_id BIGINT UNSIGNED NOT NULL, timeout_minutes INT NOT NULL
);
CREATE TABLE spd_req_limit (
 requisition_id BIGINT UNSIGNED PRIMARY KEY, limit_mode VARCHAR(16) NOT NULL,
 warning VARCHAR(255) NOT NULL, first_reviewer BIGINT UNSIGNED, reviewed_at DATETIME
);
ALTER TABLE spd_delivery_order ADD COLUMN picker_id BIGINT UNSIGNED,
 ADD COLUMN timeout_notified_at DATETIME, ADD COLUMN released_by BIGINT UNSIGNED,
 ADD COLUMN released_at DATETIME, ADD INDEX ix_delivery_pick_timeout(status,timeout_notified_at,create_time);
