# 第三阶段｜真实 MySQL 业务闭环验证

## 改造后复验

以下原始报告保留改造前数据。改造后使用独立 MySQL 复测相同的合成数据，结论如下。

|场景|改造前|改造后|
|---|---|---|
|100 件分两次入一级库|医院自有，产生 1,000 元结算|寄售，结算 0 元|
|订单 10 元，验收前目录生效价 12 元|批次 10 元|订单保留 10 元，两批均按 12 元入库|
|签收 4 件，再次签收同一单并消耗 1 件|累计 1,000 元|仅一条 48 元，一级库余 96 件、二级库余 3 件|
|生产批号 A 余 5 件，B 余 15 件，每包 10 件|两包，其中一包混批|提示部分确认，只从 B 组 1 包，A、B 各余 5 件|

新增非期初收货采用寄售规则。批次货权记录来源，部分签收不改变整批来源，签收明细按库存事件区分。二级退回一级按库房和批次从最近签收记录开始冲销，原价不变，负数单待确认。已开票占用应付额度时需先处理发票。科室寄售散货先退一级再办理供应商退货。

部署需执行 [Flyway V142](../../backend/src/main/resources/db/migration/V142__department_return_credit.sql)。迁移保留原有批次及结算，历史提前结算需另行对账。历史来源不全的散货只允许在同一系统批次内组包。现场外部系统未联调。

## 改造前基线

基线 4d93535，MySQL Community Server 8.4.9，隔离端口 34317。采用合成数据、真实事务及真实 SQL。提交和回滚库迁移至 V141，定数包调价套件自行创建精简表。业务请求使用 Spring MockMvc、HTTP 测试客户端或服务调用。没有连接医院业务库或现场外部系统。

## 已有测试结果

|测试类|通过|跳过|验证内容|
|---|---:|---:|---|
|BusinessCommitSmokeTest|2|0|采购提交审批，期初收货、退库及供应商退货。新连接复查提交结果|
|BusinessRollbackSmokeTest|2|0|回滚后复查采购单、收货单、批次和退库单|
|PurchaseDemandOrderMysqlTest|4|0|按供应商拆单、并发审批防重、缺供应商回滚、旧数据迁移|
|ReceivingApprovalMysqlAcceptanceTest|5|0|7 件只入账一次，重复审批被拒，驳回不入库，审批权限及禁自审|
|DeliveryMysqlAcceptanceTest|38|2|拣货、签收、部分拒收、三级库、跨院区、计费、异常回滚和追溯|
|QuotaPackagePricingMysqlTest|15|0|重估、已生成结算的价格保护、并发、重复审批、失败回滚|
|合计|66|2|无失败或错误。跳过业务页面与打包、跨视口拣货签收两个浏览器用例，未启用对应开关|

[提交和回滚测试](../../backend/src/test/java/com/hospital/spd/supplychain/service/BusinessWriteScenarios.java#L65)中的采购与期初入库分别执行。期初 3 件，取消退库释放锁定，退一级库 1 件再退供应商，二级库剩 2 件、一级库 0 件，供应商退货流水 1 条。

[配送测试](../../backend/src/test/java/com/hospital/spd/supplychain/service/DeliveryMysqlAcceptanceTest.java#L329)中高值绑定后库存 2，重复计费回调后余 1，追溯出库事件 1 条。另一个配置为科室消耗结算的案例，签收 4 件后转 2 件，二、三级库各 2 件，结算 1 条。两项均按现有配置验收，无法替代本次会议要求的寄售场景。

## 追加实测一｜低值散货同一订单至消耗（决议 1、3、13、45）

**未通过。** 100 件按每件 10 元下单并审核。直接将测试目录单价改为 12 元以模拟新价生效，未调用调价审批流程。订单保留 10 元符合要求。非期初收货分 60、40 件审批，使用同一订单行。测试预置已批准的科室申领，再调用拣货、签收及消耗服务。以生产批号和批次 ID 复核实物及结算明细。

|操作后|一级库|二级库|实测累计结算明细|会议要求累计结算|
|---|---:|---:|---:|---:|
|首批 60 件入库|60|0|1 条，600 元|0 元|
|次批 40 件入库|100|0|2 条，1,000 元|0 元|
|二级库签收 4 件|96|4|2 条，1,000 元|48 元|
|二级库消耗 1 件|96|3|2 条，1,000 元|48 元|

- **数量正确。** 签收后总数 100，消耗后总数 99。签收与消耗没有追加结算。
- **寄售产权及结算时点错误。** 两批均写为 hospital_owned 和 purchase_in。签收前即生成结算明细，签收后较应结算金额多 952 元。差额仅反映测试明细，未实际开票、付款或记入医院财务账。
- **库存价格错误。** 目录已为 12 元，批次仍为 10 元。收齐时 100 件的批次计价合计少 200 元。该差异和结算差额不可相加。
- 复查[收货计价](../../backend/src/main/java/com/hospital/spd/supplychain/service/ReceivingOrderService.java#L690)、[产权及结算点](../../backend/src/main/java/com/hospital/spd/supplychain/service/ReceivingOrderService.java#L844)和[采购入库结算](../../backend/src/main/java/com/hospital/spd/supplychain/service/SettlementPointService.java#L47)。修复后同时核对按原订单留价、按有效价入库、按实签数量结算、消耗不重计。

## 追加实测二｜同品同供应商不同生产批号组包（决议 26）

**未通过。** 预置生产批号 A 共 5 件、B 共 15 件。每包 10 件，创建 2 包加工任务并确认，直接查 quota_package_label_source 与 inventory_batch 关联结果。

|标签|生产批号及来源数量|判断|
|---|---|---|
|1|A 取 5 件、B 取 5 件|混批，违反同生产批号规则|
|2|B 取 10 件|单包来源符合要求|

预期最多生成 1 包，全部来自 B，A、B 各余 5 件散货。实际两包均有落库来源。复查[建单数量计算](../../backend/src/main/java/com/hospital/spd/supplychain/service/PackingTaskService.java#L198)及[同包来源校验](../../backend/src/main/java/com/hospital/spd/supplychain/service/PackingTaskService.java#L864)，保留存量多来源包历史追溯。

## 执行记录与限制

- 首次执行因 JVM 临时目录权限失败。改用本轮隔离目录后完整重跑，仅统计重跑结果。已有用例与追加场景分开计数。
- 本机 output 下的 spd-closure-round2.ps1 执行六个测试类，spd-closure-chain.ps1 执行 ClosureChain.java 补测。运行记录分别位于 mobile-mysql-da114cf974f04493a14e7112cf6c581e/run.log 和 mobile-mysql-392824abbcf947f988cbee186f1a683e/probe.log。这些是本机验证产物，不属于应用发布内容。
- 三次运行使用独立数据目录，脚本退出时核对进程归属并关闭。复核端口 34317 已释放。原有 MySQL 服务未操作。
- 尚未验证真实调价审批到入库的联动、供应商平台已读、跨月财务冲销或全院区端到端流程。浏览器回归仍按[第三阶段记录](stage-3.md)单独处理。
