-- =====================================================================
-- 定数包模块 · UI 标准化二次验证数据（补强批次）
-- ---------------------------------------------------------------------
-- 目的：
--   V123 已为定数包模块 6 个菜单写入第一批验证数据（QTP- 前缀）。
--   本迁移补强为**第二批**（QTP2- 前缀），让每个列表在
--   「状态分布 / 有效期分布 / 科室 / 库房 / 单价」等维度上更丰富，
--   便于二次测试时验证：
--     - 列表分页、筛选、空状态（每页条数切换后仍有数据）
--     - 状态条的多种色调（成功 / 警告 / 危险 / 中性 / 信息）
--     - 「有效期」列的居中与不同预警档位配色
--     - 操作列在横向滚动时固定右侧
--
-- 【覆盖的 6 个菜单】
--   1. features/quota-template-maintenance  定数包模版维护
--   2. features/packing-task-confirmation 打包任务确定
--   3. features/quota-label-unpack         定数包标签与解包
--   4. features/quota-package-events       定数包事件
--   5. features/packable-loose-snapshot    可打包散货快照
--   6. features/quota-safety-stock         定数包安全库存
--
-- 【依赖链】（与 V123 相同的造数顺序）
--   product（定数管理 / 非高值 / 非冷链 / 启用）
--     └─ quota_package_template + quota_package_template_item
--          └─ quota_packing_task
--               └─ quota_package_label + quota_package_label_source
--                    └─ quota_package_event
--   inventory_batch + inventory_balance
--     └─ 可打包散货快照（一级库 / 中心库 + 可用数量 > 0）
--   sys_dept + product
--     └─ quota_safety_stock
--
-- 【幂等】
--   全部使用「唯一业务编码 + WHERE NOT EXISTS」精确匹配，
--   重复执行不会产生重复数据，也不会影响第一批（QTP-）或其它业务数据。
--
-- 【清理方式】
--   本迁移写入的数据都带固定前缀（QTP2-），可按前缀批量删除；
--   见文末「清理参考 SQL」。
-- =====================================================================

-- =====================================================================
-- 1. 商品：6 个「定数管理」商品（第二批）
-- ---------------------------------------------------------------------
-- 【为什么要第二批】
--   V123 的 6 个商品已经让列表达到 6 条下限，但商品名称都带
--   「界面标准化验证用…（定数包模版验证专用）」前缀，
--   在「商品名称」这种跨页筛选字段里会糊成一片、不便定位。
--   这里用更贴近真实业务的名称（如「一次性使用无菌注射器」），
--   让二次测试时更容易按名称搜索到目标行。
--
-- 【编码约定】
--   QTP2-P-001 ~ QTP2-P-006
-- =====================================================================

INSERT INTO `product`
    (`product_code`, `product_name`, `spec_model`, `category_id`, `brand`, `unit`, `purchase_unit`,
    `conversion_rate`, `purchase_price`, `is_quota_managed`, `is_high_value`,
    `is_cold_chain`, `is_centralized_procurement`, `is_chargeable`, `status`, `deleted`)
