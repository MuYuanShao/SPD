CREATE TABLE charge_capture (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 owner_id BIGINT UNSIGNED NOT NULL, request_key CHAR(32) NOT NULL,
 patient_no VARCHAR(50), unique_code VARCHAR(128), udi_code VARCHAR(256),
 trace_code_id BIGINT UNSIGNED, state VARCHAR(20) NOT NULL,
 version INT NOT NULL DEFAULT 0,
 updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 UNIQUE KEY uq_owner_request(owner_id,request_key),
 FOREIGN KEY(trace_code_id) REFERENCES udi_trace_code(trace_code_id),
 INDEX ix_capture_owner(owner_id,state,updated_at)
);
