-- =====================================================================
-- 定数包模块 · UI 标准化验证数据
-- ---------------------------------------------------------------------
-- 目的：
--   为本次「UI 标准化」改造的定数包模块 6 个菜单补齐**可复现**的测试数据，
--   便于二次测试（每个列表至少 6 条）：
--     1. features/quota-template-maintenance  定数包模版维护
--     2. features/packing-task-confirmation 打包任务确定
--     3. features/quota-label-unpack         定数包标签与解包
--     4. features/quota-package-events       定数包事件
--     5. features/packable-loose-snapshot    可打包散货快照
--     6. features/quota-safety-stock         定数包安全库存
--
-- 【数据必须能被真实 API 查到】
--   每个列表的后端查询路径都带硬性 JOIN / WHERE 约束，
--   只插库不接后端是查不到的，所以本迁移严格按依赖顺序造数据：
--     商品 product（定数管理 / 非高值 / 非冷链 / 启用）
--       └─ 定数包模板 quota_package_template + quota_package_template_item
--            └─ 打包任务 quota_packing_task
--                 └─ 定数包标签 quota_package_label + 来源 quota_package_label_source
--                      └─ 定数包事件 quota_package_event
--     库存批次 inventory_batch + 库存余额 inventory_balance
--       └─ 可打包散货快照（一级库 / 中心库 + 可用数量 > 0）
--     科室 sys_dept + 商品
--       └─ 定数包安全库存 quota_safety_stock
--
-- 幂等：
--   全部使用「唯一业务编码 + WHERE NOT EXISTS / INSERT IGNORE」精确匹配，
--   重复执行不会产生重复数据，也不会影响非测试数据。
--
-- 清理方式：
--   本迁移写入的数据都带固定前缀（QTP-），可按前缀批量删除；
--   见文末「清理参考 SQL」。
-- =====================================================================

-- =====================================================================
-- 1. 商品：6 个「定数管理」商品
-- ---------------------------------------------------------------------
-- 【为什么需要】
--   定数包模板、打包任务、标签、事件、安全库存五个列表都按 product JOIN，
--   且模板 / 任务的查询要求商品 is_quota_managed = 1、is_high_value = 0、
--   is_cold_chain = 0、status = 1、deleted = 0。
--   现有启用商品里只有 PROD-001 / PROD-002 满足，凑不满 6 条。
--
-- 【编码约定】
--   QTP-P-001 ~ QTP-P-006
-- =====================================================================

INSERT INTO `product`
  (`product_code`, `product_name`, `spec_model`, `category_id`, `brand`, `unit`, `purchase_unit`,
   `conversion_rate`, `purchase_price`, `is_quota_managed`, `is_high_value`,
   `is_cold_chain`, `is_centralized_procurement`, `is_chargeable`, `status`, `deleted`)
SELECT * FROM (
  SELECT 'QTP-P-001' AS c, '界面标准化验证用医用纱布块（定数包模版验证专用）' AS n, '25cm*25cm 8层 100条/包' AS s, 3 AS cat, 'SPD测试品牌' AS b, '包' AS u, '包' AS pu, 1 AS cr, 12.5000 AS pp, 1 AS qm, 0 AS hv, 0 AS cc, 0 AS cp, 1 AS ch, 1 AS st, 0 AS dl
  UNION ALL SELECT 'QTP-P-002', '界面标准化验证用医用棉签（定数包模版验证专用）', '15cm 木杆 无菌型 100支/包', 3, 'SPD测试品牌', '包', '包', 1, 3.2000, 1, 0, 0, 0, 1, 1, 0
  UNION ALL SELECT 'QTP-P-003', '界面标准化验证用一次性检查手套（定数包模版验证专用）', 'M 号 无粉 100只/盒', 3, 'SPD测试品牌', '盒', '盒', 1, 26.8000, 1, 0, 0, 0, 1, 1, 0
  UNION ALL SELECT 'QTP-P-004', '界面标准化验证用医用口罩（定数包模版验证专用）', '普通型 50只/盒 独立包装', 3, 'SPD测试品牌', '盒', '盒', 1, 18.0000, 1, 0, 0, 1, 1, 1, 0
  UNION ALL SELECT 'QTP-P-005', '界面标准化验证用医用胶带（定数包模版验证专用）', '5mm*10m 无纺布 24卷/箱', 3, 'SPD测试品牌', '卷', '箱', 24, 4.6000, 1, 0, 0, 0, 1, 1, 0
  UNION ALL SELECT 'QTP-P-006', '界面标准化验证用医用纱布垫（定数包模版验证专用）', '30cm*50cm 50片/包', 3, 'SPD测试品牌', '包', '包', 1, 9.9000, 1, 0, 0, 0, 1, 1, 0
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `product` p WHERE p.`product_code` = seed.c
);

