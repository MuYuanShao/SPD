-- One original SPD consumption per HIS charge, with immutable batch allocations.
CREATE TABLE low_value_binding_line (
 charge_detail_id BIGINT UNSIGNED NOT NULL,
 consumption_item_id BIGINT UNSIGNED PRIMARY KEY,
 FOREIGN KEY(charge_detail_id) REFERENCES low_value_his_binding(charge_detail_id),
 FOREIGN KEY(consumption_item_id) REFERENCES department_consumption_item(item_id)
);
INSERT INTO low_value_binding_line SELECT charge_detail_id,consumption_item_id FROM low_value_his_binding;

CREATE TABLE low_value_refund (
 refund_id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
 refund_no VARCHAR(100) NOT NULL UNIQUE,
 charge_detail_id BIGINT UNSIGNED NOT NULL,
 operator_id BIGINT UNSIGNED NOT NULL,
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY(charge_detail_id) REFERENCES low_value_his_binding(charge_detail_id)
);
CREATE TABLE low_value_refund_line (
 line_id BIGINT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
 refund_id BIGINT UNSIGNED NOT NULL,
 consumption_item_id BIGINT UNSIGNED NOT NULL,
 quantity DECIMAL(18,4) NOT NULL,
 paid_quantity DECIMAL(18,4) NOT NULL,
 restored_event_id BIGINT UNSIGNED NOT NULL UNIQUE,
 original_item_id BIGINT UNSIGNED,
 amount DECIMAL(18,4) NOT NULL,
 CHECK (quantity>0 AND quantity=TRUNCATE(quantity,0) AND paid_quantity BETWEEN 0 AND quantity AND amount>=0),
 UNIQUE(refund_id,consumption_item_id),
 FOREIGN KEY(refund_id) REFERENCES low_value_refund(refund_id),
 FOREIGN KEY(consumption_item_id) REFERENCES low_value_binding_line(consumption_item_id),
 FOREIGN KEY(restored_event_id) REFERENCES inventory_event(event_id),
 FOREIGN KEY(original_item_id) REFERENCES settlement_bill_item(item_id)
);

ALTER TABLE settlement_bill_item
  DROP CHECK ck_settlement_item_values_v175,
  ADD CONSTRAINT ck_settlement_item_values_v179 CHECK (
    unit_price >= 0 AND (
      (source_biz_type NOT IN ('supplier_return_credit','department_return_credit','his_refund','low_value_his_refund') AND quantity > 0 AND amount >= 0)
      OR (source_biz_type IN ('supplier_return_credit','department_return_credit','his_refund','low_value_his_refund')
          AND quantity < 0 AND amount <= 0 AND ABS(amount - quantity * unit_price) <= 0.01)
    )
  );

CREATE OR REPLACE VIEW invoice_campus_payable AS
SELECT b.supplier_id,b.settlement_id,b.settlement_no,b.settlement_period,
       COALESCE(i.settlement_campus,bc.receipt_campus,'未归属') AS campus_name,
       SUM(i.amount-COALESCE(lv.credit,0)-COALESCE(hr.amount,0)-COALESCE(sc.credit,0)-COALESCE(dc.credit,0)) AS payable
  FROM settlement_bill b JOIN settlement_bill_item i ON i.settlement_id=b.settlement_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM low_value_refund_line GROUP BY original_item_id) lv ON lv.original_item_id=i.item_id
  LEFT JOIN his_refund hr ON hr.original_item_id=i.item_id
  LEFT JOIN settlement_batch_campus bc ON bc.batch_id=i.batch_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM supplier_return_credit_line GROUP BY original_item_id) sc
    ON sc.original_item_id=i.item_id
  LEFT JOIN (SELECT original_item_id,SUM(amount) credit FROM department_return_credit_line GROUP BY original_item_id) dc
    ON dc.original_item_id=i.item_id
 WHERE b.status IN ('pending_confirm','confirmed') AND b.total_amount>0
 GROUP BY b.supplier_id,b.settlement_id,b.settlement_no,b.settlement_period,
          COALESCE(i.settlement_campus,bc.receipt_campus,'未归属');

CREATE OR REPLACE VIEW loose_settled_delta AS
SELECT e.event_id,e.warehouse_id,e.batch_id,e.location_id,
       CASE
         WHEN receipt.item_id IS NOT NULL THEN receipt.quantity -
            COALESCE((SELECT SUM(c.quantity) FROM department_return_credit_line c WHERE c.original_item_id=receipt.item_id),0)
         WHEN inbound.event_id IS NOT NULL THEN inbound.settled_qty
         WHEN dc.status='reversed' THEN 0
         WHEN e.event_type='tertiary_in' THEN COALESCE(pack.quantity,origin.settled_qty,0)
         WHEN issued.event_id IS NOT NULL THEN -issued.settled_qty
         WHEN e.event_type='department_consumption_out' AND dc.status='confirmed'
              AND COALESCE(dc.related_biz_type,'') <> 'quota_package_label' THEN e.qty_change
         ELSE 0
       END AS qty
  FROM inventory_event e
  LEFT JOIN settlement_bill_item receipt ON receipt.source_biz_type='department_receipt' AND receipt.source_biz_id=e.event_id
  LEFT JOIN loose_settled_issue issued ON issued.event_id=e.event_id
  LEFT JOIN loose_settled_issue inbound ON inbound.transfer_in_event_id=e.event_id
  LEFT JOIN department_consumption dc ON e.source_biz_type='department_consumption' AND dc.consumption_id=e.source_biz_id
  LEFT JOIN department_consumption_item ci ON e.event_type='tertiary_in' AND ci.tertiary_in_event_id=e.event_id AND ci.consumption_id=dc.consumption_id
  LEFT JOIN loose_settled_issue origin ON origin.event_id=ci.inventory_issue_event_id
  LEFT JOIN settlement_bill_item pack ON pack.source_biz_type='department_consumption_item' AND pack.source_biz_id=ci.item_id
UNION ALL
SELECT r.in_event_id,r.warehouse_id,r.batch_id,NULL,-c.quantity
  FROM department_return_credit_line c
  JOIN (SELECT original_item_id,warehouse_id,batch_id,MIN(in_event_id) in_event_id
          FROM tertiary_loose_return GROUP BY original_item_id,warehouse_id,batch_id) r
    ON r.original_item_id=c.original_item_id
UNION ALL
SELECT e.event_id,e.warehouse_id,e.batch_id,e.location_id,l.paid_quantity
FROM low_value_refund_line l JOIN inventory_event e ON e.event_id=l.restored_event_id;

CREATE VIEW low_value_refund_sum AS
SELECT consumption_item_id,SUM(quantity) qty FROM low_value_refund_line GROUP BY consumption_item_id;

CREATE OR REPLACE VIEW department_consumption_item_net AS
SELECT i.item_id,i.consumption_id,i.product_id,i.batch_id,i.trace_code_id,i.unit_price,i.tertiary_warehouse_id,i.requisition_type,
       i.quantity-COALESCE(r.returned_qty,lv.qty,0) AS quantity,
       IF(COALESCE(r.returned_qty,lv.qty,0)>0,ROUND((i.quantity-COALESCE(r.returned_qty,lv.qty))*i.unit_price,2),i.amount) AS amount
  FROM department_consumption_item i
  LEFT JOIN tertiary_loose_return_status r ON r.item_id=i.item_id
  LEFT JOIN low_value_refund_sum lv ON lv.consumption_item_id=i.item_id
 WHERE i.quantity>COALESCE(r.returned_qty,lv.qty,0);
