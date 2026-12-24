ALTER TABLE settlement_bill_item
    ADD COLUMN attribution_basis VARCHAR(16) NULL COMMENT '出单时采用的院区归属依据',
    ADD COLUMN settlement_campus VARCHAR(160) NULL COMMENT '出单时归属院区';

INSERT INTO system_config(config_type,scope_type,scope_id,config_key,config_value,effective_mode,risk_level)
VALUES ('parameter','global','default','settlement.campus_basis',JSON_QUOTE('receipt'),'realtime','high'),
       ('parameter','global','default','settlement.campus_grouping',JSON_QUOTE('combined'),'realtime','high')
ON DUPLICATE KEY UPDATE config_id=config_id;

CREATE VIEW settlement_batch_campus AS
SELECT ib.batch_id, NULLIF(TRIM(d.campus_name),'') purchase_campus,
       NULLIF(TRIM(w.campus_name),'') receipt_campus
  FROM inventory_batch ib
  LEFT JOIN receiving_order ro ON ro.receiving_order_id=ib.receiving_order_id
  LEFT JOIN warehouse w ON w.warehouse_id=ro.warehouse_id
  LEFT JOIN purchase_order po ON po.purchase_order_id=ro.purchase_order_id
  LEFT JOIN sys_dept d ON d.dept_id=po.dept_id;

-- Freeze the historical V143 attribution before enabling changes to future bills.
UPDATE settlement_bill_item i LEFT JOIN settlement_batch_campus b ON b.batch_id=i.batch_id
   SET i.attribution_basis='receipt',i.settlement_campus=COALESCE(b.receipt_campus,'未归属');

CREATE OR REPLACE VIEW invoice_campus_payable AS
SELECT b.supplier_id,b.settlement_id,b.settlement_no,b.settlement_period,
       COALESCE(i.settlement_campus,bc.receipt_campus,'未归属') AS campus_name,
       SUM(i.amount-COALESCE(sc.credit,0)-COALESCE(dc.credit,0)) AS payable
  FROM settlement_bill b JOIN settlement_bill_item i ON i.settlement_id=b.settlement_id
  LEFT JOIN settlement_batch_campus bc ON bc.batch_id=i.batch_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM supplier_return_credit_line GROUP BY original_item_id) sc
    ON sc.original_item_id=i.item_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM department_return_credit_line GROUP BY original_item_id) dc
    ON dc.original_item_id=i.item_id
 WHERE b.status IN ('pending_confirm','confirmed') AND b.total_amount>0
 GROUP BY b.supplier_id,b.settlement_id,b.settlement_no,b.settlement_period,
          COALESCE(i.settlement_campus,bc.receipt_campus,'未归属');