-- =====================================================================
-- 2. 定数包模板：6 条（每个商品一条）
-- ---------------------------------------------------------------------
-- 【查询约束（QuotaTemplateService.templates）】
--   qpt.deleted = 0 AND qpt.is_current = 1 AND qpti.deleted = 0
--   JOIN product p ON p.product_id = qpti.product_id
--   且模板编码唯一键是 (template_code, version_no)。
--
-- 【幂等】
--   先按 template_code 找已有模板；没有才插入模板 + 明细。
-- =====================================================================

INSERT INTO `quota_package_template`
  (`template_code`, `template_name`, `version_no`, `is_current`, `dept_id`, `status`,
   `effective_from`, `deleted`)
SELECT seed.tc, seed.tn, 1, 1, NULL, 1, NOW(), 0
  FROM (
  SELECT 'QTP-TPL-001' AS tc, '界面标准化验证用医用纱布块定数包' AS tn
  UNION ALL SELECT 'QTP-TPL-002', '界面标准化验证用医用棉签定数包'
  UNION ALL SELECT 'QTP-TPL-003', '界面标准化验证用一次性检查手套定数包'
  UNION ALL SELECT 'QTP-TPL-004', '界面标准化验证用医用口罩定数包'
  UNION ALL SELECT 'QTP-TPL-005', '界面标准化验证用医用胶带定数包'
  UNION ALL SELECT 'QTP-TPL-006', '界面标准化验证用医用纱布垫定数包'
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `quota_package_template` t
   WHERE t.`template_code` = seed.tc AND t.`version_no` = 1 AND t.`deleted` = 0
);

-- 模板明细：商品 + 每包数量 + 单位
INSERT INTO `quota_package_template_item`
  (`template_id`, `product_id`, `quantity`, `unit`, `deleted`)
SELECT t.`template_id`, p.`product_id`, seed.qty, p.`unit`, 0
  FROM (
  SELECT 'QTP-TPL-001' AS tc, 'QTP-P-001' AS pc, 10 AS qty
  UNION ALL SELECT 'QTP-TPL-002', 'QTP-P-002', 20
  UNION ALL SELECT 'QTP-TPL-003', 'QTP-P-003', 5
  UNION ALL SELECT 'QTP-TPL-004', 'QTP-P-004', 3
  UNION ALL SELECT 'QTP-TPL-005', 'QTP-P-005', 6
  UNION ALL SELECT 'QTP-TPL-006', 'QTP-P-006', 12
) AS seed
JOIN `quota_package_template` t
  ON t.`template_code` = seed.tc AND t.`version_no` = 1 AND t.`deleted` = 0
JOIN `product` p ON p.`product_code` = seed.pc AND p.`deleted` = 0
WHERE NOT EXISTS (
  SELECT 1 FROM `quota_package_template_item` i
   WHERE i.`template_id` = t.`template_id` AND i.`product_id` = p.`product_id` AND i.`deleted` = 0
);

