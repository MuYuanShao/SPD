# 本地采购 V130 与正式库定数包 V130 的兼容处理

本次合并保留 origin/main 的定数包 V130，采购部门字段由 V131 提供。原定数包验收报告中的 V131 指当时未入库的权限脚本，与本次采购 V131 无关。local 配置仍限制在 130，防止未批准升级。完整应用依赖两组字段，完成下列核查前勿用合并版连接业务库。

## 只读分流

按库记录 Flyway 的 version、script、checksum、success，核对实际表结构和备份来源。不能仅比较版本数字。

~~~sql
SELECT version, script, checksum, success FROM flyway_schema_history
WHERE version IN ('129','130','131') ORDER BY installed_rank;
SHOW CREATE TABLE purchase_order;
SHOW CREATE TABLE spd_delivery_package_binding;
SHOW CREATE TABLE quota_package_event;
~~~

- 正式路径已有 V130__quota_active_binding_and_event_operator.sql 时，在隔离副本验证 Flyway validate 及升级到 131。核对订单部门回填、未归属订单清单、审批权限和退回复拣。
- 本地已有 V130__purchase_order_dept.sql 时，禁止直接启动合并版或执行 repair。建议停写备份并验证可恢复后，在独立新库用原 V129 备份重建基线，按 V130、V131 顺序迁移，再按稳定主键同步备份以来的业务差异，包括删除、部门字段和审计事件。若没有可靠的历史备份或差异记录，改用空库迁移至 V131 后导入当前业务数据的独立副本，排除原 Flyway 历史与生成列，逐表审查初始数据冲突、外键、触发器和自增值。不得覆盖原库。任一条件不明即暂停切换。
- 版本不符、执行失败或结构与记录不一致时，单独调查，不自动修复。核对是否已有其他 V131 版本进入发布流程。

## 切换条件

上述数据库操作均需单独批准。切换前比较原库与副本的逐表行数及关键字段、库存分仓分批余额、待结算金额、订单部门、有效绑定唯一性及历史追溯。核验退回后再拣、部分签收、订单审批和已收货作废保护。验证通过后才可在获批环境显式设置 SPRING_FLYWAY_TARGET=131 并切换连接。保留原库与原版应用，开放写入前失败则切回；产生新写入后先停写、对账并处理差异，禁止直接回切。
