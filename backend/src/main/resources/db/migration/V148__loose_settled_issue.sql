-- 签收结算由原单及退库冲销行确定。散货扣减的已结算份额独立留存，不改写库存事件。
CREATE TABLE loose_settled_issue (
    event_id BIGINT UNSIGNED PRIMARY KEY,
    settled_qty DECIMAL(18,4) NOT NULL,
    transfer_in_event_id BIGINT UNSIGNED NULL UNIQUE,
    FOREIGN KEY (event_id) REFERENCES inventory_event(event_id),
    FOREIGN KEY (transfer_in_event_id) REFERENCES inventory_event(event_id),
    CHECK (settled_qty >= 0)
) ENGINE=InnoDB;

CREATE INDEX idx_event_loose_origin ON inventory_event(warehouse_id,batch_id,location_id,event_type);

-- 已反消耗的出入库对同时排除。拆包入三级库按已触发结算的明细计算。
CREATE VIEW loose_settled_delta AS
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
  LEFT JOIN settlement_bill_item pack ON pack.source_biz_type='department_consumption_item' AND pack.source_biz_id=ci.item_id;
