CREATE TABLE delivery_ocr (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 operator_id BIGINT UNSIGNED NOT NULL,
 mime VARCHAR(32) NOT NULL,
 original MEDIUMBLOB NOT NULL,
 state VARCHAR(16) NOT NULL DEFAULT 'queued',
 pages MEDIUMTEXT,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 started_at DATETIME(6),
 KEY ix_owner(operator_id,id), KEY ix_queue(state,id)
);
CREATE TABLE delivery_ocr_review (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 document_id BIGINT UNSIGNED NOT NULL,
 page_no INT NOT NULL,
 product_code VARCHAR(100) NOT NULL,
 source_line VARCHAR(500) NOT NULL,
 confirmed_values JSON NOT NULL,
 confirmed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(document_id) REFERENCES delivery_ocr(id)
);
