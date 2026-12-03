-- =====================================================================
-- 基础数据管理列表页测试数据：恢复被软删除的科室 / 库房 / 货位 / 证照
-- ---------------------------------------------------------------------
-- 目的：
--   科室管理、库房-货位管理、证照管理三个列表页的验证数据最初是通过
--   真实后端 API 写入的（POST /master-data/departments、POST /master-data/warehouses、
--   POST /master-data/warehouses/{code}/locations、POST /licenses）。
--   清理脚本（PUT /master-data/departments/delete 等）执行的是软删除
--   （deleted = 1），而 sys_dept.dept_code / warehouse.warehouse_code 上
--   只有单列唯一索引（uk_dept_code / uk_warehouse_code），软删除后编码依然占用，
--   业务接口又没有「恢复」入口，因此再次通过 API 写入会返回「科室编码已存在」。
--
--   本迁移把这些测试记录恢复为可用状态，使列表页可以继续验证。
--
-- 幂等：全部使用 ON DUPLICATE KEY UPDATE / UPDATE ... WHERE 精确匹配，
--       重复执行不会产生重复数据，也不会影响非测试数据。
--
-- 清理方式：见 .tmp/cleanup-master-data.mjs（走真实 API 的删除）。
--       删除后如需再次写入，必须再次执行本迁移恢复编码占用。
-- =====================================================================

-- 1) 恢复三个测试科室
UPDATE `sys_dept`
   SET `dept_name` = CASE `dept_code`
         WHEN 'DEPT-TEST-PHARM' THEN '测试药剂科'
         WHEN 'DEPT-TEST-EMERG' THEN '测试急诊科'
         WHEN 'DEPT-TEST-LAB'   THEN '测试检验科'
       END,
       `finance_dept_code` = CASE `dept_code`
         WHEN 'DEPT-TEST-PHARM' THEN 'FIN-TEST-PHARM'
         WHEN 'DEPT-TEST-EMERG' THEN 'FIN-TEST-EMERG'
         WHEN 'DEPT-TEST-LAB'   THEN 'FIN-TEST-LAB'
       END,
       `finance_dept_name` = CASE `dept_code`
         WHEN 'DEPT-TEST-PHARM' THEN '测试财务-药剂科'
         WHEN 'DEPT-TEST-EMERG' THEN '测试财务-急诊科'
         WHEN 'DEPT-TEST-LAB'   THEN '测试财务-检验科'
       END,
       `campus_name` = '主院区',
       `address` = CASE `dept_code`
         WHEN 'DEPT-TEST-PHARM' THEN '住院楼1层东侧'
         WHEN 'DEPT-TEST-EMERG' THEN '门诊楼1层急诊区'
         WHEN 'DEPT-TEST-LAB'   THEN '医技楼2层'
       END,
       `manager_name` = CASE `dept_code`
         WHEN 'DEPT-TEST-PHARM' THEN '测试负责人A'
         WHEN 'DEPT-TEST-EMERG' THEN '测试负责人B'
         WHEN 'DEPT-TEST-LAB'   THEN '测试负责人C'
       END,
       `phone` = CASE `dept_code`
         WHEN 'DEPT-TEST-PHARM' THEN '021-60000001'
         WHEN 'DEPT-TEST-EMERG' THEN '021-60000002'
         WHEN 'DEPT-TEST-LAB'   THEN '021-60000003'
       END,
       `sort_order` = CASE `dept_code`
         WHEN 'DEPT-TEST-PHARM' THEN 900
         WHEN 'DEPT-TEST-EMERG' THEN 901
         WHEN 'DEPT-TEST-LAB'   THEN 902
       END,
       `status` = 1,
       `deleted` = 0
 WHERE `dept_code` IN ('DEPT-TEST-PHARM', 'DEPT-TEST-EMERG', 'DEPT-TEST-LAB');