SELECT * FROM (
  SELECT 'QTP2-P-001' AS c, '一次性使用无菌注射器（定数包二次验证用）' AS n, '5ml 带针 100支/盒' AS s, 3 AS cat, '康泰医疗' AS b, '盒' AS u, '盒' AS pu, 1 AS cr, 32.6000 AS pp, 1 AS qm, 0 AS hv, 0 AS cc, 1 AS cp, 1 AS ch, 1 AS st, 0 AS dl
  UNION ALL SELECT 'QTP2-P-002', '医用外科口罩（定数包二次验证用）', '50只/盒 独立包装 蓝色' , 3, '稳健医疗', '盒', '盒', 1, 15.8000, 1, 0, 0, 1, 1, 1, 0
  UNION ALL SELECT 'QTP2-P-003', '一次性使用输液器（定数包二次验证用）', '带针 25支/包', 3, '康泰医疗', '包', '包', 1, 8.4000, 1, 0, 0, 0, 1, 1, 0
  UNION ALL SELECT 'QTP2-P-004', '医用脱脂纱布（定数包二次验证用）', '8层 8cm*8cm 100条/包', 3, '稳健医疗', '包', '包', 1, 5.2000, 1, 0, 0, 0, 1, 1, 0
  UNION ALL SELECT 'QTP2-P-005', '一次性使用无菌手套（定数包二次验证用）', '7.5 号 无粉 100只/盒', 3, '蓝帆医疗', '盒', '盒', 1, 24.9000, 1, 0, 0, 0, 1, 1, 0
  UNION ALL SELECT 'QTP2-P-006', '医用胶带（定数包二次验证用）', '无纺布 5mm*5m 24卷/箱', 3, '蓝帆医疗', '卷', '箱', 24, 3.9000, 1, 0, 0, 0, 1, 1, 0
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
-- 【状态分布】刻意覆盖启用 / 停用两种状态，便于验证状态条色调。
-- 【幂等】先按 (template_code, version_no) 找已有模板；没有才插入模板 + 明细。
-- =====================================================================

INSERT INTO `quota_package_template`
  (`template_code`, `template_name`, `version_no`, `is_current`, `dept_id`, `status`,
   `effective_from`, `deleted`)
SELECT seed.tc, seed.tn, 1, 1, NULL, seed.st, NOW(), 0
  FROM (
  SELECT 'QTP2-TPL-001' AS tc, '门急诊一次性注射器定数包' AS tn, 1 AS st
  UNION ALL SELECT 'QTP2-TPL-002', '发热门诊外科口罩定数包', 1
  UNION ALL SELECT 'QTP2-TPL-003', '住院部输液器定数包', 1
  UNION ALL SELECT 'QTP2-TPL-004', '手术室脱脂纱布定数包', 1
  UNION ALL SELECT 'QTP2-TPL-005', '急诊科无菌手套定数包', 0
  UNION ALL SELECT 'QTP2-TPL-006', '病区护理医用胶带定数包', 1
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM `quota_package_template` t
  WHERE t.`template_code` = seed.tc AND t.`version_no` = 1 AND t.`deleted` = 0
);

-- 模板明细：商品 + 每包数量 + 单位（每包数量必须为正整数，表上有 CHECK 约束）
INSERT INTO `quota_package_template_item`
  (`template_id`, `product_id`, `quantity`, `unit`, `deleted`)
SELECT t.`template_id`, p.`product_id`, seed.qty, p.`unit`, 0
  FROM (
  SELECT 'QTP2-TPL-001' AS tc, 'QTP2-P-001' AS pc, 10 AS qty
  UNION ALL SELECT 'QTP2-TPL-002', 'QTP2-P-002', 4
  UNION ALL SELECT 'QTP2-TPL-003', 'QTP2-P-003', 25
  UNION ALL SELECT 'QTP2-TPL-004', 'QTP2-P-004', 20
  UNION ALL SELECT 'QTP2-TPL-005', 'QTP2-P-005', 10
  UNION ALL SELECT 'QTP2-TPL-006', 'QTP2-P-006', 24
) AS seed
JOIN `quota_package_template` t
  ON t.`template_code` = seed.tc AND t.`version_no` = 1 AND t.`deleted` = 0
JOIN `product` p ON p.`product_code` = seed.pc AND p.`deleted` = 0
WHERE NOT EXISTS (
  SELECT 1 FROM `quota_package_template_item` i
  WHERE i.`template_id` = t.`template_id` AND i.`product_id` = p.`product_id` AND i.`deleted` = 0
);

-- =====================================================================
-- 3. 库存批次 + 库存余额：可打包散货快照的数据源（第二批）
-- ---------------------------------------------------------------------
-- 【查询约束（PackingTaskService.packableLooseStock）】
--   inventory_balance bal
--     JOIN warehouse w（deleted=0 AND status=1
--                      AND warehouse_type LIKE '%一级%' OR '%中心%'）
--     JOIN product p（is_quota_managed=1 AND is_high_value=0
--                     AND is_cold_chain=0 AND deleted=0 AND status=1）
--     JOIN inventory_batch ib
--   WHERE bal.available_qty > 0
--
--   → 散货快照「批次」维度 = GROUP BY warehouse_id, product_id, batch_id。
--
-- 【有效期分布】刻意覆盖不同预警档位，便于验证标准状态条：
--   已过期 / 30 天内到期 / 90 天内到期 / 180 天内到期 / 正常 × 2
-- =====================================================================

-- 3.1 系统批次
INSERT INTO `inventory_batch`
  (`system_batch_no`, `product_id`, `production_batch_no`, `production_date`,
   `expire_date`, `batch_unit_price`, `status`)
SELECT seed.sbn, p.`product_id`, seed.pbn, seed.pd, seed.ed, seed.price, 1
  FROM (
  SELECT 'QTP2-BATCH-001' AS sbn, 'QTP2-P-001' AS pc, 'PBN-QTP2-001' AS pbn, DATE_SUB(CURDATE(), INTERVAL 420 DAY) AS pd, DATE_SUB(CURDATE(), INTERVAL 12 DAY) AS ed, 32.6000 AS price
  UNION ALL SELECT 'QTP2-BATCH-002', 'QTP2-P-002', 'PBN-QTP2-002', DATE_SUB(CURDATE(), INTERVAL 25 DAY), DATE_ADD(CURDATE(), INTERVAL 25 DAY), 15.8000
  UNION ALL SELECT 'QTP2-BATCH-003', 'QTP2-P-003', 'PBN-QTP2-003', DATE_SUB(CURDATE(), INTERVAL 70 DAY), DATE_ADD(CURDATE(), INTERVAL 75 DAY), 8.4000
  UNION ALL SELECT 'QTP2-BATCH-004', 'QTP2-P-004', 'PBN-QTP2-004', DATE_SUB(CURDATE(), INTERVAL 120 DAY), DATE_ADD(CURDATE(), INTERVAL 150 DAY), 5.2000
  UNION ALL SELECT 'QTP2-BATCH-005', 'QTP2-P-005', 'PBN-QTP2-005', DATE_SUB(CURDATE(), INTERVAL 200 DAY), DATE_ADD(CURDATE(), INTERVAL 420 DAY), 24.9000
  UNION ALL SELECT 'QTP2-BATCH-006', 'QTP2-P-006', 'PBN-QTP2-006', DATE_SUB(CURDATE(), INTERVAL 150 DAY), DATE_ADD(CURDATE(), INTERVAL 700 DAY), 3.9000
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
  SELECT 'QTP2-BATCH-001' AS sbn, 'QTP2-P-001' AS pc, 240 AS qty
  UNION ALL SELECT 'QTP2-BATCH-002', 'QTP2-P-002', 360
  UNION ALL SELECT 'QTP2-BATCH-003', 'QTP2-P-003', 175
  UNION ALL SELECT 'QTP2-BATCH-004', 'QTP2-P-004', 130
  UNION ALL SELECT 'QTP2-BATCH-005', 'QTP2-P-005', 280
  UNION ALL SELECT 'QTP2-BATCH-006', 'QTP2-P-006', 200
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
-- 【状态分布】刻意覆盖全部 5 种打包状态，便于验证状态条色调：
--   pending_confirm / confirmed / need_recalculate / cancelled / terminated
-- 【注意】package_count / package_quantity / planned_loose_qty / reserved_loose_qty
--   都有「必须为整数」的 CHECK 约束，因此全部取整数值。
-- =====================================================================

INSERT INTO `quota_packing_task`
  (`task_no`, `template_id`, `warehouse_id`, `product_id`, `package_count`,
   `package_quantity`, `planned_loose_qty`, `reserved_loose_qty`, `status`, `remark`)
SELECT seed.tn, t.`template_id`, w.`warehouse_id`, p.`product_id`,
       seed.cnt, seed.pq, seed.planned, seed.reserved, seed.st, seed.rm
  FROM (
  SELECT 'QTP2-TASK-001' AS tn, 'QTP2-TPL-001' AS tc, 'QTP2-P-001' AS prod, 12 AS cnt, 10 AS pq, 120 AS planned, 120 AS reserved, 'pending_confirm' AS st, '二次验证：门急诊注射器待确认打包任务' AS rm
  UNION ALL SELECT 'QTP2-TASK-002', 'QTP2-TPL-002', 'QTP2-P-002', 15, 4, 60, 60, 'pending_confirm', '二次验证：发热门诊口罩待确认打包任务'
  UNION ALL SELECT 'QTP2-TASK-003', 'QTP2-TPL-003', 'QTP2-P-003', 8, 25, 200, 200, 'confirmed', '二次验证：住院部输液器已确认打包任务'
  UNION ALL SELECT 'QTP2-TASK-004', 'QTP2-TPL-004', 'QTP2-P-004', 20, 20, 400, 0, 'need_recalculate', '二次验证：手术室纱布需重算打包任务'
  UNION ALL SELECT 'QTP2-TASK-005', 'QTP2-TPL-005', 'QTP2-P-005', 10, 10, 100, 0, 'cancelled', '二次验证：急诊科手套已取消打包任务'
  UNION ALL SELECT 'QTP2-TASK-006', 'QTP2-TPL-006', 'QTP2-P-006', 6, 24, 144, 0, 'terminated', '二次验证：病区胶带已终止打包任务'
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
-- 5. 定数包标签：8 条（覆盖 pending_print / available / picked / signed / void）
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
  SELECT 'QTP2-LABEL-001' AS ln, 'QTP2-TASK-001' AS tn, 'QTP2-TPL-001' AS tc, 'QTP2-P-001' AS prod, 10 AS pq, 'pending_print' AS st, 0 AS pcnt
  UNION ALL SELECT 'QTP2-LABEL-002', 'QTP2-TASK-001', 'QTP2-TPL-001', 'QTP2-P-001', 10, 'pending_print', 0
  UNION ALL SELECT 'QTP2-LABEL-003', 'QTP2-TASK-002', 'QTP2-TPL-002', 'QTP2-P-002', 4, 'available', 1
  UNION ALL SELECT 'QTP2-LABEL-004', 'QTP2-TASK-002', 'QTP2-TPL-002', 'QTP2-P-002', 4, 'available', 2
  UNION ALL SELECT 'QTP2-LABEL-005', 'QTP2-TASK-003', 'QTP2-TPL-003', 'QTP2-P-003', 25, 'picked', 1
  UNION ALL SELECT 'QTP2-LABEL-006', 'QTP2-TASK-003', 'QTP2-TPL-003', 'QTP2-P-003', 25, 'signed', 1
  UNION ALL SELECT 'QTP2-LABEL-007', 'QTP2-TASK-004', 'QTP2-TPL-004', 'QTP2-P-004', 20, 'void', 1
  UNION ALL SELECT 'QTP2-LABEL-008', 'QTP2-TASK-006', 'QTP2-TPL-006', 'QTP2-P-006', 24, 'available', 3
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
   AND b.`system_batch_no` = CONCAT('QTP2-BATCH-', RIGHT(p.`product_code`, 3))
WHERE l.`label_no` LIKE 'QTP2-LABEL-%'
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
  SELECT 'QTP2-EVT-001' AS en, 'QTP2-LABEL-001' AS ln, 'pack_confirm' AS et, NULL AS sb, 'pending_print' AS sa, 10.0000 AS qc, '打包确认，标签等待打印' AS rm, 1200 AS mins
  UNION ALL SELECT 'QTP2-EVT-002', 'QTP2-LABEL-002', 'pack_confirm', NULL, 'pending_print', 10.0000, '打包确认，标签等待打印', 1180
  UNION ALL SELECT 'QTP2-EVT-003', 'QTP2-LABEL-003', 'label_print', 'pending_print', 'available', 4.0000, '打印定数包唯一码标签', 1150
  UNION ALL SELECT 'QTP2-EVT-004', 'QTP2-LABEL-004', 'label_print', 'pending_print', 'available', 4.0000, '打印定数包唯一码标签', 1130
  UNION ALL SELECT 'QTP2-EVT-005', 'QTP2-LABEL-005', 'delivery_out', 'available', 'in_transit', -25.0000, '定数包配送出库', 1100
  UNION ALL SELECT 'QTP2-EVT-006', 'QTP2-LABEL-005', 'delivery_sign', 'in_transit', 'signed', 0.0000, '科室签收', 1080
  UNION ALL SELECT 'QTP2-EVT-007', 'QTP2-LABEL-006', 'delivery_out', 'available', 'in_transit', -25.0000, '定数包配送出库', 1050
  UNION ALL SELECT 'QTP2-EVT-008', 'QTP2-LABEL-006', 'delivery_sign', 'in_transit', 'signed', 0.0000, '科室签收', 1030
  UNION ALL SELECT 'QTP2-EVT-009', 'QTP2-LABEL-007', 'unpack_to_loose', 'available', 'void', 20.0000, '二次验证：拆包转散货', 1000
  UNION ALL SELECT 'QTP2-EVT-010', 'QTP2-LABEL-008', 'label_print', 'pending_print', 'available', 24.0000, '打印定数包唯一码标签', 970
  UNION ALL SELECT 'QTP2-EVT-011', 'QTP2-LABEL-008', 'terminate_to_loose', 'available', 'void', 24.0000, '二次验证：终止并退回散货', 940
  UNION ALL SELECT 'QTP2-EVT-012', 'QTP2-LABEL-003', 'label_print', 'pending_print', 'available', 4.0000, '补打定数包唯一码标签', 910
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
--   这里让「科室」与「商品」一一错开，保证 6 条互不冲突，
--   且不复用 V123 已占用的（科室, 商品）组合。
--
-- 【状态分布】覆盖启用 / 停用两种状态，便于验证状态条色调。
-- =====================================================================

INSERT INTO `quota_safety_stock`
  (`dept_id`, `product_id`, `template_id`, `min_qty`, `max_qty`, `status`, `deleted`)
SELECT d.`dept_id`, p.`product_id`, t.`template_id`, seed.min_qty, seed.max_qty, seed.st, 0
  FROM (
  SELECT 'DEPT-CARD' AS dc, 'QTP2-P-001' AS pc, 'QTP2-TPL-001' AS tc, 20.0000 AS min_qty, 100.0000 AS max_qty, 1 AS st
  UNION ALL SELECT 'DEPT-OR', 'QTP2-P-002', 'QTP2-TPL-002', 8.0000, 40.0000, 1
  UNION ALL SELECT 'DEPT-SEED-NEU', 'QTP2-P-003', 'QTP2-TPL-003', 25.0000, 120.0000, 1
  UNION ALL SELECT 'DEPT-SEED-ONC', 'QTP2-P-004', 'QTP2-TPL-004', 40.0000, 200.0000, 0
  UNION ALL SELECT 'DEPT-TEST-EMERG', 'QTP2-P-005', 'QTP2-TPL-005', 10.0000, 50.0000, 1
  UNION ALL SELECT 'DEPT-TEST-LAB', 'QTP2-P-006', 'QTP2-TPL-006', 48.0000, 240.0000, 1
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
-- =====================================================================
-- DELETE e FROM `quota_package_event` e WHERE e.`event_no` LIKE 'QTP2-EVT-%';
-- DELETE s FROM `quota_package_label_source` s
--   JOIN `quota_package_label` l ON l.`label_id` = s.`label_id`
--  WHERE l.`label_no` LIKE 'QTP2-LABEL-%';
-- DELETE FROM `quota_package_label` WHERE `label_no` LIKE 'QTP2-LABEL-%';
-- DELETE FROM `quota_packing_task` WHERE `task_no` LIKE 'QTP2-TASK-%';
-- DELETE FROM `quota_safety_stock`
--  WHERE `product_id` IN (SELECT `product_id` FROM `product` WHERE `product_code` LIKE 'QTP2-P-%');
-- DELETE i FROM `quota_package_template_item` i
--   JOIN `quota_package_template` t ON t.`template_id` = i.`template_id`
--  WHERE t.`template_code` LIKE 'QTP2-TPL-%';
-- DELETE FROM `quota_package_template` WHERE `template_code` LIKE 'QTP2-TPL-%';
-- DELETE FROM `inventory_balance`
--  WHERE `batch_id` IN (SELECT `batch_id` FROM `inventory_batch` WHERE `system_batch_no` LIKE 'QTP2-BATCH-%');
-- DELETE FROM `inventory_batch` WHERE `system_batch_no` LIKE 'QTP2-BATCH-%';
-- DELETE FROM `product` WHERE `product_code` LIKE 'QTP2-P-%';
-- =====================================================================