-- =====================================================================
-- 3. 库存批次 + 库存余额：可打包散货快照的数据源
-- ---------------------------------------------------------------------
-- 【查询约束（PackingTaskService.packableLooseStock）】
--   inventory_balance bal
--     JOIN warehouse w  （deleted=0 AND status=1
--                        AND warehouse_type LIKE '%一级%' OR '%中心%'）
--     JOIN product p   （is_quota_managed=1 AND is_high_value=0
--                        AND is_cold_chain=0 AND deleted=0 AND status=1）
--     JOIN inventory_batch ib
--   WHERE bal.available_qty > 0
--
--   → 散货快照「批次」维度 = GROUP BY warehouse_id, product_id, batch_id。
--
-- 【为什么必须造库存余额】
--   现有余额里 is_quota_managed=1 的商品只有 SEED-P-001 / SEED-P-002，
--   且分散在二级库（快照不查二级库），能命中的批次远少于 6 条。
--   这里给 6 个新商品各造 1 个批次 + 1 条余额（SPD中心库 = 中心库，命中）。
--
-- 【有效期分布】刻意覆盖不同预警档位，便于验证标准状态条：
--   已过期 / 30 天内到期 / 90 天内到期 / 正常 × 3
-- =====================================================================

-- 3.1 系统批次
INSERT INTO `inventory_batch`
  (`system_batch_no`, `product_id`, `production_batch_no`, `production_date`,
   `expire_date`, `batch_unit_price`, `status`)
SELECT seed.sbn, p.`product_id`, seed.pbn, seed.pd, seed.ed, seed.price, 1
  FROM (
  SELECT 'QTP-BATCH-001' AS sbn, 'QTP-P-001' AS pc, 'PBN-QTP-001' AS pbn, DATE_SUB(CURDATE(), INTERVAL 400 DAY) AS pd, DATE_SUB(CURDATE(), INTERVAL 5 DAY) AS ed, 12.5000 AS price
  UNION ALL SELECT 'QTP-BATCH-002', 'QTP-P-002', 'PBN-QTP-002', DATE_SUB(CURDATE(), INTERVAL 20 DAY), DATE_ADD(CURDATE(), INTERVAL 20 DAY), 3.2000
  UNION ALL SELECT 'QTP-BATCH-003', 'QTP-P-003', 'PBN-QTP-003', DATE_SUB(CURDATE(), INTERVAL 60 DAY), DATE_ADD(CURDATE(), INTERVAL 60 DAY), 26.8000
  UNION ALL SELECT 'QTP-BATCH-004', 'QTP-P-004', 'PBN-QTP-004', DATE_SUB(CURDATE(), INTERVAL 300 DAY), DATE_ADD(CURDATE(), INTERVAL 400 DAY), 18.0000
  UNION ALL SELECT 'QTP-BATCH-005', 'QTP-P-005', 'PBN-QTP-005', DATE_SUB(CURDATE(), INTERVAL 100 DAY), DATE_ADD(CURDATE(), INTERVAL 500 DAY), 4.6000
  UNION ALL SELECT 'QTP-BATCH-006', 'QTP-P-006', 'PBN-QTP-006', DATE_SUB(CURDATE(), INTERVAL 90 DAY), DATE_ADD(CURDATE(), INTERVAL 600 DAY), 9.9000
) AS seed
JOIN `product` p ON p.`product_code` = seed.pc AND p.`deleted` = 0
WHERE NOT EXISTS (
  SELECT 1 FROM `inventory_batch` b WHERE b.`system_batch_no` = seed.sbn
);

-- 3.2 库存余额（SPD中心库 = warehouse_type '中心库'，命中快照查询）
INSERT INTO `inventory_balance`
  (`warehouse_id`, `location_id`, `product_id`, `batch_id`, `available_qty`, `locked_qty`)
