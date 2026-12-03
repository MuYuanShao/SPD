-- =====================================================================
-- 供应链业务模块 · 二次验证数据（补足列表条数下限）
-- ---------------------------------------------------------------------
-- 目的：
--   供应链模块共有 20+ 个菜单列表，验证时发现部分列表**首屏 0 条**，
--   无法进行二次测试（分页、筛选、空状态、操作列宽度都无法验证）。
--   本迁移为这些列表补足验证数据，使每个列表首屏**至少 6 条**。
--
-- 【本次覆盖的列表（按菜单）】
--   1. features/receiving-acceptance   收货验收（待收货页签）
--        receiving_order + receiving_order_item
--   2. features/invoice-management      发票管理
--        supplier_invoice
--   3. features/stock-return            退货管理
--        stock_return_order + stock_return_item
--   4. features/stocktaking-management  盘点管理
--        inventory_stocktaking + inventory_stocktaking_item
--   5. features/batch-price-adjustment  价格调整
--        batch_price_adjustment
--   6. features/recall-isolation        召回与隔离
--        recall_event
--
-- 【造数原则】
--   - 只写**验证用**的只读业务数据，不写任何库存事件（inventory_event），
--     不改动 inventory_balance —— 避免污染库存余额与库存流水；
--   - 严格引用既有主数据（supplier / warehouse / sys_dept / product /
--     inventory_batch / inventory_balance），
--     不新建主数据，保证外键完整；
--   - 退货明细与盘点明细的 balance_id 所属仓库，必须与单据的
--     source_warehouse_id / warehouse_id 一致，避免业务校验失败；
--   - 全部使用「唯一业务编码 + WHERE NOT EXISTS」精确匹配，重复执行幂等。
--
-- 【依赖链】
--   supplier + warehouse + product（既有）
--     └─ receiving_order + receiving_order_item
--   supplier（既有）
--     └─ supplier_invoice
--   warehouse + supplier + product + inventory_balance（既有）
--     └─ stock_return_order + stock_return_item
--   warehouse + product + inventory_balance（既有）
--     └─ inventory_stocktaking + inventory_stocktaking_item
--   inventory_batch（既有）
--     └─ batch_price_adjustment
--   product + warehouse + inventory_batch（既有）
--     └─ recall_event
--
-- 【清理方式】
--   本迁移写入的数据都带固定前缀（SC2-），
--   可按前缀批量删除；见文末「清理参考 SQL」。
-- =====================================================================

-- =====================================================================
-- 1. 收货验收：待收货（draft）收货单 8 条
-- ---------------------------------------------------------------------
-- 【为什么要单独造 draft 单】
--   现有 7 条收货单全部是 approved 状态，
--   而「收货验收」页面默认停在「待收货」页签（statusGroup=pending），
--   因此首屏显示 0 条。这里补 8 条 draft 单，让「待收货」页签有数据可测。
--   状态覆盖：draft 为主，另外混入 2 条 rejected（已驳回），
--   便于验证状态条色调与筛选联动。
-- =====================================================================

INSERT INTO `receiving_order`
  (`receiving_no`, `purchase_order_id`, `supplier_id`, `warehouse_id`,
   `receiving_status`, `receiving_type`, `is_agent`, `remark`, `create_time`, `receive_time`)
SELECT seed.rn, NULL, seed.sid, seed.wid, seed.st, 'normal', 0, seed.rm,
       DATE_SUB(NOW(), INTERVAL seed.days_ago DAY),
       DATE_SUB(NOW(), INTERVAL seed.days_ago DAY)
  FROM (
  SELECT 'SC2-RCV-001' AS rn, 1 AS sid, 1 AS wid, 'draft' AS st, 1 AS days_ago, '药械科一次性注射器到货待验收' AS rm
  UNION ALL SELECT 'SC2-RCV-002', 2, 1, 'draft', 2, '医用外科口罩到货待验收'
  UNION ALL SELECT 'SC2-RCV-003', 2, 900001, 'draft', 3, '一次性使用输液器到货待验收'
  UNION ALL SELECT 'SC2-RCV-004', 3, 900002, 'draft', 4, '一次性无菌手套到货待验收'
  UNION ALL SELECT 'SC2-RCV-005', 1, 1, 'draft', 5, '医用脱脂纱布到货待验收'
  UNION ALL SELECT 'SC2-RCV-006', 2, 900003, 'draft', 6, '医用胶带到货待验收'
  UNION ALL SELECT 'SC2-RCV-007', 1, 1, 'rejected', 7, '外包装破损，数量不符，已驳回'
  UNION ALL SELECT 'SC2-RCV-008', 3, 900002, 'rejected', 8, '效期不足 6 个月，已驳回'
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `receiving_order` ro WHERE ro.`receiving_no` = seed.rn
);

