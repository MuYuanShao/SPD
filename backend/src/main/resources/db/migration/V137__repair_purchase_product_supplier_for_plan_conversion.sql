-- =====================================================================
-- 修复「需求转计划」提示「计划明细配送商缺失或已停用」
-- ---------------------------------------------------------------------
-- 【现象】
--   「采购需求池」勾选已审核需求 → 点「需求转计划」→ 接口返回 400：
--     「计划明细配送商缺失或已停用，请先维护商品配送商」
--   用户侧表现为「需求转计划」不可用（无法生成采购计划）。
--
-- 【根因】
--   MixedPurchasePlanService.create() 的候选需求查询把
--     p.supplier_id AS supplier_id
--     LEFT JOIN supplier s ON s.supplier_id = p.supplier_id
--   作为计划明细的**唯一配送商来源**，随后 validateLine() 校验：
--     supplier_id 非空 + 供应商 status=1 + deleted=0。
--   而界面标准化种子数据（V123__quota_package_ui_standardization_test_data.sql
--   等）插入 product 时**没有写 supplier_id**，导致这些商品的 supplier_id 为 NULL。
--   于是需求行本身合法（demand_status='approved'），但转计划时
--   validateLine() 判定「配送商缺失」而抛错。
--
--   注意：这**不是** SQL 占位符 / 字段名 / 枚举 / 外键错误，
--   V136 修掉的 DuplicateKeyException（uk_plan_item_demand）已是另一个
--   历史问题；当前失败点在业务数据缺字段，而不是语句本身。
--
-- 【修复】
--   给「启用且未删除、但 supplier_id 为空、且已被采购需求引用」的商品
--   补一个**真实存在且启用**的配送商：
--     - 优先复用该商品所在定数包 / 库存批次已关联的配送商（inventory_batch.supplier_id）；
--     - 没有批次配送商时，回落到「按供应商主键顺序取第一个启用供应商」。
--   补齐后这些需求即可正常转计划。
--
-- 【为什么只补「被采购需求引用」的商品】
--   范围限定在最小必要集合：只修复真正会阻断「需求转计划」链路的数据，
--   不去批量改动其它目录商品，避免影响定数包 / 库存 / 冷链等其它业务。
--
-- 【幂等性】
--   只更新 supplier_id IS NULL 的行；重复执行结果一致。
-- =====================================================================

-- 1) 优先用商品自身的库存批次配送商补齐（批次上的 supplier_id 是业务上真实的配送来源）
UPDATE `product` p
   SET p.`supplier_id` = (
         SELECT MIN(b.`supplier_id`)
           FROM `inventory_batch` b
           JOIN `supplier` s2
             ON s2.`supplier_id` = b.`supplier_id`
            AND s2.`deleted` = 0
            AND s2.`status` = 1
          WHERE b.`product_id` = p.`product_id`
            AND b.`supplier_id` IS NOT NULL
       )
 WHERE p.`supplier_id` IS NULL
   AND p.`deleted` = 0
   AND p.`status` = 1
   AND EXISTS (
         SELECT 1 FROM `purchase_demand` pd
          WHERE pd.`product_id` = p.`product_id`
       )
   AND EXISTS (
         SELECT 1 FROM `inventory_batch` b2
          WHERE b2.`product_id` = p.`product_id`
            AND b2.`supplier_id` IS NOT NULL
       );

-- 2) 批次里也没有配送商的，回落到「第一个启用供应商」
UPDATE `product` p
   SET p.`supplier_id` = (
         SELECT MIN(s.`supplier_id`)
           FROM `supplier` s
          WHERE s.`deleted` = 0
            AND s.`status` = 1
       )
 WHERE p.`supplier_id` IS NULL
   AND p.`deleted` = 0
   AND p.`status` = 1
   AND EXISTS (
         SELECT 1 FROM `purchase_demand` pd
          WHERE pd.`product_id` = p.`product_id`
       )
   AND EXISTS (
         SELECT 1 FROM `supplier` s2
          WHERE s2.`deleted` = 0
            AND s2.`status` = 1
       );

-- ---------------------------------------------------------------------
-- 【清理参考 SQL】本迁移只修正既有数据的配送商归属，无需清理。
-- ---------------------------------------------------------------------
