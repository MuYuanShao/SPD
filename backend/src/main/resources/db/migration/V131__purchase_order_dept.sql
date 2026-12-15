-- 采购订单归属部门：手工订单显式选择；需求直转继承来源需求科室；存量按来源需求或创建人当前部门回填。
ALTER TABLE `purchase_order`
  ADD COLUMN `dept_id` BIGINT UNSIGNED NULL COMMENT '订单归属部门' AFTER `purchase_type`,
  ADD KEY `idx_purchase_order_dept` (`dept_id`);

UPDATE `purchase_order` po
  JOIN `purchase_demand` pd ON pd.`demand_no` = po.`source_demand_no`
   SET po.`dept_id` = pd.`dept_id`
 WHERE po.`dept_id` IS NULL
   AND po.`source_demand_no` IS NOT NULL;

UPDATE `purchase_order` po
  JOIN `sys_user` u ON u.`user_id` = po.`create_by`
   SET po.`dept_id` = u.`dept_id`
 WHERE po.`dept_id` IS NULL;