-- 收货明细：每张收货单 2 条明细，商品取既有非高值商品
INSERT INTO `receiving_order_item`
  (`receiving_order_id`, `product_id`, `production_batch_no`, `udi_code`,
   `production_date`, `expire_date`, `quantity`, `qualified_quantity`,
   `unqualified_quantity`, `unit_price`, `amount`)
SELECT ro.`receiving_order_id`, p.`product_id`, seed.pbn, NULL,
       CAST(DATE_SUB(NOW(), INTERVAL 60 DAY) AS DATE),
       CAST(DATE_ADD(NOW(), INTERVAL 500 DAY) AS DATE),
       seed.qty, seed.qty, 0, seed.price, seed.qty * seed.price
  FROM (
  SELECT 'SC2-RCV-001' AS rn, 900001 AS pid, 'SC2B-001-A' AS pbn, 20 AS qty, 12.0000 AS price
  UNION ALL SELECT 'SC2-RCV-001', 900002, 'SC2B-001-B', 10, 25.0000
  UNION ALL SELECT 'SC2-RCV-002', 900001, 'SC2B-002-A', 40, 12.0000
  UNION ALL SELECT 'SC2-RCV-002', 900005, 'SC2B-002-B', 60, 8.0000
  UNION ALL SELECT 'SC2-RCV-003', 900002, 'SC2B-003-A', 30, 25.0000
  UNION ALL SELECT 'SC2-RCV-003', 900001, 'SC2B-003-B', 50, 12.0000
  UNION ALL SELECT 'SC2-RCV-004', 900001, 'SC2B-004-A', 25, 12.0000
  UNION ALL SELECT 'SC2-RCV-004', 900005, 'SC2B-004-B', 15, 8.0000
  UNION ALL SELECT 'SC2-RCV-005', 900001, 'SC2B-005-A', 35, 12.0000
  UNION ALL SELECT 'SC2-RCV-005', 900002, 'SC2B-005-B', 12, 25.0000
  UNION ALL SELECT 'SC2-RCV-006', 900005, 'SC2B-006-A', 45, 8.0000
  UNION ALL SELECT 'SC2-RCV-006', 900001, 'SC2B-006-B', 18, 12.0000
  UNION ALL SELECT 'SC2-RCV-007', 900001, 'SC2B-007-A', 22, 12.0000
  UNION ALL SELECT 'SC2-RCV-007', 900002, 'SC2B-007-B', 9, 25.0000
  UNION ALL SELECT 'SC2-RCV-008', 900005, 'SC2B-008-A', 30, 8.0000
  UNION ALL SELECT 'SC2-RCV-008', 900001, 'SC2B-008-B', 16, 12.0000
) AS seed
JOIN `receiving_order` ro ON ro.`receiving_no` = seed.rn
JOIN `product` p ON p.`product_id` = seed.pid AND p.`deleted` = 0
WHERE NOT EXISTS (
  SELECT 1 FROM `receiving_order_item` roi
  WHERE roi.`receiving_order_id` = ro.`receiving_order_id`
    AND roi.`product_id` = p.`product_id`
    AND roi.`production_batch_no` = seed.pbn
);

-- =====================================================================
-- 2. 发票管理：supplier_invoice 8 条
-- ---------------------------------------------------------------------
-- 【查询约束】InvoiceService.list：
--   JOIN supplier s ON s.supplier_id = si.supplier_id
--   状态覆盖 pending_verification / verified / rejected 三种，
--   便于验证发票状态条与「验真」按钮的可用性。
-- =====================================================================

INSERT INTO `supplier_invoice`
  (`invoice_no`, `supplier_id`, `invoice_code`, `invoice_number`, `invoice_date`,
   `amount`, `tax_amount`, `settlement_id`, `status`, `remark`, `create_time`)
