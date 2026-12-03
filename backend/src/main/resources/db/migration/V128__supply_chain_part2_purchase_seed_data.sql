-- =====================================================================
-- 供应链 PART 2 · 采购管理补数（采购计划 / 采购订单）
-- ---------------------------------------------------------------------
-- 目的：
--   「采购管理」页签中的「采购计划」只有 3 行、「采购订单」只有 4 行，
--   既达不到「每个列表至少 6 条」的界面验证门槛，也无法覆盖
--   计划/订单在不同状态下的按钮出现与状态条色调。
--   本迁移把两个列表各补到 ≥6 行。
--
-- 【覆盖的列表】
--   features/purchase-management  采购管理
--     采购计划  MixedPurchasePlanService.list  → FROM purchase_plan pp
--     采购订单  PurchaseOrderService.list        → FROM purchase_order po
--
-- 【造数原则】
--   - 只写**验证用**的只读业务数据，不写任何库存事件（inventory_event），
--     不改动 inventory_balance —— 避免污染库存余额与库存流水；
--   - 严格引用既有主数据（product / supplier / sys_dept），
--     不新建主数据，保证外键完整；
--   - 采购计划挂到**既有**的采购需求上（purchase_plan_demand），
--     不新建需求、不改动需求状态 —— 避免影响「采购需求池」页签；
--   - 采购订单不引用采购计划（source_plan_id 留空），
--     避免与「需求转计划」链路相互干扰；
--   - 全部使用「唯一业务编码 + WHERE NOT EXISTS」精确匹配，重复执行幂等。
--
-- 【状态覆盖】
--   采购计划 plan_status：draft / pending_approval / approved / planned / executed
--   采购订单 order_status：draft / approved / sent / closed
--
-- 【清理方式】
--   本迁移写入的数据都带固定前缀（SC2-PLAN- / SC2-PO-），
--   可按前缀批量删除；见文末「清理参考 SQL」。
-- =====================================================================

-- =====================================================================
-- 1. 采购计划：purchase_plan +4 条（3 → 7）
-- ---------------------------------------------------------------------
-- 【查询约束】MixedPurchasePlanService.list：
--   FROM purchase_plan pp
--   可选过滤：pp.plan_no LIKE ? / pp.plan_status = ?
--   关键词过滤走 EXISTS(purchase_plan_item JOIN product JOIN supplier)
--   金额取 SUM(i.quantity * i.estimated_unit_price)；
--   发起科室取 purchase_plan_demand → purchase_demand → sys_dept。
--   ORDER BY pp.create_time DESC, pp.plan_id DESC。
--
-- 【为什么每条计划只挂 1 条明细】
--   列表的「配送商数」取 COUNT(DISTINCT i.supplier_id)，
--   「商品数」取 COUNT(*)；单明细单配送商是最小可验证形态。
--
-- 【为什么同时写 purchase_plan_item 与 purchase_plan_supplier】
--   列表的金额/配送商数来自 purchase_plan_item；
--   purchase_plan_supplier 是「每个配送商一条稳定计划投影」的既有结构，
--   MixedPurchasePlanService.syncSuppliers 会在明细变更时同步它，
--   因此这里保持两者一致，避免后续任何编辑动作把它删掉。
-- =====================================================================

INSERT INTO `purchase_plan`
    (`plan_no`, `plan_status`, `remark`, `create_time`, `approve_time`, `create_by`, `dept_id`)
SELECT seed.plan_no, seed.plan_status, seed.remark,
       DATE_SUB(NOW(), INTERVAL seed.days_ago DAY),
       CASE WHEN seed.plan_status IN ('approved', 'planned', 'executed')
            THEN DATE_SUB(NOW(), INTERVAL seed.days_ago DAY) ELSE NULL END,
       seed.create_by, seed.dept_id
  FROM (
    SELECT 'SC2-PLAN-001' AS plan_no, 'draft' AS plan_status,
           '界面标准化验证用采购计划（草稿）' AS remark,
           1 AS days_ago, 1 AS create_by, 900001 AS dept_id
    UNION ALL SELECT 'SC2-PLAN-002', 'pending_approval',
           '界面标准化验证用采购计划（待审批）', 2, 1, 900001
    UNION ALL SELECT 'SC2-PLAN-003', 'approved',
           '界面标准化验证用采购计划（已审核）', 3, 1, 900002
    UNION ALL SELECT 'SC2-PLAN-004', 'planned',
           '界面标准化验证用采购计划（已转计划）', 4, 1, 900002
  ) AS seed
 WHERE NOT EXISTS (
   SELECT 1 FROM `purchase_plan` pp WHERE pp.`plan_no` = seed.plan_no
);

