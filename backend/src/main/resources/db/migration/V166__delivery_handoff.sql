CREATE TABLE delivery_sign_policy (
 warehouse_id BIGINT UNSIGNED PRIMARY KEY,
 mode VARCHAR(16) NOT NULL
) ENGINE=InnoDB;
ALTER TABLE spd_delivery_order
 ADD handoff_route VARCHAR(100),
 ADD handoff_box VARCHAR(100),
 ADD handoff_by BIGINT UNSIGNED,
 ADD proxy_id BIGINT UNSIGNED,
 ADD grant_by BIGINT UNSIGNED,
 ADD grant_reason VARCHAR(200),
 ADD grant_until DATETIME,
 ADD actual_signer BIGINT UNSIGNED,
 ADD receipt_mode VARCHAR(16),
 ADD signature_text VARCHAR(100),
 ADD refusal_reason VARCHAR(200),
 ADD refusal_action VARCHAR(16),
 ADD verified_at DATETIME;
