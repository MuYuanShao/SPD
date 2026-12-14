-- 科室消耗幂等：客户端操作号唯一，重复提交返回原消耗单，避免重复出库与重复结算。
ALTER TABLE `department_consumption`
  ADD COLUMN `operation_id` VARCHAR(64) NULL COMMENT '客户端操作幂等键',
  ADD UNIQUE KEY `uk_consumption_operation` (`operation_id`);