SELECT w.`warehouse_id`, NULL, p.`product_id`, b.`batch_id`, seed.qty, 0
  FROM (
  SELECT 'QTP-BATCH-001' AS sbn, 'QTP-P-001' AS pc, 120 AS qty
  UNION ALL SELECT 'QTP-BATCH-002', 'QTP-P-002', 200
  UNION ALL SELECT 'QTP-BATCH-003', 'QTP-P-003', 80
  UNION ALL SELECT 'QTP-BATCH-004', 'QTP-P-004', 60
  UNION ALL SELECT 'QTP-BATCH-005', 'QTP-P-005', 150
  UNION ALL SELECT 'QTP-BATCH-006', 'QTP-P-006', 90
) AS seed
JOIN `product` p ON p.`product_code` = seed.pc AND p.`deleted` = 0
JOIN `inventory_batch` b ON b.`system_batch_no` = seed.sbn
JOIN `warehouse` w
  ON w.`warehouse_name` = 'SPD中心库' AND w.`deleted` = 0 AND w.`status` = 1
WHERE NOT EXISTS (
  SELECT 1 FROM `inventory_balance` bal
   WHERE bal.`warehouse_id` = w.`warehouse_id`
     AND bal.`product_id` = p.`product_id`
     AND bal.`batch_id` = b.`batch_id`
     AND bal.`location_id` IS NULL
);

-- =====================================================================
-- 4. 打包任务：6 条
-- ---------------------------------------------------------------------
-- 【查询约束（PackingTaskService.tasks）】
--   quota_packing_task qpt
--     JOIN quota_package_template t ON t.template_id = qpt.template_id
--     JOIN warehouse w             ON w.warehouse_id = qpt.warehouse_id
--     JOIN product p                ON p.product_id = qpt.product_id
--
-- 【状态分布】刻意覆盖多种状态，便于验证状态徽标：
--   pending_confirm(3) / confirmed(1) / need_recalculate(1) / cancelled(1)
-- =====================================================================

INSERT INTO `quota_packing_task`
  (`task_no`, `template_id`, `warehouse_id`, `product_id`, `package_count`,
   `package_quantity`, `planned_loose_qty`, `reserved_loose_qty`, `status`, `remark`)
SELECT seed.tn, t.`template_id`, w.`warehouse_id`, p.`product_id`,
       seed.cnt, seed.pq, seed.planned, seed.reserved, seed.st, seed.rm
  FROM (
  SELECT 'QTP-TASK-001' AS tn, 'QTP-TPL-001' AS tc, 'QTP-P-001' AS prod, 6 AS cnt, 10 AS pq, 60.0000 AS planned, 60.0000 AS reserved, 'pending_confirm' AS st, '界面标准化验证：待确认打包任务' AS rm
  UNION ALL SELECT 'QTP-TASK-002', 'QTP-TPL-002', 'QTP-P-002', 5, 20, 100.0000, 100.0000, 'pending_confirm', '界面标准化验证：待确认打包任务'
  UNION ALL SELECT 'QTP-TASK-003', 'QTP-TPL-003', 'QTP-P-003', 8, 5, 40.0000, 40.0000, 'pending_confirm', '界面标准化验证：待确认打包任务'
  UNION ALL SELECT 'QTP-TASK-004', 'QTP-TPL-004', 'QTP-P-004', 4, 3, 12.0000, 12.0000, 'confirmed', '界面标准化验证：已确认打包任务'
  UNION ALL SELECT 'QTP-TASK-005', 'QTP-TPL-005', 'QTP-P-005', 10, 6, 60.0000, 0.0000, 'need_recalculate', '界面标准化验证：需重算打包任务'
  UNION ALL SELECT 'QTP-TASK-006', 'QTP-TPL-006', 'QTP-P-006', 3, 12, 36.0000, 0.0000, 'cancelled', '界面标准化验证：已取消打包任务'
) AS seed
JOIN `quota_package_template` t
  ON t.`template_code` = seed.tc AND t.`version_no` = 1 AND t.`deleted` = 0
JOIN `quota_package_template_item` ti
  ON ti.`template_id` = t.`template_id` AND ti.`deleted` = 0
JOIN `product` p ON p.`product_id` = ti.`product_id` AND p.`product_code` = seed.prod
JOIN `warehouse` w
  ON w.`warehouse_name` = 'SPD中心库' AND w.`deleted` = 0 AND w.`status` = 1
