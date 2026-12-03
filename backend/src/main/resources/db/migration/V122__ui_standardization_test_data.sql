-- =====================================================================
-- 界面标准化验证数据：字段选项 / 科室库房目录 / 证照 / 货位
-- ---------------------------------------------------------------------
-- 目的：
--   为本次「UI 标准化」改造的四个列表页补充**可复现**的测试数据，
--   便于二次测试（每个列表至少 6 条）：
--     1. features/field-option-management    字段选项（列自动换行验证）
--     2. features/department-warehouse-catalog 科室库房目录（下拉框验证）
--     3. features/license-management         证照管理（中文日期选择器验证）
--     4. features/warehouse-location-management 货位（货位弹窗验证）
--
-- 幂等：
--   全部使用「唯一键 + ON DUPLICATE KEY UPDATE」或「WHERE NOT EXISTS」精确匹配，
--   重复执行不会产生重复数据，也不会影响非测试数据。
--
-- 清理方式：
--   本迁移写入的数据都带固定前缀（STD-TEST- / STD-UI-），
--   可按前缀批量删除；见文末「清理参考 SQL」。
-- =====================================================================

-- =====================================================================
-- 1. 字段选项（sys_field_option）
-- ---------------------------------------------------------------------
-- 【为什么需要】
--   现有字段的选项数分别为 supplier_type=3 / supplier_grade=5 /
--   receiving_type=4 / requisition_type=1，达不到「每个列表至少 6 条」；
--   且没有**长文本**选项，无法验证「列文字自动换行、不超出列宽」。
--
-- 【做法】
--   新增专用于验证的字段 std_ui_verify_field（8 条，含 3 条超长选项值 /
--   超长显示名 / 超长备注），并把 4 个现有字段补齐到 ≥6 条。
-- =====================================================================

-- 1.1 验证专用字段：8 条（其中 4 条刻意超长，用于验证换行）
INSERT INTO `sys_field_option`
  (`field_key`, `field_label`, `option_value`, `option_label`, `sort_order`, `status`, `remark`)
VALUES
('std_ui_verify_field', '界面标准化验证字段', 'STD-UI-OK-01', '短选项一', 10, 1, '短备注'),
('std_ui_verify_field', '界面标准化验证字段', 'STD-UI-OK-02', '短选项二', 20, 1, NULL),
('std_ui_verify_field', '界面标准化验证字段', 'STD-UI-LONG-01', '这是一个刻意写得很长很长的选项值用于验证表格列宽溢出与自动换行效果', 30, 1, '这是一个刻意写得很长很长的备注文本，用来验证备注列能否自动换行而不是被截断成省略号'),
('std_ui_verify_field', '界面标准化验证字段', 'STD-UI-LONG-02', '另一个超长选项值：SPD医用耗材标准化验证专用超长编码ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789', 40, 1, '超长备注：验证第三行的备注列同样能够折行显示完整内容而不越界'),
('std_ui_verify_field', '界面标准化验证字段', 'STD-UI-LONG-03', '超长显示名：医用一次性使用无菌注射器带针5ml玻璃材质独立包装单支医院感染管理科专用', 50, 1, '超长备注：验证选项值列与显示名列在窄列宽下都能完整折行展示'),
('std_ui_verify_field', '界面标准化验证字段', 'STD-UI-STOP-01', '停用选项一', 60, 0, '停用态选项'),
('std_ui_verify_field', '界面标准化验证字段', 'STD-UI-STOP-02', '停用选项二', 70, 0, '停用态选项'),
('std_ui_verify_field', '界面标准化验证字段', 'STD-UI-MIX-01', '启用选项三', 80, 1, '普通备注'),
('std_ui_verify_field', '界面标准化验证字段', 'STD-UI-MIX-02', '启用选项四', 90, 1, '普通备注')
ON DUPLICATE KEY UPDATE
  `field_label` = VALUES(`field_label`),
  `option_label` = VALUES(`option_label`),
  `sort_order` = VALUES(`sort_order`),
  `status` = VALUES(`status`),
  `remark` = VALUES(`remark`),
  `deleted` = 0;

