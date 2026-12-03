-- =====================================================================
-- V132 · PDA 离线记录台账业务字段与界面标准化测试数据
-- ---------------------------------------------------------------------
-- 背景：
--   PDA 离线记录列表的业务字段（科室 / 库房 / 商品 / 数量 / 金额）
--   全部保存在 pda_offline_record.payload 这个 JSON 列里。
--   历史种子数据的 payload 只有 {"source":"offline","result":"replayed"}，
--   导致列表里：
--     · 商品名称列显示成操作类型（科室签收 / 系统操作）
--     · 数量/金额列全部是「-」
--     · 状态列显示「未知状态」
--   筛选区的科室 / 库房 / 商品筛选也因此完全不起作用。
--
-- 本次动作：
--   1) 给 payload 补齐标准业务字段（deptName / warehouseName /
--      productCode / productName / quantity / amount / operationTypeLabel）。
--   2) 覆盖多种状态（replayed / pending / uploaded / failed / processing），
--      让状态条呈现出不同色调。
--   3) 补足记录条数，保证分页器可以翻页。
--
-- 幂等：全部使用 INSERT ... WHERE NOT EXISTS，重复执行不会重复插入。
-- =====================================================================

INSERT INTO pda_offline_record (record_no, device_no, operation_type, payload, status, upload_time)
SELECT * FROM (
  SELECT 'PDA-V132-0001' AS record_no, 'PDA-001' AS device_no, 'delivery_sign' AS operation_type,
         '{"source":"offline","result":"replayed","deptName":"骨科","warehouseName":"骨科二级库","productCode":"QTP-P-001","productName":"界面标准化验证用医用纱布块","quantity":5,"amount":62.50,"operationTypeLabel":"科室签收"}' AS payload,
         'replayed' AS status, '2026-11-28 09:12:00' AS upload_time
  UNION ALL SELECT 'PDA-V132-0002', 'PDA-002', 'consumption',
         '{"source":"offline","result":"replayed","deptName":"心内科","warehouseName":"心内科二级库","productCode":"QTP-P-003","productName":"界面标准化验证用一次性检查手套","quantity":12,"amount":321.60,"operationTypeLabel":"科室消耗"}',
         'replayed', '2026-11-28 10:05:00'
  UNION ALL SELECT 'PDA-V132-0003', 'PDA-003', 'scan',
         '{"source":"offline","result":"pending","deptName":"手术室","warehouseName":"耗材周转库","productCode":"QTP-P-002","productName":"界面标准化验证用医用棉签","quantity":20,"amount":64.00,"operationTypeLabel":"扫码收货"}',
         'pending', '2026-11-28 11:48:00'
  UNION ALL SELECT 'PDA-V132-0004', 'PDA-001', 'requisition',
         '{"source":"offline","result":"uploaded","deptName":"肿瘤科","warehouseName":"肿瘤科二级库","productCode":"QTP-P-004","productName":"界面标准化验证用医用口罩","quantity":8,"amount":144.00,"operationTypeLabel":"科室申领"}',
         'uploaded', '2026-11-28 13:22:00'
  UNION ALL SELECT 'PDA-V132-0005', 'PDA-004', 'delivery_sign',
         '{"source":"offline","result":"processing","deptName":"神经内科","warehouseName":"神经内科二级库","productCode":"QTP-P-005","productName":"界面标准化验证用医用胶带","quantity":6,"amount":27.60,"operationTypeLabel":"拣货配送"}',
         'processing', '2026-11-28 14:37:00'
  UNION ALL SELECT 'PDA-V132-0006', 'PDA-002', 'consumption',
         '{"source":"offline","result":"failed","deptName":"骨科","warehouseName":"骨科二级库","productCode":"QTP-P-006","productName":"界面标准化验证用医用纱布垫","quantity":3,"amount":29.70,"operationTypeLabel":"科室消耗"}',
         'failed', '2026-11-28 15:50:00'
  UNION ALL SELECT 'PDA-V132-0007', 'PDA-003', 'scan',
         '{"source":"offline","result":"replayed","deptName":"测试药剂科","warehouseName":"测试药剂科二级库","productCode":"QTP2-P-001","productName":"一次性使用无菌注射器（定数包二次验证用）","quantity":10,"amount":326.00,"operationTypeLabel":"扫码收货"}',
         'replayed', '2026-11-29 08:36:00'
  UNION ALL SELECT 'PDA-V132-0008', 'PDA-001', 'requisition',
         '{"source":"offline","result":"pending","deptName":"测试检验科","warehouseName":"SPD中心库","productCode":"QTP2-P-003","productName":"一次性使用输液器（定数包二次验证用）","quantity":15,"amount":126.00,"operationTypeLabel":"科室申领"}',
         'pending', '2026-11-29 09:58:00'
  UNION ALL SELECT 'PDA-V132-0009', 'PDA-004', 'delivery_sign',
         '{"source":"offline","result":"uploaded","deptName":"信息科","warehouseName":"冷链库","productCode":"QTP2-P-005","productName":"一次性使用无菌手套（定数包二次验证用）","quantity":4,"amount":99.60,"operationTypeLabel":"科室签收"}',
         'uploaded', '2026-11-29 11:14:00'
  UNION ALL SELECT 'PDA-V132-0010', 'PDA-002', 'consumption',
         '{"source":"offline","result":"processing","deptName":"测试急诊科","warehouseName":"骨科二级库","productCode":"QTP2-P-006","productName":"医用胶带（定数包二次验证用）","quantity":9,"amount":35.10,"operationTypeLabel":"科室消耗"}',
         'processing', '2026-11-29 13:02:00'
  UNION ALL SELECT 'PDA-V132-0011', 'PDA-003', 'scan',
         '{"source":"offline","result":"replayed","deptName":"手术室","warehouseName":"耗材周转库","productCode":"QTP2-P-002","productName":"医用外科口罩（定数包二次验证用）","quantity":25,"amount":395.00,"operationTypeLabel":"扫码收货"}',
         'replayed', '2026-11-29 15:44:00'
  UNION ALL SELECT 'PDA-V132-0012', 'PDA-001', 'requisition',
         '{"source":"offline","result":"uploaded","deptName":"心内科","warehouseName":"心内科二级库","productCode":"QTP2-P-004","productName":"医用脱脂纱布（定数包二次验证用）","quantity":18,"amount":93.60,"operationTypeLabel":"科室申领"}',
         'uploaded', '2026-11-30 08:25:00'
  UNION ALL SELECT 'PDA-V132-0013', 'PDA-004', 'delivery_sign',
         '{"source":"offline","result":"failed","deptName":"肿瘤科","warehouseName":"肿瘤科二级库","productCode":"QTP-P-001","productName":"界面标准化验证用医用纱布块","quantity":7,"amount":87.50,"operationTypeLabel":"拣货配送"}',
         'failed', '2026-11-30 10:09:00'
  UNION ALL SELECT 'PDA-V132-0014', 'PDA-002', 'consumption',
         '{"source":"offline","result":"replayed","deptName":"神经内科","warehouseName":"神经内科二级库","productCode":"QTP-P-003","productName":"界面标准化验证用一次性检查手套","quantity":30,"amount":804.00,"operationTypeLabel":"科室消耗"}',
         'replayed', '2026-11-30 12:31:00'
  UNION ALL SELECT 'PDA-V132-0015', 'PDA-003', 'scan',
         '{"source":"offline","result":"pending","deptName":"测试药剂科","warehouseName":"测试药剂科二级库","productCode":"QTP-P-004","productName":"界面标准化验证用医用口罩","quantity":16,"amount":288.00,"operationTypeLabel":"扫码收货"}',
         'pending', '2026-11-30 14:47:00'
  UNION ALL SELECT 'PDA-V132-0016', 'PDA-001', 'requisition',
         '{"source":"offline","result":"processing","deptName":"骨科","warehouseName":"骨科二级库","productCode":"QTP-P-005","productName":"界面标准化验证用医用胶带","quantity":11,"amount":50.60,"operationTypeLabel":"科室申领"}',
         'processing', '2026-11-30 16:20:00'
  UNION ALL SELECT 'PDA-V132-0017', 'PDA-004', 'delivery_sign',
         '{"source":"offline","result":"uploaded","deptName":"测试检验科","warehouseName":"SPD中心库","productCode":"QTP2-P-001","productName":"一次性使用无菌注射器（定数包二次验证用）","quantity":22,"amount":717.20,"operationTypeLabel":"科室签收"}',
         'uploaded', '2026-12-01 08:42:00'
  UNION ALL SELECT 'PDA-V132-0018', 'PDA-002', 'consumption',
         '{"source":"offline","result":"replayed","deptName":"测试急诊科","warehouseName":"冷链库","productCode":"QTP2-P-003","productName":"一次性使用输液器（定数包二次验证用）","quantity":14,"amount":117.60,"operationTypeLabel":"科室消耗"}',
         'replayed', '2026-12-01 10:15:00'
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM pda_offline_record existing WHERE existing.record_no = seed.record_no
);