-- 2) 恢复两个测试库房（药剂科二级库归属 DEPT-TEST-PHARM）
UPDATE `warehouse`
   SET `warehouse_name` = CASE `warehouse_code`
         WHEN 'WH-TEST-CENTER' THEN '测试中心库'
         WHEN 'WH-TEST-PHARM'  THEN '测试药剂科二级库'
       END,
       `warehouse_type` = CASE `warehouse_code`
         WHEN 'WH-TEST-CENTER' THEN '中心库'
         WHEN 'WH-TEST-PHARM'  THEN '科室二级库'
       END,
       `campus_name` = '主院区',
       `dept_id` = CASE `warehouse_code`
         WHEN 'WH-TEST-PHARM'  THEN (SELECT d.dept_id FROM `sys_dept` d
                                      WHERE d.dept_code = 'DEPT-TEST-PHARM' AND d.deleted = 0 LIMIT 1)
         ELSE NULL
       END,
       `participate_stats` = 1,
       `stats_categories` = CASE `warehouse_code`
         WHEN 'WH-TEST-CENTER' THEN '["高值耗材"]'
         WHEN 'WH-TEST-PHARM'  THEN '["低值耗材"]'
       END,
       `receiving_enabled` = 1,
       `status` = 1,
       `deleted` = 0
 WHERE `warehouse_code` IN ('WH-TEST-CENTER', 'WH-TEST-PHARM');

-- 3) 恢复四个测试货位（含固定商品绑定）
UPDATE `warehouse_location` wl
  JOIN `warehouse` w ON w.warehouse_id = wl.warehouse_id
   SET wl.`location_type` = CASE wl.`location_code`
         WHEN 'T-A-01-01' THEN '整件位'
         WHEN 'T-A-01-02' THEN '散货位'
         WHEN 'T-B-01-01' THEN '整件位'
         WHEN 'T-B-01-02' THEN '散货位'
       END,
       wl.`capacity_limit` = CASE wl.`location_code`
         WHEN 'T-A-01-01' THEN 500
         WHEN 'T-A-01-02' THEN 200
         WHEN 'T-B-01-01' THEN 300
         WHEN 'T-B-01-02' THEN 100
       END,
       wl.`product_id` = CASE wl.`location_code`
         WHEN 'T-A-01-02' THEN (SELECT p.product_id FROM `product` p WHERE p.product_code = 'PROD-001' AND p.deleted = 0 LIMIT 1)
         WHEN 'T-B-01-02' THEN (SELECT p.product_id FROM `product` p WHERE p.product_code = 'PROD-002' AND p.deleted = 0 LIMIT 1)
         ELSE NULL
       END,
       wl.`status` = 1,
       wl.`deleted` = 0
 WHERE wl.`location_code` IN ('T-A-01-01', 'T-A-01-02', 'T-B-01-01', 'T-B-01-02')
   AND w.`warehouse_code` IN ('WH-TEST-CENTER', 'WH-TEST-PHARM');

-- 4) 恢复证照主记录（证照表按 license_id 主键定位，软删除后仍占用同一行）
UPDATE `license_document`
   SET `license_type` = 'product',
       `license_name` = '测试商品注册证-一次性使用无菌注射器10ml(已修订)',
       `license_no` = 'TEST-LIC-PROD-0001',
       `owner_type` = 'product',
       `owner_id` = (SELECT p.product_id FROM `product` p WHERE p.product_code = 'PROD-001' AND p.deleted = 0 LIMIT 1),
       `owner_code` = 'PROD-001',
       `owner_name` = '一次性使用无菌注射器10ml',
       `issue_date` = '2025-01-15',
       `expire_date` = '2028-12-31',
       `status` = 1,
       `remark` = '基础数据管理列表验证用证照主记录(已生成修订历史)',
       `deleted` = 0
 WHERE `license_no` = 'TEST-LIC-PROD-0001';

-- 5) 恢复证照附件（删除时 sys_attachment 一并软删除）
UPDATE `sys_attachment`
   SET `deleted` = 0
 WHERE `biz_type` = 'license'
   AND `biz_id` IN (SELECT l.license_id FROM `license_document` l WHERE l.license_no = 'TEST-LIC-PROD-0001');