SELECT seed.invoice_no, s.`supplier_id`, seed.invoice_code, seed.invoice_number,
       CAST(DATE_SUB(CURDATE(), INTERVAL seed.days_ago DAY) AS DATE),
       seed.amount, seed.tax, NULL, seed.st, seed.rm,
       DATE_SUB(NOW(), INTERVAL seed.days_ago DAY)
  FROM (
  SELECT 'SC2-INV-001' AS invoice_no, 1 AS sid, '031002100211' AS invoice_code, 'INV2026011001' AS invoice_number,
         8 AS days_ago, 18600.0000 AS amount, 1345.0000 AS tax, 'pending_verification' AS st, '待验真：一次性耗材采购批次' AS rm
  UNION ALL SELECT 'SC2-INV-002', 2, '031002100212', 'INV2026011002', 12, 32400.0000, 2340.0000, 'pending_verification', '待验真：消毒类耗材采购批次'
  UNION ALL SELECT 'SC2-INV-003', 3, '031002100213', 'INV2026011003', 16, 9800.0000, 708.0000, 'verified', '已验真：敷料类采购批次'
  UNION ALL SELECT 'SC2-INV-004', 1, '031002100214', 'INV2026011004', 20, 45600.0000, 3292.0000, 'verified', '已验真：植入类耗材采购批次'
  UNION ALL SELECT 'SC2-INV-005', 2, '031002100215', 'INV2026011005', 24, 12750.0000, 921.0000, 'rejected', '票面信息与订单不符，已退回'
  UNION ALL SELECT 'SC2-INV-006', 3, '031002100216', 'INV2026011006', 28, 63900.0000, 4613.0000, 'verified', '已验真：高值耗材采购批次'
  UNION ALL SELECT 'SC2-INV-007', 1, '031002100217', 'INV2026011007', 32, 21500.0000, 1553.0000, 'pending_verification', '待验真：检验试剂采购批次'
  UNION ALL SELECT 'SC2-INV-008', 2, '031002100218', 'INV2026011008', 36, 42300.0000, 3052.0000, 'verified', '已验真：耗材辅材采购批次'
) AS seed
JOIN `supplier` s ON s.`supplier_id` = seed.sid AND s.`deleted` = 0
WHERE NOT EXISTS (
  SELECT 1 FROM `supplier_invoice` si WHERE si.`invoice_no` = seed.invoice_no
);

-- =====================================================================
-- 3. 退货管理：stock_return_order 8 条 + stock_return_item
-- ---------------------------------------------------------------------
-- 【查询约束】StockReturnService.queryReturns：
--   JOIN warehouse w ON w.warehouse_id = r.source_warehouse_id
--   退货类型覆盖 department（科室退库，pending_confirm）与 supplier（供应商退货，confirmed），
--   让「退货待确认」队列与「退货记录」列表都有数据。
--   request_key 必须是 32 位十六进制（表上有格式约定），这里用固定值保证幂等。
--   明细的 balance_id 必须属于 source_warehouse_id 对应的仓库。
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
  SELECT 'SC2-RET-001' AS rn, 'department' AS kind, 900001 AS sw, 1 AS dw, NULL AS sid, 900001 AS did,
         'a1b2c3d4e5f60718293a4b5c6d7e8f90' AS rk, '科室库存过期，办理退库' AS rm, 'pending_confirm' AS st, 1 AS days_ago
  UNION ALL SELECT 'SC2-RET-002', 'department', 900002, 1, NULL, 900002, 'b2c3d4e5f60718293a4b5c6d7e8f900', '近效期耗材退库', 'pending_confirm', 2
  UNION ALL SELECT 'SC2-RET-003', 'department', 900003, 1, NULL, 2, 'c3d4e5f60718293a4b5c6d7e8f90012', '错发商品退库', 'pending_confirm', 3
  UNION ALL SELECT 'SC2-RET-004', 'department', 900001, 1, NULL, 900001, 'd4e5f60718293a4b5c6d7e8f900123', '破损耗材退库', 'confirmed', 4
  UNION ALL SELECT 'SC2-RET-005', 'supplier', 1, NULL, 1, NULL, 'e5f60718293a4b5c6d7e8f9001234', '供应商来料质量不合格退货', 'confirmed', 5
  UNION ALL SELECT 'SC2-RET-006', 'supplier', 1, NULL, 2, NULL, 'f60718293a4b5c6d7e8f90012345', '近效期批次整批退货', 'confirmed', 6
  UNION ALL SELECT 'SC2-RET-007', 'supplier', 900001, NULL, 3, NULL, '0718293a4b5c6d7e8f900123456', '错发规格退货', 'confirmed', 7
  UNION ALL SELECT 'SC2-RET-008', 'department', 900002, 1, NULL, 900002, '18293a4b5c6d7e8f9001234567', '科室清库退库', 'cancelled', 8
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `stock_return_order` r WHERE r.`return_no` = seed.rn
);

