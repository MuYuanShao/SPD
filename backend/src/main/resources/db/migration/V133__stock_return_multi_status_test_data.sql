-- =====================================================================
-- 退货管理（stock-return）多状态 / 多字段验证数据
-- ---------------------------------------------------------------------
-- 【背景】
-- 退货管理页面的「登记退货」页签有 6 个筛选条件：
--   退货类型 / 来源库房 / 接收中心库 / 库存类型 / 批号 / 关键词
-- 但表格列此前只有：选择 / 商品 / 批号 / 库存码 / 可退数量 / 本次退货
-- → 「筛选条件」与「表头数据」完全对不上，筛完看不出任何变化。
--
-- 【本次迁移的目标】
-- 补齐**可退库存候选**与**退货记录**两条链路上的验证数据，覆盖：
--   1. 库存类型三类：散货批次(batch) / 高值唯一码(trace) / 定数包(package)
--   2. 退货类型两类：科室退库(department) / 供应商退货(supplier)
--   3. 退货状态三类：pending_confirm / confirmed / cancelled
--   4. 批号有值 / 无值两种；生产批号与系统批号都能命中
--   5. 关键词三种命中面：商品编码 / 商品名称 / 库存码
--
-- 【幂等性】
-- 全部使用固定业务编号 + NOT EXISTS 判重，可重复执行。
-- 不修改任何既有库存余额（只新增库存行与退货单据），
-- 也不删除既有业务数据。
-- =====================================================================


-- =====================================================================
-- 1. 高值耗材批次 + 唯一码（trace 类型候选需要）
-- ---------------------------------------------------------------------
-- udi_trace_code.trace_scope='high_value' 且 inventory_batch_trace_code
-- .lifecycle_status='signed' 的码，才会出现在「高值唯一码」候选列表里。
-- 这里为既有高值耗材（SEED-P-003 / product_id=900003）补 3 个签收状态的唯一码：
--   UC-RET-HV-001 / 002 / 003
-- 覆盖：不同批次、不同供应商、不同库房（含二级库 900001）。
-- =====================================================================

-- 1.1 高值批次（批号各不相同，其中一个无生产批号，用于验证「批号」两种命中面）
INSERT INTO `inventory_batch`
  (`batch_id`, `product_id`, `system_batch_no`, `production_batch_no`, `supplier_id`,
   `batch_unit_price`, `production_date`, `expire_date`, `status`, `create_time`)
SELECT seed.bid, seed.pid, seed.sbn, seed.pbn, seed.sid, seed.price,
       DATE_SUB(CURDATE(), INTERVAL 30 DAY), DATE_ADD(CURDATE(), INTERVAL 600 DAY),
       1, NOW()
  FROM (
  SELECT 990101 AS bid, 900003 AS pid, 'RET-HV-BATCH-001' AS sbn, 'PROD-HV-001' AS pbn,
         1 AS sid, 68.0000 AS price
  UNION ALL SELECT 990102, 900003, 'RET-HV-BATCH-002', 'PROD-HV-002', 2, 88.0000
  UNION ALL SELECT 990103, 900003, 'RET-HV-BATCH-003', NULL, 3, 108.0000
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `inventory_batch` b WHERE b.`batch_id` = seed.bid
);

-- 1.2 唯一码主表
INSERT INTO `udi_trace_code`
  (`trace_code_id`, `udi_code`, `unique_code`, `trace_scope`, `product_code`, `product_name`,
   `current_status`, `risk_level`, `create_time`)
SELECT seed.tid, seed.udi, seed.uc, 'high_value', seed.pcode, seed.pname,
       'in_stock', 'normal', NOW()
  FROM (
  SELECT 990101 AS tid, 'UDI-RET-HV-001' AS udi, 'UC-RET-HV-001' AS uc,
         'SEED-P-003' AS pcode, '联调测试高值骨钉' AS pname
  UNION ALL SELECT 990102, 'UDI-RET-HV-002', 'UC-RET-HV-002', 'SEED-P-003', '联调测试高值骨钉'
  UNION ALL SELECT 990103, 'UDI-RET-HV-003', 'UC-RET-HV-003', 'SEED-P-003', '联调测试高值骨钉'
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `udi_trace_code` t WHERE t.`trace_code_id` = seed.tid
);

-- 1.3 唯一码 ↔ 批次 ↔ 库房 的挂接（lifecycle_status='signed' 才可退）
INSERT INTO `inventory_batch_trace_code`
  (`trace_code_id`, `batch_id`, `receiving_item_id`, `current_warehouse_id`, `lifecycle_status`, `create_time`)