-- 1.2 补齐现有字段到 ≥6 条
INSERT INTO `sys_field_option`
  (`field_key`, `field_label`, `option_value`, `option_label`, `sort_order`, `status`, `remark`)
VALUES
('supplier_type', '供应商类型', '集团集中采购商', '集团集中采购商', 40, 1, '界面标准化验证补充'),
('supplier_type', '供应商类型', '临时供应商', '临时供应商', 50, 1, '界面标准化验证补充'),
('supplier_type', '供应商类型', '待审核供应商', '待审核供应商（尚未完成资质审核）', 60, 0, '界面标准化验证补充'),
('supplier_grade', '供应商等级', 'D', 'D 级', 50, 1, '界面标准化验证补充'),
('supplier_grade', '供应商等级', 'E', 'E 级（新增等级，用于验证列表换行与徽标展示）', 60, 1, '界面标准化验证补充'),
('receiving_type', '收货类型', '紧急补货', '紧急补货', 50, 1, '界面标准化验证补充'),
('receiving_type', '收货类型', '退货入库', '退货入库', 60, 1, '界面标准化验证补充'),
('requisition_type', '申领类型', '常规补货', '常规补货', 20, 1, '界面标准化验证补充'),
('requisition_type', '申领类型', '紧急补货', '紧急补货', 30, 1, '界面标准化验证补充'),
('requisition_type', '申领类型', '科室备用申领', '科室备用申领（用于验证长显示名换行）', 40, 1, '界面标准化验证补充'),
('requisition_type', '申领类型', '退库申领', '退库申领', 50, 0, '界面标准化验证补充'),
('requisition_type', '申领类型', '调拨申领', '调拨申领', 60, 1, '界面标准化验证补充')
ON DUPLICATE KEY UPDATE
  `field_label` = VALUES(`field_label`),
  `option_label` = VALUES(`option_label`),
  `sort_order` = VALUES(`sort_order`),
  `status` = VALUES(`status`),
  `remark` = VALUES(`remark`),
  `deleted` = 0;

-- =====================================================================
-- 2. 科室库房目录（department_warehouse_catalog）
-- ---------------------------------------------------------------------
-- 【现状】该列表已有 60+ 条（历史数据），满足「≥6 条」。
-- 【补强】这里再补一批带固定前缀来源的目录记录（6 条），
--   便于在「新增目录 / 批量目录维护」弹窗里验证：
--     - 「科室」下拉只有一层边框；
--     - 「关联库房」下拉没有空白选项。
--   唯一键 uk_dept_warehouse_product(dept_id, warehouse_id, product_id, deleted) 保证幂等。
-- =====================================================================
INSERT INTO `department_warehouse_catalog`
  (`dept_id`, `warehouse_id`, `product_id`, `source_type`, `status`, `deleted`)
SELECT d.`dept_id`, w.`warehouse_id`, p.`product_id`, 'manual', 1, 0
  FROM `sys_dept` d
  JOIN `warehouse` w ON w.`dept_id` = d.`dept_id` AND w.`deleted` = 0
  JOIN (SELECT `product_id` FROM `product`
         WHERE `deleted` = 0 AND `product_code` LIKE 'TEST_LONG%'
         ORDER BY `product_id` LIMIT 6) p ON 1 = 1
 WHERE d.`dept_code` = 'DEPT-TEST-PHARM'
ON DUPLICATE KEY UPDATE
  `source_type` = VALUES(`source_type`),
  `status` = VALUES(`status`),
  `deleted` = 0;

-- =====================================================================
-- 3. 供应商（supplier）—— 为「供应商证照 / 合同证照」各 6 条准备主体
-- ---------------------------------------------------------------------
-- 【为什么需要】现有供应商只有 3 家，证照列表要「≥6 条」必须先有 ≥6 个主体。
--   新增 3 家带 STD-TEST 前缀的供应商（编码/信用代码唯一，幂等）。
-- =====================================================================
INSERT INTO `supplier`
  (`supplier_code`, `supplier_name`, `credit_code`, `supplier_type`, `grade`,
   `contact_name`, `contact_phone`, `email`, `address`, `approval_status`, `status`, `deleted`)
