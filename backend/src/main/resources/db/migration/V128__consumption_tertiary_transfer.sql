-- 二级库扫码消耗后转入三级库：记录三级库与入库事件，供追溯与对账。
ALTER TABLE `department_consumption_item`
  ADD COLUMN `tertiary_warehouse_id` BIGINT UNSIGNED NULL COMMENT '转入的三级库',
  ADD COLUMN `tertiary_in_event_id` BIGINT UNSIGNED NULL COMMENT '三级库入库事件';

CREATE INDEX `idx_consumption_item_tertiary` ON `department_consumption_item` (`tertiary_warehouse_id`);