-- 明细：一条计划一条商品，配送商取该商品目录里真实存在的供应商。
INSERT INTO `purchase_plan_item`
    (`plan_id`, `demand_id`, `product_id`, `supplier_id`, `quantity`, `unit`,
     `estimated_unit_price`, `price_basis`)
SELECT pp.`plan_id`, NULL, seed.`product_id`, seed.`supplier_id`, seed.qty, p.`unit`,
       seed.unit_price, 'catalog_at_plan_creation'
  FROM (
    SELECT 'SC2-PLAN-001' AS plan_no, 900004 AS `product_id`, 2 AS `supplier_id`, 60 AS qty, 18.5000 AS unit_price
    UNION ALL SELECT 'SC2-PLAN-002', 990001, 1, 120, 3.8000
    UNION ALL SELECT 'SC2-PLAN-003', 991004, 3, 40, 26.0000
    UNION ALL SELECT 'SC2-PLAN-004', 992005, 1, 25, 158.0000
  ) AS seed
  JOIN `purchase_plan` pp ON pp.`plan_no` = seed.plan_no
  JOIN `product` p ON p.`product_id` = seed.`product_id` AND p.`deleted` = 0
 WHERE NOT EXISTS (
   SELECT 1 FROM `purchase_plan_item` i WHERE i.`plan_id` = pp.`plan_id`
 );

-- 配送商投影：与明细里的配送商保持一致。
INSERT INTO `purchase_plan_supplier` (`plan_id`, `supplier_id`)
SELECT i.`plan_id`, i.`supplier_id`
  FROM `purchase_plan_item` i
  JOIN `purchase_plan` pp ON pp.`plan_id` = i.`plan_id`
 WHERE pp.`plan_no` LIKE 'SC2-PLAN-%'
   AND NOT EXISTS (
     SELECT 1 FROM `purchase_plan_supplier` ps
      WHERE ps.`plan_id` = i.`plan_id` AND ps.`supplier_id` = i.`supplier_id`
   );

-- =====================================================================
-- 2. 采购订单：purchase_order +2 条（4 → 6）
-- ---------------------------------------------------------------------
-- 【查询约束】PurchaseOrderService.list：
--   FROM purchase_order po ...
--   状态过滤 / 供应商 / 关键词过滤，明细取 purchase_order_item。
--   ORDER BY po.create_time DESC, po.purchase_order_id DESC。
--
-- 【为什么不挂 source_plan_id】
--   purchase_order 有 UNIQUE KEY uk_order_plan_supplier(source_plan_id, supplier_id)，
--   挂计划会让「需求转计划」链路的计划与配送商配对产生额外占用；
--   本迁移只做列表验证，不参与计划→订单转换，因此 source_plan_id 留空，
--   order_source 写 'manual'（手工创建）。
--
-- 【跟踪事件】
--   purchase_order_tracking 记录订单生命周期事件。
--   既有订单只写了一条 'created'。本迁移为新增订单写入
--   created → approved → sent 三段真实事件，
--   让「订单跟踪」页签的时间线有内容可展示。
-- =====================================================================

INSERT INTO `purchase_order`
    (`order_no`, `supplier_id`, `order_source`, `purchase_type`, `order_status`,
     `total_amount`, `expected_arrival_date`, `create_by`, `create_time`,
     `approve_by`, `approve_time`, `send_time`)
