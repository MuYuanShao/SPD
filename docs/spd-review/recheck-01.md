# 1—40 项中部分支持及未见证据条目的二次复核

本轮仅阅读源码和测试断言，未执行测试。静态支持只表示存在关联路径，末列列出未覆盖的验收条件。S 为 `backend/src/main/java/com/hospital/spd/supplychain/service`，主源码从 `backend/src/main/java/com/hospital/spd/` 起算。其余路径从 `backend/src/test/java/com/hospital/spd/` 起算，T 为其下 `supplychain/service`。D、I、P 分别对应 `T/DeliveryMysqlAcceptanceTest.java`、`T/InventoryAuditMysqlTest.java`、`masterdata/service/ProductApprovalServiceTest.java`。

|编号|复核状态|新增代码或测试证据含行号|剩余验收点|
|---|---|---|---|
|2|静态支持|D:751、I:271|签收结算和计费回传各有断言，需补不收费高值及同编码两路。|
|4|静态支持|P:647、1035、integration/McpReceiveServiceTest.java:48|核验导入、自建、申报、同步四入口审批及独立平台业务。|
|5|静态支持|masterdata/service/SupplierServiceTest.java:157、licenses/LicenseEligibilityServiceTest.java:13|信用代码长度与准入校验已有，需验证自注册、过期禁采及配置。|
|6|静态支持|T/PurchaseDemandOrderMysqlTest.java:59、68|核验相同产品不同供应商分码与人工选择。|
|7|静态支持|P:697、728、756、1080|核验外部批量编码冲突与调价编码不变。|
|8|静态支持|P:792、814、1110|有重复目录及停用测试，需区分停采、停用和余货流转。|
|9|静态支持|T/BatchPriceAdjustmentServiceTest.java:23、46、D:723|核验批量导入、预览、生效时间、锁价范围和差额。|
|10|静态支持|licenses/LicenseEligibilityServiceTest.java:30、D:723|候选注册证过期被拦截，需区分新准入与存量预警，验证一证多供及待结算锁价。|
|11|静态支持|P:964、1080、integration/McpReceiveServiceTest.java:129|核验精确关联、组合申报、选择范围换证和双端授权。|
|12|静态支持|P:380、606、1177|核验修正待办、双值留存、已读记录和未读生效。|
|14|发现差距|S/SettlementPointService.java:342–349、408|分组键仅有供应商及期间，缺少按院区选择拆分，需验证跨院同价和防重。|
|15|仍未定位|S/SettlementPointService.java:75–89、344、408|原签收库可追溯，未定位三种结算归属切换。|
|16|静态支持|I:299–309、D:698–710|核验多个三级库选定目标及上下级分开统计。|
|17|静态支持|D:698–710、T/MobileMysqlAcceptanceTest.java:306|核验多目标禁止本地拆包和转入签收异常回滚。|
|18|静态支持|D:698–710、T/MobileMysqlAcceptanceTest.java:306|核验整包一次结算、二三级独立开关和收费品排除。|
|19|静态支持|I:206、271、299–309|核验门诊、住院及中转物资签收后不同消耗时点。|
|20|仍未定位|I:299–309、S/SettlementPointService.java:85–89|可识别库类型，未定位接收科室优先及库房覆盖策略。|
|21|静态支持|T/OperationalRequisitionModuleTest.java:115、210|核验独立目录外审批、缺口及一次性配送。|
|22|仍未定位|T/OperationalRequisitionModuleTest.java:58、136、150|数量合法性校验已有，未定位四档超限规则。|
|23|静态支持|T/PurchaseOrderServiceTest.java:292、303、integration/McpSupplyReceiverTest.java:159|核验大包装下单时最小单位与单价换算。|
|24|静态支持|P:73、82、T/OperationalRequisitionModuleTest.java:173|包装数量和模板快照有断言，需验证多码、历史版本、非整包及精度。|
|25|静态支持|T/PackingTaskServiceTest.java:99、134|手工建单与部分确认有断言，核验申领缺口和库存预警来源。|
|27|静态支持|T/PackingTaskServiceTest.java:99、152、252、270|手工预占与验收单分配有断言，需单验缺料自动建单不预占及凌晨检查。|
|28|静态支持|S/StockReturnService.java:491–546、D:723|新签收散货有退回冲销路径，需补拆包来源及合格数量分摊。|
|29|静态支持|S/OperationalConsumptionModule.java:357–387|反消耗按单改变状态，需验证原记录多次部分退回及上限。|
|30|静态支持|S/StockReturnService.java:667–689、I:328|禁止三级直退一级，需验证三级退二级独立入口和全流程。|
|31|静态支持|S/StockReturnService.java:491–566、D:723|二退一有原价冲销路径，核验三退二保留结算及跨期部分多次退回。|
|32|静态支持|I:372、D:723、888|核验完整包保码、散货重组新码、损耗审批和补打记录。|
|33|静态支持|T/OperationalHighValueModuleTest.java:124、151、168、D:131|核验独立计费、推送后确认和失败不扣库存，现场接口待定。|
|34|仍未定位|T/OperationalHighValueModuleTest.java:151、168、D:131|已见正向幂等与冲突处理，未定位退费自动恢复和二次回传防重。|
|35|静态支持|T/PurchaseOrderServiceTest.java:292、400、T/PurchaseDemandOrderMysqlTest.java:68|核验六种来源和计划不选供应商，直接订单必选。|
|36|静态支持|T/PurchaseDemandPaginationTest.java:27、T/PurchaseFlowCommandRunnerTest.java:100|核验跨需求勾选明细及保留各来源。|
|37|仍未定位|主源码system/service/DailyInventorySummaryJob.java:23、system/service/DailyQuotaStatisticsJob.java:30|两项为统计任务，未定位04—05时采购预警和未配置跳过。|
|38|发现差距|T/PurchaseDemandOrderMysqlTest.java:59、68、76|测试预期终审自动拆单，与审批后人工转单冲突，另验分仓、合并和增量重审。|
|39|静态支持|T/PurchaseFlowRulesTest.java:23、T/PurchaseFlowCommandRunnerTest.java:137–167|核验缺货等待、关闭、回池换码。|
|40|静态支持|T/PurchaseOrderServiceTest.java:467、T/PurchaseFlowRulesTest.java:52、I:540|核验逐行接单、分批合并配送、催单、撤回和变更重确认。|