WHERE NOT EXISTS (
  SELECT 1 FROM `quota_packing_task` k WHERE k.`task_no` = seed.tn
);

-- =====================================================================
-- 5. 定数包标签：8 条（覆盖 pending_print / available / void 三种状态）
-- ---------------------------------------------------------------------
-- 【查询约束（PackingTaskService.labels）】
--   quota_package_label qpl
--     JOIN quota_package_template t ON t.template_id = qpl.template_id
--     JOIN warehouse w             ON w.warehouse_id = qpl.warehouse_id
--     JOIN product p                ON p.product_id = qpl.product_id
--   WHERE qpl.status NOT IN ('consumed','settled')
--
-- 【标签来源】quota_package_label_source 需要 batch_id + warehouse_id，
--   否则「解包」动作会因「缺少来源批次」失败。
-- =====================================================================

INSERT INTO `quota_package_label`
  (`label_no`, `task_id`, `template_id`, `warehouse_id`, `product_id`,
   `package_quantity`, `status`, `print_count`)
SELECT seed.ln, k.`task_id`, t.`template_id`, w.`warehouse_id`, p.`product_id`,
       seed.pq, seed.st, seed.pcnt
  FROM (
  SELECT 'QTP-LABEL-001' AS ln, 'QTP-TASK-001' AS tn, 'QTP-TPL-001' AS tc, 'QTP-P-001' AS prod, 10 AS pq, 'pending_print' AS st, 0 AS pcnt
  UNION ALL SELECT 'QTP-LABEL-002', 'QTP-TASK-001', 'QTP-TPL-001', 'QTP-P-001', 10, 'pending_print', 0
  UNION ALL SELECT 'QTP-LABEL-003', 'QTP-TASK-002', 'QTP-TPL-002', 'QTP-P-002', 20, 'available', 1
  UNION ALL SELECT 'QTP-LABEL-004', 'QTP-TASK-002', 'QTP-TPL-002', 'QTP-P-002', 20, 'available', 2
  UNION ALL SELECT 'QTP-LABEL-005', 'QTP-TASK-003', 'QTP-TPL-003', 'QTP-P-003', 5, 'available', 1
  UNION ALL SELECT 'QTP-LABEL-006', 'QTP-TASK-003', 'QTP-TPL-003', 'QTP-P-003', 5, 'pending_print', 0
  UNION ALL SELECT 'QTP-LABEL-007', 'QTP-TASK-004', 'QTP-TPL-004', 'QTP-P-004', 3, 'void', 1
  UNION ALL SELECT 'QTP-LABEL-008', 'QTP-TASK-004', 'QTP-TPL-004', 'QTP-P-004', 3, 'available', 3
) AS seed
JOIN `quota_packing_task` k ON k.`task_no` = seed.tn
JOIN `quota_package_template` t
  ON t.`template_id` = k.`template_id` AND t.`version_no` = 1 AND t.`deleted` = 0
JOIN `quota_package_template_item` ti
  ON ti.`template_id` = t.`template_id` AND ti.`deleted` = 0
JOIN `product` p ON p.`product_id` = ti.`product_id` AND p.`product_code` = seed.prod
JOIN `warehouse` w
  ON w.`warehouse_id` = k.`warehouse_id` AND w.`deleted` = 0
WHERE NOT EXISTS (
  SELECT 1 FROM `quota_package_label` l WHERE l.`label_no` = seed.ln
);

-- 标签来源批次（来源批次与标签所属商品一一对应）
INSERT INTO `quota_package_label_source`
  (`label_id`, `batch_id`, `source_qty`, `unit_price`, `warehouse_id`)
SELECT l.`label_id`, b.`batch_id`, l.`package_quantity`, b.`batch_unit_price`, l.`warehouse_id`
  FROM `quota_package_label` l
  JOIN `product` p ON p.`product_id` = l.`product_id`
  JOIN `inventory_batch` b
    ON b.`product_id` = l.`product_id`
   AND b.`system_batch_no` = CONCAT('QTP-BATCH-', RIGHT(p.`product_code`, 3))