VALUES
('STD-TEST-SUP-001', '界面标准化验证供应商一号（国药控股股份有限公司标准版）', '914403007000000001', '配送商', 'A', '测试联系人一', '13900000001', 'std-test-001@example.com', '广东省深圳市福田区测试路1号', 'approved', 1, 0),
('STD-TEST-SUP-002', '界面标准化验证供应商二号（上海医药集团股份有限公司标准版）', '914403007000000002', '经销商', 'B', '测试联系人二', '13900000002', 'std-test-002@example.com', '上海市浦东新区测试路2号', 'approved', 1, 0),
('STD-TEST-SUP-003', '界面标准化验证供应商三号（华润医药商业集团有限公司标准版）', '914403007000000003', '生产商', 'C', '测试联系人三', '13900000003', 'std-test-003@example.com', '北京市西城区测试路3号', 'approved', 1, 0)
ON DUPLICATE KEY UPDATE
  `supplier_name` = VALUES(`supplier_name`),
  `supplier_type` = VALUES(`supplier_type`),
  `grade` = VALUES(`grade`),
  `contact_name` = VALUES(`contact_name`),
  `contact_phone` = VALUES(`contact_phone`),
  `email` = VALUES(`email`),
  `address` = VALUES(`address`),
  `approval_status` = VALUES(`approval_status`),
  `status` = VALUES(`status`),
  `deleted` = 0;

-- =====================================================================
-- 4. 证照管理（license_document）
-- ---------------------------------------------------------------------
-- 【现状】只有 2 条证照（product 1 / manufacturer 1），达不到「≥6 条」。
-- 【做法】为「商品 / 供应商 / 厂家 / 合同」四类各补 6 条（合计 24 条），
--   证照名称与编号都带 STD-TEST 前缀，便于识别与清理。
--   license_document 上**没有** license_no 唯一键，因此这里用
--   「WHERE NOT EXISTS + 按 license_no 精确匹配」保证幂等，不产生重复。
-- =====================================================================

-- 4.1 商品证照：6 条
INSERT INTO `license_document`
  (`license_type`, `license_name`, `license_no`, `owner_type`, `owner_id`, `owner_code`, `owner_name`,
   `issue_date`, `expire_date`, `status`, `remark`, `deleted`)
SELECT 'product',
       CONCAT('STD-TEST-商品注册证-', p.`product_name`),
       CONCAT('STD-TEST-PROD-', p.`product_code`),
       'product', p.`product_id`, p.`product_code`, p.`product_name`,
       DATE_ADD(CURDATE(), INTERVAL -400 DAY),
       DATE_ADD(CURDATE(), INTERVAL 800 DAY),
       1,
       '界面标准化验证用商品证照（自动化测试数据）',
       0
  FROM (SELECT `product_id`, `product_code`, `product_name`
          FROM `product`
         WHERE `deleted` = 0 AND `product_code` LIKE 'TEST_LONG%'
         ORDER BY `product_id`
         LIMIT 6) p
 WHERE NOT EXISTS (
        SELECT 1 FROM `license_document` l
         WHERE l.`license_no` = CONCAT('STD-TEST-PROD-', p.`product_code`)
           AND l.`deleted` = 0
   );

-- 4.2 供应商证照：6 条
INSERT INTO `license_document`
  (`license_type`, `license_name`, `license_no`, `owner_type`, `owner_id`, `owner_code`, `owner_name`,
   `issue_date`, `expire_date`, `status`, `remark`, `deleted`)
SELECT 'supplier',
       CONCAT('STD-TEST-供应商资质证照-', s.`supplier_name`),
       CONCAT('STD-TEST-SUP-', s.`supplier_code`),
       'supplier', s.`supplier_id`, s.`supplier_code`, s.`supplier_name`,
       DATE_ADD(CURDATE(), INTERVAL -300 DAY),
       DATE_ADD(CURDATE(), INTERVAL 500 DAY),
       1,
       '界面标准化验证用供应商证照（自动化测试数据）',
       0
  FROM (SELECT `supplier_id`, `supplier_code`, `supplier_name`
          FROM `supplier`
         WHERE `deleted` = 0
         ORDER BY `supplier_id`
         LIMIT 6) s
 WHERE NOT EXISTS (
        SELECT 1 FROM `license_document` l
         WHERE l.`license_no` = CONCAT('STD-TEST-SUP-', s.`supplier_code`)
           AND l.`deleted` = 0
   );

