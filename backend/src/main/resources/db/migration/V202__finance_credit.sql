CREATE TABLE finance_credit (
  id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
  original_item_id BIGINT UNSIGNED NOT NULL,
  quantity DECIMAL(18,4) NOT NULL,
  amount DECIMAL(18,4) NOT NULL,
  reason VARCHAR(300) NOT NULL,
  applicant_id BIGINT UNSIGNED NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  status VARCHAR(16) NOT NULL DEFAULT 'pending',
  reviewer_id BIGINT UNSIGNED,
  review_reason VARCHAR(300),
  reviewed_at DATETIME(6),
  credit_bill_id BIGINT UNSIGNED UNIQUE,
  pending_item BIGINT UNSIGNED GENERATED ALWAYS AS (IF(status='pending',original_item_id,NULL)) STORED UNIQUE,
  KEY ix_credit_item_status(original_item_id,status),
  FOREIGN KEY (original_item_id) REFERENCES settlement_bill_item(item_id),
  FOREIGN KEY (credit_bill_id) REFERENCES settlement_bill(settlement_id),
  CHECK (quantity>0 AND amount>0 AND (reviewer_id IS NULL OR reviewer_id<>applicant_id)),
  CHECK ((status='pending' AND reviewer_id IS NULL AND credit_bill_id IS NULL)
      OR (status='approved' AND reviewer_id IS NOT NULL AND credit_bill_id IS NOT NULL)
      OR (status='rejected' AND reviewer_id IS NOT NULL AND credit_bill_id IS NULL))
) ENGINE=InnoDB;

ALTER TABLE settlement_bill_item
  DROP CHECK ck_settlement_item_values_v179,
  ADD CONSTRAINT ck_settlement_item_values_v202 CHECK (
    unit_price >= 0 AND (
      (source_biz_type NOT IN ('supplier_return_credit','department_return_credit','his_refund','low_value_his_refund','finance_credit')
          AND quantity > 0 AND amount >= 0)
      OR (source_biz_type IN ('supplier_return_credit','department_return_credit','his_refund','low_value_his_refund','finance_credit')
          AND quantity < 0 AND amount <= 0 AND ABS(amount - quantity * unit_price) <= 0.01)
    )
  );

CREATE OR REPLACE VIEW invoice_campus_payable AS
SELECT b.supplier_id,b.settlement_id,b.settlement_no,b.settlement_period,
       COALESCE(i.settlement_campus,bc.receipt_campus,'未归属') AS campus_name,
       SUM(i.amount-COALESCE(fc.credit,0)-COALESCE(lv.credit,0)-COALESCE(hr.amount,0)-COALESCE(sc.credit,0)-COALESCE(dc.credit,0)) AS payable
  FROM settlement_bill b JOIN settlement_bill_item i ON i.settlement_id=b.settlement_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM low_value_refund_line GROUP BY original_item_id) lv ON lv.original_item_id=i.item_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM finance_credit WHERE status='approved' GROUP BY original_item_id) fc ON fc.original_item_id=i.item_id
  LEFT JOIN his_refund hr ON hr.original_item_id=i.item_id
  LEFT JOIN settlement_batch_campus bc ON bc.batch_id=i.batch_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM supplier_return_credit_line GROUP BY original_item_id) sc
    ON sc.original_item_id=i.item_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM department_return_credit_line GROUP BY original_item_id) dc
    ON dc.original_item_id=i.item_id
 WHERE b.status IN ('pending_confirm','confirmed') AND b.total_amount>0
 GROUP BY b.supplier_id,b.settlement_id,b.settlement_no,b.settlement_period,
          COALESCE(i.settlement_campus,bc.receipt_campus,'未归属');
