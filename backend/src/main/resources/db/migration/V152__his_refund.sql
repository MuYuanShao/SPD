CREATE TABLE his_refund (
 charge_id BIGINT UNSIGNED PRIMARY KEY,
 refund_no VARCHAR(100) NOT NULL UNIQUE,
 original_item_id BIGINT UNSIGNED UNIQUE,
 amount DECIMAL(18,4) NOT NULL DEFAULT 0,
 restored_event_id BIGINT UNSIGNED UNIQUE,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY (charge_id) REFERENCES high_value_charge(charge_id),
 FOREIGN KEY (original_item_id) REFERENCES settlement_bill_item(item_id)
);
ALTER TABLE settlement_bill_item
  DROP CHECK ck_settlement_item_values_v142,
  ADD CONSTRAINT ck_settlement_item_values_v152 CHECK (
    unit_price >= 0 AND (
      (source_biz_type NOT IN ('supplier_return_credit','department_return_credit','his_refund') AND quantity > 0 AND amount >= 0)
      OR (source_biz_type = 'supplier_return_credit' AND quantity < 0 AND amount < 0
          AND amount = ROUND(quantity * unit_price, 4))
      OR (source_biz_type IN ('department_return_credit','his_refund') AND quantity < 0 AND amount <= 0
          AND amount = ROUND(quantity * unit_price, 4))
    )
  );

CREATE OR REPLACE VIEW invoice_campus_payable AS
SELECT b.supplier_id,b.settlement_id,b.settlement_no,b.settlement_period,
       COALESCE(i.settlement_campus,bc.receipt_campus,'未归属') AS campus_name,
       SUM(i.amount-COALESCE(hr.amount,0)-COALESCE(sc.credit,0)-COALESCE(dc.credit,0)) AS payable
  FROM settlement_bill b JOIN settlement_bill_item i ON i.settlement_id=b.settlement_id
  LEFT JOIN his_refund hr ON hr.original_item_id=i.item_id
  LEFT JOIN settlement_batch_campus bc ON bc.batch_id=i.batch_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM supplier_return_credit_line GROUP BY original_item_id) sc
    ON sc.original_item_id=i.item_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM department_return_credit_line GROUP BY original_item_id) dc
    ON dc.original_item_id=i.item_id
 WHERE b.status IN ('pending_confirm','confirmed') AND b.total_amount>0
 GROUP BY b.supplier_id,b.settlement_id,b.settlement_no,b.settlement_period,
          COALESCE(i.settlement_campus,bc.receipt_campus,'未归属');
