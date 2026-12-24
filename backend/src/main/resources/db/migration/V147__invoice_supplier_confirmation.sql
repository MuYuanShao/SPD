CREATE TABLE settlement_supplier_confirmation (
  settlement_id BIGINT UNSIGNED NOT NULL,
  revision BIGINT NOT NULL,
  message_id CHAR(36) NOT NULL,
  confirmed_amount DECIMAL(18,4) NOT NULL,
  confirmed_on DATE NOT NULL,
  active TINYINT NOT NULL DEFAULT 1,
  PRIMARY KEY (settlement_id,revision),
  UNIQUE KEY uk_confirmation_message (message_id),
  FOREIGN KEY (message_id) REFERENCES mcp_phase3_feedback(message_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE invoice_settlement_allocation
  ADD COLUMN confirmation_message_id CHAR(36) NULL,
  ADD KEY idx_invoice_confirmation (confirmation_message_id);