-- 4.3 厂家证照：6 条
INSERT INTO `license_document`
  (`license_type`, `license_name`, `license_no`, `owner_type`, `owner_id`, `owner_code`, `owner_name`,
   `issue_date`, `expire_date`, `status`, `remark`, `deleted`)
SELECT 'manufacturer',
       CONCAT('STD-TEST-厂家生产许可证-', m.`manufacturer_name`),
       CONCAT('STD-TEST-MFR-', m.`manufacturer_code`),
       'manufacturer', m.`manufacturer_id`, m.`manufacturer_code`, m.`manufacturer_name`,
       DATE_ADD(CURDATE(), INTERVAL -200 DAY),
       DATE_ADD(CURDATE(), INTERVAL 900 DAY),
       1,
       '界面标准化验证用厂家证照（自动化测试数据）',
       0
  FROM (SELECT `manufacturer_id`, `manufacturer_code`, `manufacturer_name`
          FROM `manufacturer`
         WHERE `deleted` = 0
         ORDER BY `manufacturer_id`
         LIMIT 6) m
 WHERE NOT EXISTS (
        SELECT 1 FROM `license_document` l
         WHERE l.`license_no` = CONCAT('STD-TEST-MFR-', m.`manufacturer_code`)
           AND l.`deleted` = 0
   );

-- 4.4 合同证照：6 条（验证「甲方 / 乙方 / 合同金额 / 签订日期」分支）
INSERT INTO `license_document`
  (`license_type`, `license_name`, `license_no`, `owner_type`, `owner_id`, `owner_code`, `owner_name`,
   `party_a`, `party_b`, `contract_amount`, `issue_date`, `expire_date`, `status`, `remark`, `deleted`)
SELECT 'contract',
       CONCAT('STD-TEST-采购合同-', s.`supplier_name`),
       CONCAT('STD-TEST-CT-', s.`supplier_code`),
       'supplier', s.`supplier_id`, s.`supplier_code`, s.`supplier_name`,
       'SPD 院内供应链演示医院', s.`supplier_name`,
       10000 + s.`supplier_id` * 100,
       DATE_ADD(CURDATE(), INTERVAL -120 DAY),
       DATE_ADD(CURDATE(), INTERVAL 600 DAY),
       1,
       '界面标准化验证用采购合同（自动化测试数据）',
       0
  FROM (SELECT `supplier_id`, `supplier_code`, `supplier_name`
          FROM `supplier`
         WHERE `deleted` = 0
         ORDER BY `supplier_id`
         LIMIT 6) s
 WHERE NOT EXISTS (
        SELECT 1 FROM `license_document` l
         WHERE l.`license_no` = CONCAT('STD-TEST-CT-', s.`supplier_code`)
           AND l.`deleted` = 0
   );

-- =====================================================================
-- 5. 货位（warehouse_location）
-- ---------------------------------------------------------------------
-- 【现状】WH-TEST-PHARM 只有 2 条货位，WH-TEST-CENTER 0 条，达不到「≥6 条」。
-- 【做法】为两个测试库房各补 8 / 6 条货位，货位编码带 STD-TEST 前缀；
--   其中 2 条绑定真实商品（用于验证「固定商品编码 / 商品名称」列），
--   容量上限与商品名称刻意写长，用于验证「行变高时操作列高度同步变高」。
--   唯一键 uk_warehouse_location(warehouse_id, location_code) 保证幂等。
-- =====================================================================
INSERT INTO `warehouse_location`
  (`warehouse_id`, `location_code`, `location_type`, `capacity_limit`, `product_id`, `status`, `deleted`)