-- 退货明细：引用既有 inventory_balance（不改余额，只登记退货明细）
-- balance 所属仓库与 return_no 的 source_warehouse_id 保持一致：
--   900001 库 → 900007 / 900009 / 900014 / 900024
--   900002 库 → 900008 / 900012 / 900021 / 900022
--   900003 库 → 900010 / 900011
--   1     库 → 900029 / 900030 / 900045
INSERT INTO `stock_return_item`
  (`return_id`, `product_id`, `batch_id`, `balance_id`, `quantity`)
SELECT r.`return_id`, bal.`product_id`, bal.`batch_id`, bal.`balance_id`, seed.qty
  FROM (
  SELECT 'SC2-RET-001' AS rn, 900007 AS balance_id, 5 AS qty
  UNION ALL SELECT 'SC2-RET-002', 900012, 8
  UNION ALL SELECT 'SC2-RET-003', 900010, 3
  UNION ALL SELECT 'SC2-RET-004', 900024, 6
  UNION ALL SELECT 'SC2-RET-005', 900029, 12
  UNION ALL SELECT 'SC2-RET-006', 900030, 20
  UNION ALL SELECT 'SC2-RET-007', 900014, 15
  UNION ALL SELECT 'SC2-RET-008', 900022, 4
) AS seed
JOIN `stock_return_order` r ON r.`return_no` = seed.rn
JOIN `inventory_balance` bal ON bal.`balance_id` = seed.balance_id
WHERE NOT EXISTS (
  SELECT 1 FROM `stock_return_item` ri
  WHERE ri.`return_id` = r.`return_id` AND ri.`balance_id` = bal.`balance_id`
);

-- =====================================================================
-- 4. 盘点管理：inventory_stocktaking 7 条 + inventory_stocktaking_item
-- ---------------------------------------------------------------------
-- 【查询约束】InventoryService.stocktakingList：
--   JOIN warehouse w ON w.warehouse_id = st.warehouse_id
--   状态覆盖 draft / approved，便于验证「保存实盘数量」「复核」按钮可用性。
--   明细的 system_qty 取自既有 inventory_balance 的可用量，
--   actual_qty / diff_qty 留空（尚未实盘）—— 与业务规则一致。
--   明细 balance_id 所属仓库必须与盘点单 warehouse_id 一致。
-- =====================================================================

INSERT INTO `inventory_stocktaking`
  (`stocktaking_no`, `warehouse_id`, `dept_name`, `stocktaking_type`, `status`,
   `reason`, `create_time`)
SELECT seed.sn, w.`warehouse_id`, seed.dn, seed.tt, seed.st, seed.rm,
       DATE_SUB(NOW(), INTERVAL seed.days_ago DAY)
  FROM (
  SELECT 'SC2-STK-001' AS sn, 1 AS wid, '药械科' AS dn, '范围盘点' AS tt, 'draft' AS st, '月度全盘' AS rm, 1 AS days_ago
  UNION ALL SELECT 'SC2-STK-002', 900001, '肿瘤科', '范围盘点', 'draft', '季度全盘', 2
  UNION ALL SELECT 'SC2-STK-003', 900002, '神经内科', '范围盘点', 'draft', '月度全盘', 3
  UNION ALL SELECT 'SC2-STK-004', 900003, '心血管内科', '范围盘点', 'approved', '季度全盘已复核', 4
  UNION ALL SELECT 'SC2-STK-005', 1, '骨科', '动态盘', 'draft', '循环盘点（高值耗材）', 5
  UNION ALL SELECT 'SC2-STK-006', 900001, '肿瘤科', '动态盘', 'draft', '循环盘点（散货批次）', 6
  UNION ALL SELECT 'SC2-STK-007', 900002, '神经内科', '范围盘点', 'approved', '年度全盘已复核', 7
) AS seed
JOIN `warehouse` w ON w.`warehouse_id` = seed.wid AND w.`deleted` = 0
WHERE NOT EXISTS (
  SELECT 1 FROM `inventory_stocktaking` st WHERE st.`stocktaking_no` = seed.sn
);