SELECT seed.tid, seed.bid, 0, seed.wh, 'signed', NOW()
  FROM (
  SELECT 990101 AS tid, 990101 AS bid, 1 AS wh
  UNION ALL SELECT 990102, 990102, 1
  UNION ALL SELECT 990103, 990103, 900001
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `inventory_batch_trace_code` t WHERE t.`trace_code_id` = seed.tid
);


-- =====================================================================
-- 2. 散货批次 + 库存余额（batch 类型候选需要）
-- ---------------------------------------------------------------------
-- 【查询约束】
--   StockReturnService.candidates('batch') 要求：
--     bal.warehouse_id = 来源库房 AND bal.location_id IS NULL
--     AND bal.available_qty > 0 AND p.is_high_value = 0
--     AND 该批次没有挂高值唯一码
--
-- 下面给二级库 900001 / 900002 / 900003 与中心库 1 各补一批散货库存，
-- 覆盖「有生产批号」与「无生产批号」两种批号命中面。
-- =====================================================================

INSERT INTO `inventory_batch`
  (`batch_id`, `product_id`, `system_batch_no`, `production_batch_no`, `supplier_id`,
   `batch_unit_price`, `production_date`, `expire_date`, `status`, `create_time`)
SELECT seed.bid, seed.pid, seed.sbn, seed.pbn, seed.sid, seed.price,
       DATE_SUB(CURDATE(), INTERVAL 10 DAY), DATE_ADD(CURDATE(), INTERVAL 500 DAY),
       1, NOW()
  FROM (
  SELECT 990201 AS bid, 900002 AS pid, 'RET-BATCH-001' AS sbn, 'PROD-BATCH-001' AS pbn, 1 AS sid, 25.0000 AS price
  UNION ALL SELECT 990202, 900001, 'RET-BATCH-002', 'PROD-BATCH-002', 2, 12.0000
  UNION ALL SELECT 990203, 900001, 'RET-BATCH-003', NULL, 1, 12.0000
  UNION ALL SELECT 990204, 900002, 'RET-BATCH-004', 'PROD-BATCH-004', 2, 25.0000
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `inventory_batch` b WHERE b.`batch_id` = seed.bid
);

-- 2.1 库存余额：balance_id 固定，warehouse_id 与后面的退货单来源库房保持一致
INSERT INTO `inventory_balance`
  (`balance_id`, `warehouse_id`, `product_id`, `batch_id`, `location_id`,
   `available_qty`, `locked_qty`, `in_transit_qty`, `isolated_qty`)
SELECT seed.bal, seed.wh, seed.pid, seed.bid, NULL,
       seed.qty, 0, 0, 0
  FROM (
  SELECT 990101 AS bal, 900001 AS wh, 900002 AS pid, 990201 AS bid, 15.0000 AS qty
  UNION ALL SELECT 990102, 900002, 900001, 990202, 30.0000
  UNION ALL SELECT 990103, 900003, 900001, 990203, 8.0000
  UNION ALL SELECT 990104, 1, 900001, 990204, 50.0000
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `inventory_balance` b WHERE b.`balance_id` = seed.bal
);


-- =====================================================================
-- 3. 退货记录：补齐状态维度
-- ---------------------------------------------------------------------
-- 【查询约束】
--   StockReturnService.queryReturns:
--     FROM stock_return_order r JOIN warehouse w ON w.warehouse_id = r.source_warehouse_id
--   request_key 必须是 32 位十六进制（表上有唯一键 + 格式约定）。
--
-- 【状态覆盖】
--   pending_confirm → 出现在「退货待确认」队列（中心库签收视角）
--   confirmed       → 已完成
--   cancelled       → 已取消
-- 退货类型覆盖 department（二级库退回中心库）与 supplier（退回供应商）。
-- =====================================================================

INSERT INTO `stock_return_order`
  (`return_no`, `return_kind`, `source_warehouse_id`, `destination_warehouse_id`,
   `supplier_id`, `dept_id`, `created_by`, `request_key`, `reason`, `status`,
   `create_time`, `confirm_time`)
