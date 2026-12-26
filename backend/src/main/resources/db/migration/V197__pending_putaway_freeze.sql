-- 仅最后一张关联冻结单解除时，按原冻结事件恢复待上架锁定。
ALTER TABLE warehouse_putaway ADD COLUMN freeze_event_id BIGINT UNSIGNED NULL;
