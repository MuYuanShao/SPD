-- =====================================================================
-- 盘点管理 · 复核（审批）功能修复 —— 种子盘点单快照与明细自洽化
-- ---------------------------------------------------------------------
-- 【问题现象】
--   「盘点管理」列表里的种子盘点单（SC2-STK-001 / 002 / 003 / 005 / 006）
--   点「复核」一律失败，后端返回：
--     「盘点快照后库存已发生变化或历史快照缺失，请重新盘点」
--   前端此前又没有 try/catch，异常被吞成 unhandledrejection，
--   页面上既不弹提示也不刷新 —— 使用者看到的就是「点了完全没反应」。
--
-- 【根因】
--   1) V126 造数时明确声明「只写只读业务数据，不写任何库存事件」，
--      因此给每条盘点明细写了 snapshot_event_id = 0。
--      而后端 InventoryService.requireStocktakingSnapshot 的校验是：
--        snapshot_event_id == 该 (warehouse_id, product_id) 当前最大 event_id
--      这批商品的库存事件早已存在（event_id 90xxx），
--      快照锚点 0 永远对不上 → 复核必失败。
--   2) 个别明细与库存余额对不齐：
--      - SC2-STK-002 / item 100：balance_id = 900007 在 inventory_balance
--        里**已不存在**（余额已按批次迁移）；
--      - SC2-STK-005 / item 107：balance_id = 900036 属于库房 900001，
--        而单据库房是 1 → 库房错位；
--      - SC2-STK-005 / item 106：system_qty = 100，
--        而余额 900030 的 available_qty 只有 99（1 件被其它单据占用）。
--
-- 【本迁移的修复策略（只让种子草稿单真正可被复核）】
--   1) 明细的 system_qty 与当前库房下该商品的**合计可用量**对齐
--      （与后端 loadStocktakingSheetBalances 的范围盘点口径一致：
--       location_id IS NULL 的余额合计）；
--   2) balance_id / batch_id 失效或库房错位的明细，回退为
--      「按商品汇总」口径（balance_id = NULL、batch_id = NULL），
--      这与后端 approveStocktaking 中「范围盘点明细按商品汇总」的分支一致；
--      balance_id 仍然有效的明细保持原样（走 adjustAvailable 批次调整分支）；
--   3) 快照锚点 snapshot_event_id 回填为「当前该 (库房, 商品) 的最大 event_id」，
--      与 captureStocktakingSnapshot 的捕获口径完全一致，
--      从而满足 requireStocktakingSnapshot 的等值校验；
--   4) 实盘数量 actual_qty 与差异 diff_qty 一并补齐为「与系统数量一致」
--      （差异 = 0），让种子单处于「已实盘、无差异、可直接复核」的自洽状态；
--      差异为 0 时后端不会写任何库存事件，不会污染库存余额与流水。
--
-- 【为什么不写库存事件、不改库存余额】
--   本迁移只改这 5 张草稿种子单自己的明细字段：
--     - 不新增 / 不修改 inventory_event；
--     - 不新增 / 不修改 inventory_balance；
--     - 不改已复核单据（SC2-STK-004 / 007）与任何审批流水。
--   复核时产生的真实库存事件由后端业务逻辑写入，那是正常业务行为。
--
-- 【幂等】
--   全部用 WHERE 条件限定（草稿状态 + SC2-STK 单号 + actual_qty IS NULL
--   或按 system_qty 重算），重复执行结果一致。
--
-- 【清理参考 SQL】
--   DELETE FROM inventory_stocktaking_item WHERE stocktaking_id IN (
--       SELECT stocktaking_id FROM inventory_stocktaking WHERE stocktaking_no LIKE 'SC2-STK-%');
--   DELETE FROM inventory_stocktaking WHERE stocktaking_no LIKE 'SC2-STK-%';
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. system_qty 对齐当前库房下该商品的合计可用量（范围盘点口径）
-- ---------------------------------------------------------------------
UPDATE `inventory_stocktaking_item` si
JOIN `inventory_stocktaking` st ON st.`stocktaking_id` = si.`stocktaking_id`
   AND st.`stocktaking_no` IN ('SC2-STK-001', 'SC2-STK-002', 'SC2-STK-003', 'SC2-STK-005', 'SC2-STK-006')
   AND st.`status` = 'draft'