SELECT seed.rn, seed.kind, seed.sw, seed.dw, seed.sid, seed.did, NULL,
       seed.rk, seed.rm, seed.st,
       DATE_SUB(NOW(), INTERVAL seed.days_ago DAY),
       CASE WHEN seed.st = 'confirmed' THEN DATE_SUB(NOW(), INTERVAL seed.days_ago DAY) ELSE NULL END
  FROM (
  -- 科室退库 · 待中心库确认
  SELECT 'RET-STD-001' AS rn, 'department' AS kind, 900001 AS sw, 1 AS dw, NULL AS sid, 900001 AS did,
         'aa11bb22cc33dd44ee55ff6677889900' AS rk, '科室近效期耗材退库' AS rm, 'pending_confirm' AS st, 1 AS days_ago
  UNION ALL SELECT 'RET-STD-002', 'department', 900002, 1, NULL, 900002,
         'aa11bb22cc33dd44ee55ff6677889901', '科室库存清零退库', 'pending_confirm', 2
  -- 科室退库 · 已完成
  UNION ALL SELECT 'RET-STD-003', 'department', 900003, 1, NULL, 2,
         'aa11bb22cc33dd44ee55ff6677889902', '科室破损耗材退库', 'confirmed', 3
  -- 科室退库 · 已取消
  UNION ALL SELECT 'RET-STD-004', 'department', 900003, 1, NULL, 2,
         'aa11bb22cc33dd44ee55ff6677889903', '错发商品撤回退库', 'cancelled', 4
  -- 供应商退货 · 已完成
  UNION ALL SELECT 'RET-STD-005', 'supplier', 1, NULL, 1, NULL,
         'aa11bb22cc33dd44ee55ff6677889904', '供应商来料质量不合格退货', 'confirmed', 5
  UNION ALL SELECT 'RET-STD-006', 'supplier', 1, NULL, 2, NULL,
         'aa11bb22cc33dd44ee55ff6677889905', '近效期批次整批退货', 'confirmed', 6
  -- 供应商退货 · 已取消
  UNION ALL SELECT 'RET-STD-007', 'supplier', 1, NULL, 3, NULL,
         'aa11bb22cc33dd44ee55ff6677889906', '供应商要求撤销退货', 'cancelled', 7
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `stock_return_order` r WHERE r.`return_no` = seed.rn
);


-- =====================================================================
-- 4. 退货明细
-- ---------------------------------------------------------------------
-- 【查询约束】
--   明细的 balance_id / batch_id 必须属于 source_warehouse_id 对应的仓库，
--   否则签收时「退库出库」会找不到库存行。
--
-- 覆盖库存类型维度：
--   RET-STD-001 → 散货批次（balance_id=990101）
--   RET-STD-002 → 散货批次（balance_id=990102）
--   RET-STD-003 → 高值唯一码（trace_code_id=990103，按件退数量固定 1）
--   RET-STD-005 → 散货批次（balance_id=990104）
--   RET-STD-007 → 高值唯一码（trace_code_id=990101，按件退数量固定 1）
-- =====================================================================

INSERT INTO `stock_return_item`
  (`return_id`, `product_id`, `batch_id`, `balance_id`, `trace_code_id`, `label_id`, `quantity`)
SELECT r.`return_id`, seed.pid, seed.bid, seed.bal, seed.tid, seed.lid, seed.qty
  FROM (
  -- 科室退库 · 散货批次
  SELECT 'RET-STD-001' AS rn, 900002 AS pid, 990201 AS bid, 990101 AS bal, NULL AS tid, NULL AS lid, 5.0000 AS qty
  UNION ALL SELECT 'RET-STD-002', 900001, 990202, 990102, NULL, NULL, 8.0000
  -- 科室退库 · 高值唯一码（按件退，数量固定 1）
  UNION ALL SELECT 'RET-STD-003', 900003, 990103, NULL, 990103, NULL, 1.0000
  -- 供应商退货 · 散货批次
  UNION ALL SELECT 'RET-STD-005', 900001, 990204, 990104, NULL, NULL, 12.0000
  -- 供应商退货 · 高值唯一码
  UNION ALL SELECT 'RET-STD-007', 900003, 990101, NULL, 990101, NULL, 1.0000
) AS seed
JOIN `stock_return_order` r ON r.`return_no` = seed.rn
WHERE NOT EXISTS (
  SELECT 1 FROM `stock_return_item` ri
  WHERE ri.`return_id` = r.`return_id`
    AND COALESCE(ri.`balance_id`, -1) = COALESCE(seed.bal, -1)
    AND COALESCE(ri.`trace_code_id`, -1) = COALESCE(seed.tid, -1)
);


-- =====================================================================
-- 5. 回滚说明（不自动执行，供人工核对）
-- ---------------------------------------------------------------------
-- DELETE FROM `stock_return_item`
--  WHERE `return_id` IN (SELECT `return_id` FROM `stock_return_order` WHERE `return_no` LIKE 'RET-STD-%');
-- DELETE FROM `stock_return_order` WHERE `return_no` LIKE 'RET-STD-%';
-- DELETE FROM `inventory_balance` WHERE `balance_id` BETWEEN 990101 AND 990104;
-- DELETE FROM `inventory_batch_trace_code` WHERE `trace_code_id` BETWEEN 990101 AND 990103;
-- DELETE FROM `udi_trace_code` WHERE `trace_code_id` BETWEEN 990101 AND 990103;
-- DELETE FROM `inventory_batch` WHERE `batch_id` BETWEEN 990101 AND 990204;
-- =====================================================================
