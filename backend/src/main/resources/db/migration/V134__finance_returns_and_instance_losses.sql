CREATE TABLE finance_open_period (
  period_code CHAR(7) PRIMARY KEY, is_open BOOLEAN NOT NULL, changed_by BIGINT UNSIGNED NOT NULL,
  changed_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB;
CREATE TABLE supplier_return_credit (
  return_id BIGINT UNSIGNED PRIMARY KEY, settlement_id BIGINT UNSIGNED NOT NULL UNIQUE,
  receipt_no VARCHAR(96) NOT NULL UNIQUE, approved_by BIGINT UNSIGNED NOT NULL,
  approved_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  FOREIGN KEY (return_id) REFERENCES stock_return_order(return_id),
  FOREIGN KEY (settlement_id) REFERENCES settlement_bill(settlement_id)
) ENGINE=InnoDB;
CREATE TABLE supplier_return_credit_line (
  return_item_id BIGINT UNSIGNED PRIMARY KEY, original_item_id BIGINT UNSIGNED NOT NULL,
  quantity DECIMAL(18,4) NOT NULL, amount DECIMAL(18,4) NOT NULL,
  FOREIGN KEY (return_item_id) REFERENCES stock_return_item(item_id),
  FOREIGN KEY (original_item_id) REFERENCES settlement_bill_item(item_id)
) ENGINE=InnoDB;
CREATE TABLE inventory_instance_loss (
  loss_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, loss_no VARCHAR(50) NOT NULL UNIQUE,
  warehouse_id BIGINT UNSIGNED NOT NULL, product_id BIGINT UNSIGNED NOT NULL,
  trace_code_id BIGINT UNSIGNED NOT NULL UNIQUE, label_id BIGINT UNSIGNED NULL UNIQUE,
  reason VARCHAR(500) NOT NULL, operator_id BIGINT UNSIGNED NOT NULL,
  loss_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_loss_time (loss_time,warehouse_id)
) ENGINE=InnoDB;
CREATE TABLE inventory_instance_loss_line (
  line_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, loss_id BIGINT UNSIGNED NOT NULL,
  batch_id BIGINT UNSIGNED NOT NULL, quantity DECIMAL(18,4) NOT NULL,
  unit_price DECIMAL(18,4) NOT NULL, amount DECIMAL(18,4) NOT NULL,
  existing_settlement_item_id BIGINT UNSIGNED NULL,
  FOREIGN KEY (loss_id) REFERENCES inventory_instance_loss(loss_id),
  FOREIGN KEY (existing_settlement_item_id) REFERENCES settlement_bill_item(item_id),
  UNIQUE KEY uk_loss_batch(loss_id,batch_id)
) ENGINE=InnoDB;

ALTER TABLE shortage_replenishment_task
  ADD COLUMN target_warehouse_id BIGINT UNSIGNED NULL,
  ADD COLUMN product_id BIGINT UNSIGNED NULL,
  ADD COLUMN fulfilled_qty DECIMAL(18,4) NOT NULL DEFAULT 0,
  ADD KEY idx_replenishment_fifo(target_warehouse_id,product_id,status,task_id);
CREATE TABLE shortage_delivery_allocation (
  task_id BIGINT UNSIGNED NOT NULL, delivery_id BIGINT UNSIGNED NOT NULL,
  quantity DECIMAL(18,4) NOT NULL, allocated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (task_id,delivery_id),
  FOREIGN KEY (task_id) REFERENCES shortage_replenishment_task(task_id),
  FOREIGN KEY (delivery_id) REFERENCES spd_delivery_order(delivery_id)
) ENGINE=InnoDB;
CREATE TABLE billing_receipt_conflict (
  charge_no VARCHAR(64) PRIMARY KEY, occurrences INT UNSIGNED NOT NULL DEFAULT 1,
  first_seen DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, last_seen DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB;

-- 保留普通结算行的正数规则，仅允许供应商红冲以负数入账。
ALTER TABLE settlement_bill_item
  DROP CHECK ck_settlement_item_values,
  ADD CONSTRAINT ck_settlement_item_values_v134 CHECK (
    unit_price >= 0 AND (
      (source_biz_type <> 'supplier_return_credit' AND quantity > 0 AND amount >= 0)
      OR (source_biz_type = 'supplier_return_credit' AND quantity < 0 AND amount < 0
          AND amount = ROUND(quantity * unit_price, 4))
    )
  );
