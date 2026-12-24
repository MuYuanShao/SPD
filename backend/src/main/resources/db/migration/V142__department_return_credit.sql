-- 一条二级库退回明细可按原签收价格拆分，多次退回共享同一原结算行的可冲余额。
CREATE TABLE department_return_credit_line (
  credit_line_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  return_item_id BIGINT UNSIGNED NOT NULL,
  original_item_id BIGINT UNSIGNED NOT NULL,
  settlement_id BIGINT UNSIGNED NOT NULL COMMENT '退回产生的负数结算单',
  quantity DECIMAL(18,4) NOT NULL,
  amount DECIMAL(18,4) NOT NULL,
  UNIQUE KEY uk_department_return_origin (return_item_id,original_item_id),
  KEY idx_department_credit_origin (original_item_id),
  FOREIGN KEY (return_item_id) REFERENCES stock_return_item(item_id),
  FOREIGN KEY (original_item_id) REFERENCES settlement_bill_item(item_id),
  FOREIGN KEY (settlement_id) REFERENCES settlement_bill(settlement_id),
  CONSTRAINT ck_department_credit_values CHECK (quantity > 0 AND quantity = TRUNCATE(quantity,0) AND amount >= 0)
) ENGINE=InnoDB;

ALTER TABLE settlement_bill_item
  DROP CHECK ck_settlement_item_values_v134,
  ADD CONSTRAINT ck_settlement_item_values_v142 CHECK (
    unit_price >= 0 AND (
      (source_biz_type NOT IN ('supplier_return_credit','department_return_credit') AND quantity > 0 AND amount >= 0)
      OR (source_biz_type = 'supplier_return_credit' AND quantity < 0 AND amount < 0
          AND amount = ROUND(quantity * unit_price, 4))
      OR (source_biz_type = 'department_return_credit' AND quantity < 0 AND amount <= 0
          AND amount = ROUND(quantity * unit_price, 4))
    )
  );
