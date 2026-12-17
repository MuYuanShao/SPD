ALTER TABLE inventory_stocktaking ADD COLUMN submitted_by BIGINT UNSIGNED NULL;
ALTER TABLE inventory_stocktaking_item ADD COLUMN prior_actual_qty DECIMAL(18,4) NULL;

-- 保留旧单手录结果，不能将手录数量视为已扫码。
UPDATE inventory_stocktaking_item i JOIN inventory_stocktaking s USING(stocktaking_id)
SET i.prior_actual_qty = i.actual_qty
WHERE s.status IN ('pending','draft') AND i.scan_mode <> 'manual'
  AND NOT EXISTS (SELECT 1 FROM inventory_stocktaking_scan sc WHERE sc.item_id=i.item_id);

ALTER TABLE inventory_stocktaking_scan
    ADD COLUMN revoked_by BIGINT UNSIGNED NULL,
    ADD COLUMN revoked_at DATETIME NULL,
    ADD COLUMN revoke_reason VARCHAR(500) NULL,
    ADD COLUMN active_trace_id BIGINT UNSIGNED GENERATED ALWAYS AS
        (IF(revoked_at IS NULL, trace_code_id, NULL)) STORED,
    DROP INDEX uk_sheet_trace,
    ADD UNIQUE KEY uk_sheet_active_trace(stocktaking_id, active_trace_id);