WHERE l.`label_no` LIKE 'QTP-LABEL-%'
  AND NOT EXISTS (
    SELECT 1 FROM `quota_package_label_source` s WHERE s.`label_id` = l.`label_id`
  );

-- =====================================================================
-- 6. 定数包事件：12 条（覆盖 6 种事件类型 × 2）
-- ---------------------------------------------------------------------
-- 【查询约束（PackingTaskService.packageEvents）】
--   quota_package_event qpe LEFT JOIN quota_package_label qpl ON qpl.label_id = qpe.label_id
--
-- 【事件类型】与前端 config/quotaPackageDisplay 的下拉项保持一致：
--   pack_confirm / label_print / delivery_out / delivery_sign /
--   unpack_to_loose / terminate_to_loose
-- =====================================================================

INSERT INTO `quota_package_event`
  (`event_no`, `label_id`, `event_type`, `status_before`, `status_after`,
   `qty_change`, `remark`, `event_time`)
SELECT seed.en, l.`label_id`, seed.et, seed.sb, seed.sa, seed.qc, seed.rm,
       DATE_SUB(NOW(), INTERVAL seed.mins MINUTE)
  FROM (
  SELECT 'QTP-EVT-001' AS en, 'QTP-LABEL-001' AS ln, 'pack_confirm' AS et, NULL AS sb, 'pending_print' AS sa, 10.0000 AS qc, '打包确认，标签等待打印' AS rm, 600 AS mins
  UNION ALL SELECT 'QTP-EVT-002', 'QTP-LABEL-003', 'pack_confirm', NULL, 'pending_print', 20.0000, '打包确认，标签等待打印', 590
  UNION ALL SELECT 'QTP-EVT-003', 'QTP-LABEL-003', 'label_print', 'pending_print', 'available', 20.0000, '打印定数包唯一码标签', 580
  UNION ALL SELECT 'QTP-EVT-004', 'QTP-LABEL-004', 'label_print', 'pending_print', 'available', 20.0000, '打印定数包唯一码标签', 570
  UNION ALL SELECT 'QTP-EVT-005', 'QTP-LABEL-004', 'delivery_out', 'available', 'in_transit', -20.0000, '定数包配送出库', 560
  UNION ALL SELECT 'QTP-EVT-006', 'QTP-LABEL-005', 'delivery_out', 'available', 'in_transit', -5.0000, '定数包配送出库', 550
  UNION ALL SELECT 'QTP-EVT-007', 'QTP-LABEL-005', 'delivery_sign', 'in_transit', 'signed', 0.0000, '科室签收', 540
  UNION ALL SELECT 'QTP-EVT-008', 'QTP-LABEL-007', 'delivery_sign', 'in_transit', 'signed', 0.0000, '科室签收', 530
  UNION ALL SELECT 'QTP-EVT-009', 'QTP-LABEL-007', 'unpack_to_loose', 'available', 'void', 3.0000, '界面标准化验证：拆包转散货', 520
  UNION ALL SELECT 'QTP-EVT-010', 'QTP-LABEL-008', 'label_print', 'pending_print', 'available', 3.0000, '打印定数包唯一码标签', 510
  UNION ALL SELECT 'QTP-EVT-011', 'QTP-LABEL-008', 'terminate_to_loose', 'available', 'void', 3.0000, '界面标准化验证：终止并退回散货', 500
  UNION ALL SELECT 'QTP-EVT-012', 'QTP-LABEL-002', 'pack_confirm', NULL, 'pending_print', 10.0000, '打包确认，标签等待打印', 490
) AS seed
JOIN `quota_package_label` l ON l.`label_no` = seed.ln
WHERE NOT EXISTS (
  SELECT 1 FROM `quota_package_event` e WHERE e.`event_no` = seed.en
);