-- =====================================================================
-- 召回与隔离：补足不同状态的记录，保证状态条能呈现多种色调
-- （pending / processing / completed / cancelled / isolated）
-- =====================================================================
INSERT INTO recall_event
  (recall_no, business_type, product_code, product_name, warehouse_name,
   affected_qty, status, reason, create_time)
SELECT * FROM (
  SELECT 'SC2-RCL-V132-001' AS recall_no, 'recall' AS business_type, 'SEED-P-002' AS product_code,
         '联调测试导管' AS product_name, '骨科二级库' AS warehouse_name,
         12.0000 AS affected_qty, 'cancelled' AS status, '厂家取消召回：批次复检合格' AS reason,
         '2026-11-24 09:10:00' AS create_time
  UNION ALL SELECT 'SC2-RCL-V132-002', 'isolate', 'SEED-P-003', '联调测试高值骨钉',
         '心内科二级库', 5.0000, 'isolated', '库存隔离：高值骨钉外包装破损待判定', '2026-11-23 14:05:00'
  UNION ALL SELECT 'SC2-RCL-V132-003', 'recall', 'SEED-P-004', '联调测试冷链制剂',
         '冷链库', 8.0000, 'processing', '批次召回：冷链制剂温控记录异常待中心库签收', '2026-11-22 10:38:00'
  UNION ALL SELECT 'SC2-RCL-V132-004', 'isolate', 'SEED-P-005', '联调测试集采耗材',
         '肿瘤科二级库', 16.0000, 'completed', '库存隔离完成：集采耗材批次已判定报废', '2026-11-21 16:22:00'
  UNION ALL SELECT 'SC2-RCL-V132-005', 'recall', 'SEED-P-001', '联调测试敷料',
         '神经内科二级库', 20.0000, 'pending', '厂家批次召回：一次性敷料灭菌记录待复核', '2026-11-20 08:50:00'
) AS seed
WHERE NOT EXISTS (
  SELECT 1 FROM recall_event existing WHERE existing.recall_no = seed.recall_no
);
