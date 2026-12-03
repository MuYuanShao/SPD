-- =====================================================================
-- 拣配记录 · 多状态验证数据（补齐「拣配记录」列表的状态覆盖）
-- ---------------------------------------------------------------------
-- 目的：
--   「拣配记录」列表（features/picking-records）此前**只有 signed 一种状态**，
--   导致列表上的操作按钮（尤其是「确认签收」）在首屏永远不出现，
--   无法验证「待签收」按钮及其后续流程；
--   同时也无法验证状态条在不同状态下的色调区分。
--
-- 【本次覆盖的列表】
--   features/picking-records  拣配记录
--     spd_delivery_order（配送单台账）
--
-- 【状态覆盖】
--   picked          已拣货 / 待签收  → 列表出现「确认签收」按钮
--   signed          已签收            → 列表只读，展示签收时间
--   partial_picked  部分拣配          → 展示「部分拣配完成时间」
--   cancelled       已取消            → 展示取消态，签收按钮不出现
--
-- 【造数原则】
--   - 只写**验证用**的只读业务数据，不写任何库存事件（inventory_event），
--     不改动 inventory_balance —— 避免污染库存余额与库存流水；
--   - 严格引用既有主数据（warehouse / sys_dept / product），
--     不新建主数据，保证外键完整；
--   - 关联的 department_requisition 只引用既有申领单，
--     不新建申领单、不改动申领单状态 —— 避免影响「拣配配送」待拣配工作台；
--   - 全部使用「唯一业务编码 + WHERE NOT EXISTS」精确匹配，重复执行幂等。
--
-- 【与既有数据的关系】
--   既有配送单全部是 signed 状态，因此本迁移**只新增 picked / partial_picked /
--   cancelled** 三种状态的配送单，signed 状态继续沿用既有数据。
--
-- 【清理方式】
--   本迁移写入的数据都带固定前缀（SC3-PS-），
--   可按前缀批量删除；见文末「清理参考 SQL」。
-- =====================================================================

-- =====================================================================
-- 1. 拣配记录：spd_delivery_order 9 条
-- ---------------------------------------------------------------------
-- 【查询约束】OperationalClosureReadModel.deliveryRecords：
--   FROM spd_delivery_order d
--     LEFT JOIN department_requisition dr ON dr.requisition_no = d.requisition_no
--   按 d.status / d.create_time / d.dept_name / d.warehouse_name / d.product_code
--   等条件过滤，ORDER BY d.create_time DESC, d.delivery_id DESC。
--
-- 【为什么不新建 department_requisition】
--   拣配记录列表会把配送单 LEFT JOIN 到申领单上，取
--   requisitionCreatedAt（dr.approve_time）与 partialPickingCompletedAt。
--   为让这几个时间列有值，本迁移把新增配送单挂到**既有**的申领单上，
--   这样：
--     - 不新增申领单，不改变任何申领单状态；
--     - 「拣配配送」的待拣配工作台（按申领单查）不受影响。
--
-- 【dept_name / warehouse_name / destination_warehouse_id 的取数】
--   全部从被引用的申领单推导，不写死：
--     dept_name              ← sys_dept.dept_name（申领单的 dept_id）
--     warehouse_name         ← 来源库（一级库）的 warehouse_name
--     destination_warehouse_id ← 申领单的目标库（科室二级库）
--   这样「确认签收」按钮点下去时，requireDeliveryRoute 能取到
--   与配送单一致的「源库 → 目标库」路线。
--
-- 【delivery_type】
--   既有配送单的 delivery_type 为 NULL（历史数据），
--   本迁移显式写 'loose'，与散货拣配一致；
--   列表本身不按 delivery_type 过滤，因此不影响查询结果。
-- =====================================================================

INSERT INTO `spd_delivery_order`
  (`delivery_no`, `requisition_no`, `delivery_type`, `dept_name`, `warehouse_name`,
   `destination_warehouse_id`, `product_code`, `product_name`, `quantity`,
   `allocation_mode`, `status`, `create_time`, `sign_time`, `requisition_type`)
SELECT seed.rn, dr.`requisition_no`, 'loose', sd.`dept_name`, src.`warehouse_name`,
       dr.`warehouse_id`, p.`product_code`, p.`product_name`, seed.qty,
       'loose', seed.st,
       DATE_SUB(NOW(), INTERVAL seed.days_ago DAY),
       CASE WHEN seed.st = 'signed' THEN DATE_SUB(NOW(), INTERVAL seed.days_ago DAY) ELSE NULL END,
       dr.`requisition_type`
  FROM (
  SELECT 'SC3-PS-001' AS rn, 'SL2026111000001' AS rqn, 900001 AS pid, 20 AS qty, 'picked' AS st, 1 AS days_ago
  UNION ALL SELECT 'SC3-PS-002', 'SL2026111000002', 900002, 15, 'picked', 2
  UNION ALL SELECT 'SC3-PS-003', 'SL2026111000003', 900005, 30, 'picked', 3
  UNION ALL SELECT 'SC3-PS-004', 'SL2026111000004', 900001,  8, 'partial_picked', 4
  UNION ALL SELECT 'SC3-PS-005', 'SL2026111000005', 900002, 12, 'partial_picked', 5
  UNION ALL SELECT 'SC3-PS-006', 'SL2026111000006', 900005, 25, 'signed', 6
  UNION ALL SELECT 'SC3-PS-007', 'SL2026111000007', 900001, 10, 'cancelled', 7
  UNION ALL SELECT 'SC3-PS-008', 'SL2026111000008', 900002,  6, 'cancelled', 8
  UNION ALL SELECT 'SC3-PS-009', 'SL2026111000009', 900005, 18, 'picked', 9
) AS seed
JOIN `department_requisition` dr ON dr.`requisition_no` = seed.rqn
JOIN `sys_dept` sd ON sd.`dept_id` = dr.`dept_id` AND sd.`deleted` = 0
JOIN `warehouse` src ON src.`warehouse_id` = dr.`source_warehouse_id`
                     AND src.`deleted` = 0 AND src.`status` = 1
JOIN `product` p ON p.`product_id` = seed.pid AND p.`deleted` = 0
WHERE NOT EXISTS (
  SELECT 1 FROM `spd_delivery_order` d WHERE d.`delivery_no` = seed.rn
);

-- =====================================================================
-- 清理参考 SQL（按需手工执行，本迁移不自动清理）
-- =====================================================================
-- DELETE FROM spd_delivery_order WHERE delivery_no LIKE 'SC3-PS-%';