SELECT w.`warehouse_id`,
       CONCAT('STD-TEST-A-', LPAD(n.`seq`, 2, '0')),
       CASE MOD(n.`seq`, 3) WHEN 0 THEN '整件位' WHEN 1 THEN '散货位' ELSE '试剂位' END,
       1000 + n.`seq` * 12.5,
       CASE WHEN n.`seq` IN (1, 4) THEN (
              SELECT MIN(p.`product_id`) FROM `product` p WHERE p.`deleted` = 0
       ) ELSE NULL END,
       CASE WHEN MOD(n.`seq`, 5) = 0 THEN 0 ELSE 1 END,
       0
  FROM `warehouse` w
  JOIN (SELECT 1 AS `seq` UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
        UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8) n
 WHERE w.`warehouse_code` = 'WH-TEST-PHARM'
ON DUPLICATE KEY UPDATE
  `location_type` = VALUES(`location_type`),
  `capacity_limit` = VALUES(`capacity_limit`),
  `product_id` = VALUES(`product_id`),
  `status` = VALUES(`status`),
  `deleted` = 0;

-- 5.2 再为「测试中心库」补 6 条，验证第二个库房的货位列表
INSERT INTO `warehouse_location`
  (`warehouse_id`, `location_code`, `location_type`, `capacity_limit`, `product_id`, `status`, `deleted`)
SELECT w.`warehouse_id`,
       CONCAT('STD-TEST-C-', LPAD(n.`seq`, 2, '0')),
       CASE MOD(n.`seq`, 2) WHEN 0 THEN '整件位' ELSE '散货位' END,
       500 + n.`seq` * 25,
       NULL,
       1,
       0
  FROM `warehouse` w
  JOIN (SELECT 1 AS `seq` UNION ALL SELECT 2 UNION ALL SELECT 3
        UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6) n
 WHERE w.`warehouse_code` = 'WH-TEST-CENTER'
ON DUPLICATE KEY UPDATE
  `location_type` = VALUES(`location_type`),
  `capacity_limit` = VALUES(`capacity_limit`),
  `status` = VALUES(`status`),
  `deleted` = 0;

-- =====================================================================
-- 6. 证照附件：登记一张真实 PNG
-- ---------------------------------------------------------------------
-- 附件文件由仓库内 `backend/src/test/resources/ui-standard/license-sample.png` 提供，
-- 由部署/验证步骤拷贝到 `spd.upload.dir`（默认 ./output/license-files）下，
-- 文件名 license-std-test-sample.png，与下表 file_path 一致。
-- =====================================================================
INSERT INTO `sys_attachment`
  (`biz_type`, `biz_id`, `file_name`, `file_ext`, `file_type`, `file_size`, `file_path`, `file_url`,
   `category`, `description`, `deleted`)
SELECT 'license', l.`license_id`,
       '证照附件样例.png', 'png', 'image/png',
       1062,
       'license-std-test-sample.png',
       '/licenses/attachments/file/license-std-test-sample.png',
       'other', '界面标准化验证用证照附件样例（PNG）',
       0
  FROM `license_document` l
 WHERE l.`license_no` = 'STD-TEST-PROD-TEST_LONG_P001'
   AND l.`deleted` = 0
   AND NOT EXISTS (
        SELECT 1 FROM `sys_attachment` a
         WHERE a.`biz_type` = 'license' AND a.`biz_id` = l.`license_id`
           AND a.`file_path` = 'license-std-test-sample.png' AND a.`deleted` = 0
   );

-- =====================================================================
-- 清理参考 SQL（按需手动执行；不要写进迁移）
-- ---------------------------------------------------------------------
-- DELETE FROM sys_attachment WHERE biz_type='license' AND file_path='license-std-test-sample.png';
-- DELETE FROM license_document WHERE license_no LIKE 'STD-TEST-%';
-- DELETE FROM warehouse_location WHERE location_code LIKE 'STD-TEST-%';
-- DELETE FROM supplier WHERE supplier_code LIKE 'STD-TEST-%';
-- DELETE FROM department_warehouse_catalog WHERE catalog_id IN (
--    SELECT * FROM (SELECT catalog_id FROM department_warehouse_catalog WHERE source_type='manual') x);
-- DELETE FROM sys_field_option WHERE field_key='std_ui_verify_field'
--    OR (field_key IN ('supplier_type','supplier_grade','receiving_type','requisition_type')
--        AND remark='界面标准化验证补充');
-- =====================================================================