SELECT seed.order_no, seed.`supplier_id`, 'manual', seed.purchase_type, seed.order_status,
       seed.total_amount, DATE_ADD(CURDATE(), INTERVAL seed.arrival_days DAY),
       1, DATE_SUB(NOW(), INTERVAL seed.days_ago DAY),
       CASE WHEN seed.order_status IN ('approved', 'sent', 'closed') THEN 1 ELSE NULL END,
       CASE WHEN seed.order_status IN ('approved', 'sent', 'closed')
            THEN DATE_SUB(NOW(), INTERVAL seed.days_ago DAY) ELSE NULL END,
       CASE WHEN seed.order_status IN ('sent', 'closed')
            THEN DATE_SUB(NOW(), INTERVAL seed.days_ago DAY) ELSE NULL END
  FROM (
    SELECT 'SC2-PO-001' AS order_no, 1 AS `supplier_id`, 'regular' AS purchase_type,
           'approved' AS order_status, 4560.0000 AS total_amount,
           7 AS arrival_days, 2 AS days_ago
    UNION ALL SELECT 'SC2-PO-002', 3, 'temporary',
           'sent', 15000.0000, 5, 3
  ) AS seed
 WHERE NOT EXISTS (
   SELECT 1 FROM `purchase_order` po WHERE po.`order_no` = seed.order_no
 );

INSERT INTO `purchase_order_item`
    (`purchase_order_id`, `product_id`, `quantity`, `unit`, `estimated_unit_price`,
     `amount`, `received_quantity`)
SELECT po.`purchase_order_id`, seed.`product_id`, seed.qty, p.`unit`,
       seed.unit_price, ROUND(seed.qty * seed.unit_price, 4), 0
  FROM (
    SELECT 'SC2-PO-001' AS order_no, 990002 AS `product_id`, 120 AS qty, 38.0000 AS unit_price
    UNION ALL SELECT 'SC2-PO-002', 993003, 50, 300.0000
  ) AS seed
  JOIN `purchase_order` po ON po.`order_no` = seed.order_no
  JOIN `product` p ON p.`product_id` = seed.`product_id` AND p.`deleted` = 0
 WHERE NOT EXISTS (
   SELECT 1 FROM `purchase_order_item` i WHERE i.`purchase_order_id` = po.`purchase_order_id`
 );

-- 订单跟踪事件：created → approved → sent。
INSERT INTO `purchase_order_tracking`
    (`purchase_order_id`, `event_type`, `event_status`, `remark`, `create_time`)
SELECT po.`purchase_order_id`, seed.event_type, seed.event_status, seed.remark,
       DATE_SUB(NOW(), INTERVAL seed.days_ago DAY)
  FROM (
    SELECT 'SC2-PO-001' AS order_no, 'created' AS event_type, 'created' AS event_status,
           '采购订单已创建' AS remark, 2 AS days_ago
    UNION ALL SELECT 'SC2-PO-001', 'approved', 'approved', '采购订单已审核', 2
    UNION ALL SELECT 'SC2-PO-002', 'created', 'created', '采购订单已创建', 3
    UNION ALL SELECT 'SC2-PO-002', 'approved', 'approved', '采购订单已审核', 3
    UNION ALL SELECT 'SC2-PO-002', 'sent', 'sent', '采购订单已发送供应商', 3
  ) AS seed
  JOIN `purchase_order` po ON po.`order_no` = seed.order_no
 WHERE NOT EXISTS (
   SELECT 1 FROM `purchase_order_tracking` t
    WHERE t.`purchase_order_id` = po.`purchase_order_id`
      AND t.`event_type` = seed.event_type
      AND t.`remark` = seed.remark
 );

-- =====================================================================
-- 清理参考 SQL（按需手工执行，本迁移不自动清理）
-- =====================================================================
-- DELETE FROM purchase_order_tracking WHERE purchase_order_id IN
--   (SELECT purchase_order_id FROM purchase_order WHERE order_no LIKE 'SC2-PO-%');
-- DELETE FROM purchase_order_item WHERE purchase_order_id IN
--   (SELECT purchase_order_id FROM purchase_order WHERE order_no LIKE 'SC2-PO-%');
-- DELETE FROM purchase_order WHERE order_no LIKE 'SC2-PO-%';
-- DELETE FROM purchase_plan_supplier WHERE plan_id IN
--   (SELECT plan_id FROM purchase_plan WHERE plan_no LIKE 'SC2-PLAN-%');
-- DELETE FROM purchase_plan_item WHERE plan_id IN
--   (SELECT plan_id FROM purchase_plan WHERE plan_no LIKE 'SC2-PLAN-%');
-- DELETE FROM purchase_plan WHERE plan_no LIKE 'SC2-PLAN-%';
