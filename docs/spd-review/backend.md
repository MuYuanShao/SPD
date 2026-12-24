# 后端差距核查｜库存、定数包、消耗与结算

本表依据仓库源码、迁移与测试断言静态核查。冲突表示存在与决议相反的执行路径，部分表示有相关能力但不能证明完整覆盖。没有检查现场数据库或执行交易。P0、P1 为建议优先级。

行号相对于仓库中的以下目录。S 为 `backend/src/main/java/com/hospital/spd/supplychain/service/`，T 为 `backend/src/test/java/com/hospital/spd/supplychain/service/`，M 为 `backend/src/main/resources/db/migration/`。

|优先级与决议|状态及证据|差距与验收重点|
|---|---|---|
|P0 寄售产权及入库（01、02、45）|冲突。S/ReceivingOrderService.java:844–857 写入 hospital_owned，864–872 对非高值、非定数管理产品返回 purchase_in。527 调用入库结算，S/SettlementPointService.java:47–58 选取入库结算批次。|会提前产生结算。以寄售散货入一级库验证结算为零，二级库仅按实签数量锁价，重复签收不重复结算。上线前逐批核对存量产权和已结算记录，避免历史再次入账。|
|P0 单品同批组包（26、27）|冲突。S/PackingTaskService.java:198–203 按总量取整，864 以供应商、产权及结算模式核对，919–940 可拼接多个来源。T/PackingTaskServiceTest.java:233–254 明确预期批次 200 与 201 各出 5 件组成首包。|按生产批号验证，不能仅检查供应商。不同生产批号分别 5、15 件，每包 10 件只能产一包，余量分别为 5 件。核对系统批次与生产批号的区别。|
|P0 按实际包装触发结算（18、58）|部分。S/ReceivingOrderService.java:864–872 按目录预定结算模式，S/SettlementPointService.java:69–80、91–107 按批次模式处理消耗和计费。|同一低值编码拆成散货和整包两路，签收只结散货，拆包再结整包，之后消耗不再结算。需追溯具体来源数量，不能由批次模式单独判定。|
|P0 退回、冲销及调差（31、79、86）|部分。S/OperationalConsumptionModule.java:247–252 拦截已确认或关联发票的直接反消耗，302 调用待确认明细移除逻辑。M/V134__finance_returns_and_instance_losses.sql:55–62 的负数约束仅放行 supplier_return_credit，按四位金额校验。|禁止将直接反消耗当成正式冲销。核查其他调差载体，覆盖原价冲销、单价六位与单据金额两位的舍入、审批前后及跨期防重。三级退二级仅冲消耗，二级退一级才冲结算。|
|P1 打包任务及散货预占（27）|冲突。S/PackingTaskService.java:198–241 不足一包禁止创建，创建时即预占。T/PackingTaskServiceTest.java:99 对此已有断言。|自动需求须允许零散货建单，分配时才预占。验证多个来源同一缺口不重复生成，支持分次分配。|
|P1 库存扣减顺序（50、58）|部分。S/InventoryMovementService.java:89、224、329 及 S/OperationalDeliveryModule.java:277 可见效期及批次排序。|验证同批同效期中已触发结算 50、未触发 100，普通散货用 60 时仅 10 新增结算，指定码须按码归属。|
|已有基础 库存非负与不可变流水|M/V70__core_inventory_integrity_constraints.sql:56–58 限制数量非负，M/V77__immutable_inventory_ledger.sql:112–136 对事件及追溯关联设置更新、删除保护。|保留约束，新增业务也必须写事件。约束存在不代表所有并发场景已经通过。|

## 联合验收顺序

先核对产权、批次身份及结算来源，再验证打包、签收、拆包和逐级退回，最后对账。测试断言若与决议相悖，应在获准实施时同步修订。涉及结构调整使用新增 Flyway 迁移，历史账务修正须另行审批。本次未修改应用、数据库或测试。
