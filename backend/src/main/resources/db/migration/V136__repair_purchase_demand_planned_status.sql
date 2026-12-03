-- =====================================================================
-- 修复「需求转计划」报数据库异常的数据不一致
-- ---------------------------------------------------------------------
-- 【现象】
--   「采购需求池」勾选已审核需求点击「需求转计划」→ 接口 500
--   「数据库操作异常，请稍后重试」，日志为：
--     Duplicate entry '900002' for key 'purchase_plan_item.uk_plan_item_demand'
--
-- 【根因】
--   1) 历史/种子数据里，部分需求已经被写进 purchase_plan_demand /
--      purchase_plan_item（说明已经转过计划），但 purchase_demand.demand_status
--      仍停留在 'approved'（或更早的 'submitted'），没有回写成 'planned'；
--   2) MixedPurchasePlanService.create() 过去只用
--      `demand_status='approved'` 过滤候选需求，没有排除「已被计划占用」的需求；
--   3) 于是这些需求再次进入 INSERT purchase_plan_item(... demand_id ...)，
--      撞上唯一键 purchase_plan_item.uk_plan_item_demand(demand_id)，
--      抛出 DuplicateKeyException → 被全局异常处理器翻译成 500 数据库异常。
--
-- 【修复】
--   A) 数据修复（本迁移）：把「已经被采购计划占用」的需求状态统一回写为 'planned'，
--      与 MixedPurchasePlanService.create() 转计划成功后的状态保持一致；
--   B) 代码修复（MixedPurchasePlanService）：候选需求查询追加
--      NOT EXISTS(purchase_plan_demand) / NOT EXISTS(purchase_plan_item)，
--      并对唯一键冲突做可读的业务提示兜底。
--
-- 【幂等性】
--   只影响 demand_status <> 'planned' 的行；重复执行结果一致。
-- =====================================================================

UPDATE `purchase_demand` pd
   SET pd.`demand_status` = 'planned'
 WHERE pd.`demand_status` <> 'planned'
   AND (
        EXISTS (SELECT 1 FROM `purchase_plan_demand` pdd WHERE pdd.`demand_id` = pd.`demand_id`)
     OR EXISTS (SELECT 1 FROM `purchase_plan_item`   ppi WHERE ppi.`demand_id` = pd.`demand_id`)
   );

-- ---------------------------------------------------------------------
-- 【清理参考 SQL】本迁移不新增数据，无需清理。
-- ---------------------------------------------------------------------
