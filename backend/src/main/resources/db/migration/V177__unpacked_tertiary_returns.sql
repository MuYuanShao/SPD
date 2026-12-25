CREATE TABLE tertiary_loose_return (
    return_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    request_key CHAR(32) NOT NULL UNIQUE,
    operator_id BIGINT UNSIGNED NOT NULL,
    consumption_item_id BIGINT UNSIGNED NOT NULL,
    original_item_id BIGINT UNSIGNED NOT NULL,
    warehouse_id BIGINT UNSIGNED NOT NULL,
    batch_id BIGINT UNSIGNED NOT NULL,
    quantity DECIMAL(18,4) NOT NULL,
    in_event_id BIGINT UNSIGNED NOT NULL UNIQUE,
    flush_no VARCHAR(50) NOT NULL UNIQUE,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CHECK (quantity>0 AND quantity=TRUNCATE(quantity,0)),
    FOREIGN KEY (consumption_item_id) REFERENCES department_consumption_item(item_id),
    FOREIGN KEY (original_item_id) REFERENCES settlement_bill_item(item_id),
    FOREIGN KEY (in_event_id) REFERENCES inventory_event(event_id),
    INDEX ix_return_origin (warehouse_id,batch_id,original_item_id)
);

-- Keep V148's paid-stock semantics. A department credit reduces the returned paid quantity once.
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
    ON r.original_item_id=c.original_item_id;

CREATE VIEW tertiary_loose_return_status AS
SELECT i.item_id,q.label_no,COALESCE(r.qty,0) returned_qty,
       IF(dc.status='confirmed',GREATEST(i.quantity-COALESCE(r.qty,0),0),0) returnable_qty
 FROM department_consumption_item i
 JOIN department_consumption dc ON dc.consumption_id=i.consumption_id AND dc.related_biz_type='quota_package_label'
 JOIN quota_package_label q ON q.label_id=dc.related_biz_id AND q.trace_code_id=i.trace_code_id
 LEFT JOIN (SELECT consumption_item_id,SUM(quantity) qty FROM tertiary_loose_return GROUP BY consumption_item_id) r
   ON r.consumption_item_id=i.item_id
 WHERE i.tertiary_warehouse_id IS NOT NULL AND EXISTS
    (SELECT 1 FROM settlement_bill_item s WHERE s.source_biz_type='department_consumption_item' AND s.source_biz_id=i.item_id);

-- Operational reporting uses net consumption, while settlement always retains its source line.
CREATE VIEW department_consumption_item_net AS
SELECT i.item_id,i.consumption_id,i.product_id,i.batch_id,i.trace_code_id,i.unit_price,i.tertiary_warehouse_id,
       i.quantity-COALESCE(r.returned_qty,0) AS quantity,
       IF(r.returned_qty>0,ROUND((i.quantity-r.returned_qty)*i.unit_price,2),i.amount) AS amount
  FROM department_consumption_item i
  LEFT JOIN tertiary_loose_return_status r ON r.item_id=i.item_id
 WHERE i.quantity>COALESCE(r.returned_qty,0);
