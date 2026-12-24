CREATE TABLE spd_finance_period (
  period_code CHAR(7) PRIMARY KEY,
  strategy VARCHAR(16) NOT NULL DEFAULT 'invoice',
  status VARCHAR(24) NOT NULL DEFAULT 'open',
  requester_id BIGINT UNSIGNED,
  reason VARCHAR(500),
  CHECK (strategy IN ('consumption','estimate','invoice')),
  CHECK (status IN ('open','closed','pending_reopen','finance_closed'))
) ENGINE=InnoDB;

CREATE TABLE spd_finance_entry (
  entry_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  period_code CHAR(7) NOT NULL,
  kind VARCHAR(16) NOT NULL,
  settlement_id BIGINT UNSIGNED NOT NULL,
  source_no VARCHAR(80) NOT NULL,
  amount DECIMAL(18,4) NOT NULL,
  operator_id BIGINT UNSIGNED NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uk_finance_source(kind,settlement_id,source_no),
  KEY ix_finance_period(period_code,entry_id),
  FOREIGN KEY (period_code) REFERENCES spd_finance_period(period_code),
  FOREIGN KEY (settlement_id) REFERENCES settlement_bill(settlement_id),
  CHECK (kind IN ('consumption','estimate','offset','invoice'))
) ENGINE=InnoDB;

CREATE TABLE spd_payment_record (
  payment_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  period_code CHAR(7) NOT NULL,
  invoice_id BIGINT UNSIGNED NOT NULL,
  voucher_no VARCHAR(80) NOT NULL UNIQUE,
  amount DECIMAL(18,2) NOT NULL,
  operator_id BIGINT UNSIGNED NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY ix_payment_period(period_code,payment_id),
  FOREIGN KEY (period_code) REFERENCES spd_finance_period(period_code),
  FOREIGN KEY (invoice_id) REFERENCES supplier_invoice(invoice_id),
  CHECK (amount>0)
) ENGINE=InnoDB;