-- =====================================================================
-- 7. 定数包安全库存：6 条
-- ---------------------------------------------------------------------
-- 【查询约束（SafetyStockService.safety）】
--   quota_safety_stock qss
--     JOIN sys_dept sd ON sd.dept_id = qss.dept_id
--     JOIN product p   ON p.product_id = qss.product_id
--     LEFT JOIN quota_package_template qpt ON qpt.template_id = qss.template_id
--
--   唯一键 uk_dept_product(dept_id, product_id) → 同一科室 + 商品只能一条。
--   这里刻意让「科室」与「商品」一一错开，保证 6 条互不冲突。
-- =====================================================================

INSERT INTO `quota_safety_stock`
  (`dept_id`, `product_id`, `template_id`, `min_qty`, `max_qty`, `status`, `deleted`)
SELECT d.`dept_id`, p.`product_id`, t.`template_id`, seed.min_qty, seed.max_qty, 1, 0
  FROM (
  SELECT 'DEPT-TEST-PHARM' AS dc, 'QTP-P-001' AS pc, 'QTP-TPL-001' AS tc, 10.0000 AS min_qty, 50.0000 AS max_qty
  UNION ALL SELECT 'DEPT-TEST-EMERG', 'QTP-P-002', 'QTP-TPL-002', 20.0000, 100.0000
  UNION ALL SELECT 'DEPT-TEST-LAB', 'QTP-P-003', 'QTP-TPL-003', 5.0000, 40.0000
  UNION ALL SELECT 'DEPT-SEED-ONC', 'QTP-P-004', 'QTP-TPL-004', 6.0000, 24.0000
  UNION ALL SELECT 'DEPT-SEED-NEU', 'QTP-P-005', 'QTP-TPL-005', 12.0000, 60.0000
  UNION ALL SELECT 'DEPT-ORTH', 'QTP-P-006', 'QTP-TPL-006', 12.0000, 72.0000
) AS seed
JOIN `sys_dept` d ON d.`dept_code` = seed.dc AND d.`deleted` = 0 AND d.`status` = 1
JOIN `product` p ON p.`product_code` = seed.pc AND p.`deleted` = 0
LEFT JOIN `quota_package_template` t
  ON t.`template_code` = seed.tc AND t.`version_no` = 1 AND t.`deleted` = 0
WHERE NOT EXISTS (
  SELECT 1 FROM `quota_safety_stock` qss
   WHERE qss.`dept_id` = d.`dept_id` AND qss.`product_id` = p.`product_id` AND qss.`deleted` = 0
);

-- =====================================================================
-- 清理参考 SQL（仅在需要撤销本次验证数据时手工执行）
-- ---------------------------------------------------------------------
-- DELETE e FROM `quota_package_event` e WHERE e.`event_no` LIKE 'QTP-EVT-%';
-- DELETE s FROM `quota_package_label_source` s
--   JOIN `quota_package_label` l ON l.`label_id` = s.`label_id`
--  WHERE l.`label_no` LIKE 'QTP-LABEL-%';
-- DELETE FROM `quota_package_label` WHERE `label_no` LIKE 'QTP-LABEL-%';
-- DELETE FROM `quota_packing_task` WHERE `task_no` LIKE 'QTP-TASK-%';
-- DELETE FROM `quota_safety_stock`
--  WHERE `product_id` IN (SELECT `product_id` FROM `product` WHERE `product_code` LIKE 'QTP-P-%');
-- DELETE i FROM `quota_package_template_item` i
--   JOIN `quota_package_template` t ON t.`template_id` = i.`template_id`
--  WHERE t.`template_code` LIKE 'QTP-TPL-%';
-- DELETE FROM `quota_package_template` WHERE `template_code` LIKE 'QTP-TPL-%';
-- DELETE FROM `inventory_balance`
--  WHERE `batch_id` IN (SELECT `batch_id` FROM `inventory_batch` WHERE `system_batch_no` LIKE 'QTP-BATCH-%');
-- DELETE FROM `inventory_batch` WHERE `system_batch_no` LIKE 'QTP-BATCH-%';
-- DELETE FROM `product` WHERE `product_code` LIKE 'QTP-P-%';
-- =====================================================================