-- 盘点明细：每张盘点单 2 条商品，system_qty 取该盘点库房里该商品的可用量
INSERT INTO `inventory_stocktaking_item`
  (`stocktaking_id`, `balance_id`, `product_id`, `batch_id`, `system_qty`,
   `actual_qty`, `diff_qty`, `diff_reason`, `snapshot_event_id`)
SELECT st.`stocktaking_id`, bal.`balance_id`, bal.`product_id`, bal.`batch_id`,
       bal.`available_qty`, NULL, NULL, NULL, 0
  FROM (
  SELECT 'SC2-STK-001' AS sn, 900045 AS balance_id
  UNION ALL SELECT 'SC2-STK-001', 900029
  UNION ALL SELECT 'SC2-STK-002', 900007
  UNION ALL SELECT 'SC2-STK-002', 900014
  UNION ALL SELECT 'SC2-STK-003', 900012
  UNION ALL SELECT 'SC2-STK-003', 900021
  UNION ALL SELECT 'SC2-STK-004', 900010
  UNION ALL SELECT 'SC2-STK-004', 900011
  UNION ALL SELECT 'SC2-STK-005', 900030
  UNION ALL SELECT 'SC2-STK-005', 900036
  UNION ALL SELECT 'SC2-STK-006', 900009
  UNION ALL SELECT 'SC2-STK-006', 900025
  UNION ALL SELECT 'SC2-STK-007', 900008
  UNION ALL SELECT 'SC2-STK-007', 900022
) AS seed
JOIN `inventory_stocktaking` st ON st.`stocktaking_no` = seed.sn
JOIN `inventory_balance` bal ON bal.`balance_id` = seed.balance_id
WHERE NOT EXISTS (
  SELECT 1 FROM `inventory_stocktaking_item` si
  WHERE si.`stocktaking_id` = st.`stocktaking_id` AND si.`balance_id` = bal.`balance_id`
);

-- =====================================================================
-- 5. 价格调整：batch_price_adjustment 7 条
-- ---------------------------------------------------------------------
-- 【查询约束】BatchPriceAdjustmentService.list：
--   JOIN inventory_batch ib ON ib.batch_id = pa.batch_id
--   状态覆盖 draft（待审批）与 approved（已生效），
--   old/new 单价与批次当前价保持一致，避免出现「审批时提示价格已变化」。
-- =====================================================================

INSERT INTO `batch_price_adjustment`
  (`adjustment_no`, `batch_id`, `old_unit_price`, `new_unit_price`, `affected_qty`,
   `reason`, `status`, `approve_time`, `create_time`)
SELECT seed.an, ib.`batch_id`, ib.`batch_unit_price`, ib.`batch_unit_price`,
       (SELECT COALESCE(SUM(available_qty + locked_qty), 0) FROM `inventory_balance` bal WHERE bal.`batch_id` = ib.`batch_id`),
       seed.rm, seed.st,
       CASE WHEN seed.st = 'approved' THEN DATE_SUB(NOW(), INTERVAL seed.days_ago DAY) ELSE NULL END,
       DATE_SUB(NOW(), INTERVAL seed.days_ago DAY)
  FROM (
  SELECT 'SC2-ADJ-001' AS an, 900001 AS batch_id, '供应商调价函：一次性耗材统一调价' AS rm, 'draft' AS st, 1 AS days_ago
  UNION ALL SELECT 'SC2-ADJ-002', 900002, '年度框架协议价格调整', 'draft', 2
  UNION ALL SELECT 'SC2-ADJ-003', 900003, '招标结果落地，批次价格同步', 'approved', 3
  UNION ALL SELECT 'SC2-ADJ-004', 900007, '第二批采购议价', 'approved', 4
  UNION ALL SELECT 'SC2-ADJ-005', 900010, '大批量采购优惠', 'draft', 5
  UNION ALL SELECT 'SC2-ADJ-006', 900013, '定数包套包价格重算', 'draft', 6
  UNION ALL SELECT 'SC2-ADJ-007', 900020, '第二批定数包价格重算', 'approved', 7
) AS seed
JOIN `inventory_batch` ib ON ib.`batch_id` = seed.batch_id
WHERE NOT EXISTS (
  SELECT 1 FROM `batch_price_adjustment` pa WHERE pa.`adjustment_no` = seed.an
);

