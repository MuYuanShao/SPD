ALTER TABLE inventory_stocktaking
  ADD COLUMN lock_mode VARCHAR(12) NOT NULL DEFAULT 'dynamic',
  ADD INDEX ix_count_lock(warehouse_id,lock_mode,status);
ALTER TABLE inventory_stocktaking_item
  ADD COLUMN responsibility VARCHAR(20),
  ADD COLUMN variance_reason VARCHAR(200),
  ADD COLUMN profit_type VARCHAR(20);
CREATE TABLE stocktaking_quarantine (
 item_id BIGINT UNSIGNED PRIMARY KEY,
 quantity DECIMAL(18,4) NOT NULL,
 status VARCHAR(20) NOT NULL DEFAULT 'isolated',
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB;

CREATE TABLE stocktaking_consumption (
 item_id BIGINT UNSIGNED NOT NULL,
 event_id BIGINT UNSIGNED NOT NULL,
 trace_code_id BIGINT UNSIGNED NOT NULL,
 quantity DECIMAL(18,4) NOT NULL,
 recorded_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY (item_id,event_id,trace_code_id),
 INDEX ix_count_event(event_id,trace_code_id)
) ENGINE=InnoDB;

-- 只跟随真实消耗事件。多批次定数包逐笔扣账，整包扫码只撤销一次。
DELIMITER $$
CREATE TRIGGER count_consumption AFTER INSERT ON inventory_event_trace_code FOR EACH ROW
BEGIN
 INSERT INTO stocktaking_consumption(item_id,event_id,trace_code_id,quantity)
 SELECT i.item_id,e.event_id,NEW.trace_code_id,NEW.linked_quantity
 FROM inventory_event e JOIN inventory_stocktaking s ON s.warehouse_id=e.warehouse_id
 JOIN inventory_stocktaking_item i ON i.stocktaking_id=s.stocktaking_id AND i.product_id=e.product_id
 WHERE e.event_id=NEW.event_id AND e.qty_change<0 AND NEW.linked_quantity>0
 AND e.event_type IN ('high_value_billing_deduct','department_consumption_out','quota_package_scan_out')
 AND s.status IN ('draft','pending') AND s.lock_mode='dynamic'
 AND i.scan_mode IN ('high','quota') AND i.snapshot_event_id<e.event_id;
 IF ROW_COUNT()>0 THEN
   UPDATE inventory_stocktaking_scan sc JOIN stocktaking_consumption c ON c.item_id=sc.item_id
   JOIN inventory_event e ON e.event_id=c.event_id
   SET sc.revoked_at=NOW(),sc.revoked_by=e.operator_id,sc.revoke_reason=CONCAT('盘中消耗，库存流水 ',e.event_no)
   WHERE c.event_id=NEW.event_id AND c.trace_code_id=NEW.trace_code_id
     AND sc.trace_code_id=c.trace_code_id AND sc.revoked_at IS NULL;
   UPDATE inventory_stocktaking_item i JOIN stocktaking_consumption c ON c.item_id=i.item_id
   SET i.system_qty=i.system_qty-c.quantity,
       i.actual_qty=(SELECT COALESCE(SUM(sc.quantity),0) FROM inventory_stocktaking_scan sc
                     WHERE sc.item_id=i.item_id AND sc.revoked_at IS NULL)
   WHERE c.event_id=NEW.event_id AND c.trace_code_id=NEW.trace_code_id AND i.system_qty>=c.quantity;
   UPDATE inventory_stocktaking_item i JOIN stocktaking_consumption c ON c.item_id=i.item_id
   SET i.diff_qty=i.actual_qty-i.system_qty
   WHERE c.event_id=NEW.event_id AND c.trace_code_id=NEW.trace_code_id;
 END IF;
END$$
DELIMITER ;
