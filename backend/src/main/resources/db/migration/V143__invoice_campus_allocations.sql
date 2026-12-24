CREATE TABLE invoice_settlement_allocation (
  invoice_id BIGINT UNSIGNED NOT NULL,
  settlement_id BIGINT UNSIGNED NOT NULL,
  campus_name VARCHAR(160) NOT NULL,
  amount DECIMAL(18,4) NOT NULL,
  supplier_confirmation VARCHAR(120) NOT NULL,
  confirmation_date DATE NOT NULL,
  grouping_mode VARCHAR(16) NOT NULL,
  PRIMARY KEY (invoice_id, settlement_id, campus_name),
  KEY idx_invoice_settlement (settlement_id, campus_name),
  FOREIGN KEY (invoice_id) REFERENCES supplier_invoice(invoice_id),
  FOREIGN KEY (settlement_id) REFERENCES settlement_bill(settlement_id),
  CHECK (amount > 0 AND grouping_mode IN ('campus','combined'))
) ENGINE=InnoDB;

-- 按原入库仓归集。历史单据未分配到院区的金额仍在整单净额校验中扣除。
CREATE VIEW invoice_campus_payable AS
SELECT b.supplier_id, b.settlement_id, b.settlement_no, b.settlement_period,
       COALESCE(NULLIF(TRIM(w.campus_name), ''),'未归属') AS campus_name,
       SUM(i.amount - COALESCE(sc.credit,0) - COALESCE(dc.credit,0)) AS payable
  FROM settlement_bill b JOIN settlement_bill_item i ON i.settlement_id=b.settlement_id
  LEFT JOIN inventory_batch ib ON ib.batch_id=i.batch_id
  LEFT JOIN receiving_order ro ON ro.receiving_order_id=ib.receiving_order_id
  LEFT JOIN warehouse w ON w.warehouse_id=ro.warehouse_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM supplier_return_credit_line GROUP BY original_item_id) sc
    ON sc.original_item_id=i.item_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM department_return_credit_line GROUP BY original_item_id) dc
    ON dc.original_item_id=i.item_id
 WHERE b.status IN ('pending_confirm','confirmed') AND b.total_amount>0
 GROUP BY b.supplier_id,b.settlement_id,b.settlement_no,b.settlement_period,COALESCE(NULLIF(TRIM(w.campus_name),''),'未归属');