-- =====================================================================
-- 6. 召回与隔离：recall_event 8 条
-- ---------------------------------------------------------------------
-- 【查询约束】OperationalClosureReadModel.recallRecords：
--   FROM recall_event r（可按库存事件做科室维度过滤）
--   business_type 覆盖 recall（产品召回）与 isolate（库存隔离），
--   status 覆盖 pending / processing / completed / cancelled，
--   便于验证「召回登记」「发起召回」「完成召回」等操作的状态流转。
--   batch_id 必须属于 product_id 对应的批次。
-- =====================================================================

INSERT INTO `recall_event`
  (`recall_no`, `warehouse_name`, `product_code`, `product_name`, `batch_id`,
   `affected_qty`, `status`, `reason`, `create_time`, `business_type`,
   `received_time`)
SELECT seed.rn, w.`warehouse_name`, p.`product_code`, p.`product_name`, seed.bid,
       seed.qty, seed.st, seed.rm,
       DATE_SUB(NOW(), INTERVAL seed.days_ago DAY), seed.bt,
       CASE WHEN seed.st IN ('completed','cancelled') THEN DATE_SUB(NOW(), INTERVAL seed.days_ago DAY) ELSE NULL END
  FROM (
  SELECT 'SC2-RCL-001' AS rn, 1 AS wid, 900001 AS pid, 900001 AS bid, 10 AS qty,
         'pending' AS st, 'recall' AS bt, '厂家批次召回：一次性使用输液器包装标识异常' AS rm, 1 AS days_ago
  UNION ALL SELECT 'SC2-RCL-002', 900001, 900002, 900002, 20, 'processing', 'recall', '厂家召回：一次性使用无菌手套批次抽检不合格', 2
  UNION ALL SELECT 'SC2-RCL-003', 1, 900005, 900003, 30, 'completed', 'recall', '批次召回已完成：医用脱脂纱布微生物超标', 3
  UNION ALL SELECT 'SC2-RCL-004', 900002, 900001, 900001, 15, 'pending', 'isolate', '库存隔离：同批次待判定', 4
  UNION ALL SELECT 'SC2-RCL-005', 1, 900001, 900007, 25, 'processing', 'isolate', '库存隔离：冷链温控异常待判定', 5
  UNION ALL SELECT 'SC2-RCL-006', 900001, 900002, 900008, 12, 'cancelled', 'isolate', '库存隔离已撤销：复核后判定合格', 6
  UNION ALL SELECT 'SC2-RCL-007', 1, 900001, 900007, 18, 'pending', 'recall', '厂家召回：一次性使用注射器批次外包装破损', 7
  UNION ALL SELECT 'SC2-RCL-008', 900002, 900005, 900009, 22, 'completed', 'recall', '批次召回已完成：医用胶带标签打印错误', 8
) AS seed
JOIN `warehouse` w ON w.`warehouse_id` = seed.wid AND w.`deleted` = 0
JOIN `product` p ON p.`product_id` = seed.pid AND p.`deleted` = 0
WHERE NOT EXISTS (
  SELECT 1 FROM `recall_event` r WHERE r.`recall_no` = seed.rn
);

-- =====================================================================
-- 清理参考 SQL（按需手工执行，本迁移不自动清理）
-- =====================================================================
-- DELETE FROM receiving_order_item WHERE receiving_order_id IN (SELECT receiving_order_id FROM receiving_order WHERE receiving_no LIKE 'SC2-RCV-%');
-- DELETE FROM receiving_order WHERE receiving_no LIKE 'SC2-RCV-%';
-- DELETE FROM supplier_invoice WHERE invoice_no LIKE 'SC2-INV-%';
-- DELETE FROM stock_return_item WHERE return_id IN (SELECT return_id FROM stock_return_order WHERE return_no LIKE 'SC2-RET-%');
-- DELETE FROM stock_return_order WHERE return_no LIKE 'SC2-RET-%';
-- DELETE FROM inventory_stocktaking_item WHERE stocktaking_id IN (SELECT stocktaking_id FROM inventory_stocktaking WHERE stocktaking_no LIKE 'SC2-STK-%');
-- DELETE FROM inventory_stocktaking WHERE stocktaking_no LIKE 'SC2-STK-%';
-- DELETE FROM batch_price_adjustment WHERE adjustment_no LIKE 'SC2-ADJ-%';
-- DELETE FROM recall_event WHERE recall_no LIKE 'SC2-RCL-%';