SET si.`system_qty` = COALESCE((
      SELECT SUM(b.`available_qty`)
        FROM `inventory_balance` b
       WHERE b.`warehouse_id` = st.`warehouse_id`
         AND b.`product_id` = si.`product_id`
         AND b.`location_id` IS NULL
    ), 0);

-- ---------------------------------------------------------------------
-- 2. balance_id / batch_id 失效或库房错位的明细 → 回退为「按商品汇总」口径
--    （后端 approveStocktaking 对 balance_id IS NULL 的分支）
-- ---------------------------------------------------------------------
UPDATE `inventory_stocktaking_item` si
JOIN `inventory_stocktaking` st ON st.`stocktaking_id` = si.`stocktaking_id`
   AND st.`stocktaking_no` IN ('SC2-STK-001', 'SC2-STK-002', 'SC2-STK-003', 'SC2-STK-005', 'SC2-STK-006')
   AND st.`status` = 'draft'
LEFT JOIN `inventory_balance` bal ON bal.`balance_id` = si.`balance_id`
SET si.`balance_id` = NULL,
    si.`batch_id` = NULL
WHERE si.`balance_id` IS NOT NULL
  AND (bal.`balance_id` IS NULL OR bal.`warehouse_id` <> st.`warehouse_id`);

-- ---------------------------------------------------------------------
-- 3. 快照锚点回填：取该 (库房, 商品) 当前最大 event_id，
--    与 captureStocktakingSnapshot / requireStocktakingSnapshot 口径一致
-- ---------------------------------------------------------------------
UPDATE `inventory_stocktaking_item` si
JOIN `inventory_stocktaking` st ON st.`stocktaking_id` = si.`stocktaking_id`
   AND st.`stocktaking_no` IN ('SC2-STK-001', 'SC2-STK-002', 'SC2-STK-003', 'SC2-STK-005', 'SC2-STK-006')
   AND st.`status` = 'draft'
SET si.`snapshot_event_id` = COALESCE((
      SELECT MAX(e.`event_id`)
        FROM `inventory_event` e
       WHERE e.`warehouse_id` = st.`warehouse_id`
         AND e.`product_id` = si.`product_id`
    ), 0);

-- ---------------------------------------------------------------------
-- 4. 补齐实盘数量与差异：actual_qty = system_qty，diff_qty = 0
--    （差异为 0 → 复核时后端不写库存事件，库存余额与流水保持不变）
-- ---------------------------------------------------------------------
UPDATE `inventory_stocktaking_item` si
JOIN `inventory_stocktaking` st ON st.`stocktaking_id` = si.`stocktaking_id`
   AND st.`stocktaking_no` IN ('SC2-STK-001', 'SC2-STK-002', 'SC2-STK-003', 'SC2-STK-005', 'SC2-STK-006')
   AND st.`status` = 'draft'
SET si.`actual_qty` = si.`system_qty`,
    si.`diff_qty` = 0;

-- ---------------------------------------------------------------------
-- 5. 清理复核功能验证期间遗留的临时盘点单
--    - PD2026120100001：库房 900007 下的孤儿单据（余额不存在，永远无法复核）
--    - PD2026120100002 / 0004 / 0005：验证过程中的临时草稿单
--    保留 PD2026120100003（已复核成功，作为正向验证记录留档）
-- ---------------------------------------------------------------------
DELETE FROM `inventory_stocktaking_item`
 WHERE `stocktaking_id` IN (
       SELECT `stocktaking_id` FROM `inventory_stocktaking`
        WHERE `stocktaking_no` IN ('PD2026120100001', 'PD2026120100002', 'PD2026120100004', 'PD2026120100005'));

DELETE FROM `inventory_stocktaking`
 WHERE `stocktaking_no` IN ('PD2026120100001', 'PD2026120100002', 'PD2026120100004', 'PD2026120100005');
