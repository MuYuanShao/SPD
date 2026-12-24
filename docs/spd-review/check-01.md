# 决议 1—40 后端静态核查

S、M、Q 分别对应 `backend/src/main/java/com/hospital/spd/` 下的 `supplychain/service/`、`masterdata/service/`、`specialty/service/`。T 对应 `backend/src/test/java/com/hospital/spd/supplychain/service/`。迁移位于 `backend/src/main/resources/db/migration/`。部分表示已有相关路径，未验证完整覆盖。未见证据仅限所列检索范围。未执行交易或测试。

|编号|业务要求|状态|具体源码文件及行号或检索范围|差距或验收动作|
|---|---|---|---|---|
|1|寄售库存按实际业务触发结算，未触发前保留供应商归属。|冲突|S/ReceivingOrderService.java:844–872|入库写入医院产权，寄售应保留供应商归属。|
|2|高值由收费属性决定计费或非收费消耗。低值按定数包或散货区分，锁价以10、18为准。|部分|S/ReceivingOrderService.java:864–872、S/SettlementPointService.java:69–107|现按目录与批次模式判断，需验证高值收费分流和同编码两种包装。|
|3|低值散货二级库签收触发结算，保留实物库存，后续消耗只扣库存。|冲突|S/ReceivingOrderService.java:527、864–872、S/SettlementPointService.java:47–58|普通散货存在采购入库即结算路径，应移至二级实签，后续消耗防重。|
|4|供应商申报、院内新增、Excel导入、外部同步均进待审核目录。供应商独立平台维护资质、申报、接单、配送、查结算。|部分|M/ProductApprovalService.java:619、800|可提交和重提，核验四个来源均进入审批及供应商独立操作权限。|
|5|医院建档或供应商自注册，统一社会信用代码查重，可配置审批。企业资质过期预警且禁新增采购。|部分|M/SupplierService.java:80–131|有信用代码校验，核验自注册审批与过期禁采。|
|6|一品一供。同产品不同供应商分别编码，采购员手选。计划与直接采购见35。|部分|S/PurchaseOrderService.java:531–557、627|可按供应商选品，需验证不同供应商分码且人工指定。|
|7|系统流水号兼容导入外部编码。同供应商调价沿用原编码。|部分|M/ProductApprovalService.java:1679–1686、S/BatchPriceAdjustmentService.java:101–144|有编码生成与批次调价，验证外部编码导入及调价编码不变。|
|8|名称、规格、型号、厂家、注册证号、供应商联合查重。人工停采立即生效，余货可流转。清零自动停用前检查停采前5个工作日的在途，并拦截更早未完及当天停采前已下达的在途订单。|部分|M/CatalogDuplicateGuard.java:13、56、Java主源码检索“停采、停购”|规格型号合并，需验证六字段区分及停采后余货流转、在途拦截。|
|9|独立调价单支持批量、导入、预览、审核、生效时间和差额记录。未触发结算的寄售存货随调价重估。|部分|S/BatchPriceAdjustmentService.java:70、101–144|有批次审核及价格变更，需验证导入预览、定时生效及全部未触发库存重估。|
|10|触发结算时锁价，待结算也不再调价。厂家全院共享，注册证独立建档，一证多品多供，换证沿用原编码，注册证过期预警。|部分|S/SettlementPointService.java:69–80、M/ProductApprovalService.java:143|核验待结算锁价、跨供应商共证、换证及过期仅预警。|
|11|共享档案精确匹配，厂家、证件、产品可分别或合并申报。医院勾选换证范围。双方可申请调价，供应商使用独立前端和授权接口。|部分|M/ProductApprovalService.java:475、489|已见模糊查询，需单验精确关联、选择换证、双端调价申请和授权隔离。|
|12|供应商修正生成院内审批待办。双方独立保留申报与正式单价、注册证。调价须已读，不以已读决定生效。|部分|M/ProductApprovalService.java:800、1331–1344|有变更重提，核验审批待办、双值保留及已读不阻断生效。|
|13|已下达订单保留原单价，包括未配送和在途订单。原始订单单价与当前执行单价分开记录，入库后按最新寄售库存价格管理。|冲突|S/ReceivingOrderService.java:690–698、737–745、856|有订单行时沿用预估价写入库存，验证下单后调价，原单不变、库存取新价。|
|14|同机构跨院区同耗材统一采购价。结算支持按院区拆分或合并，明细不可重复占用。|部分|S/OperationalSettlementModule.java:52、S/SettlementPointService.java:121–138|有结算确认与补生成，需校验跨院同价和分合并发防重。|
|15|结算归属可按采购院区、原始入库院区或触发院区配置，与统计范围、消耗归属分开。|未见证据|S/OperationalSettlementModule.java检索campus|通过跨院调拨验证三种结算归属与实际消耗科室独立。|
|16|公共二级库可下设多个三级库，出库指定目标，分别统计本级及下属库存。|部分|Q/QuotaPackageTraceFlowService.java:314–319|多目标需指定三级库，核验公共二级库分层统计。|
|17|有下级库时禁止在二级库就地拆包。选择三级库扫码拆包，原子完成调拨与自动签收。|部分|Q/QuotaPackageTraceFlowService.java:156、265、314–319|有解包转入三级库路径，核验禁止就地拆包及失败整笔回滚。|
|18|定数包拆包即整包结算。仅不收费耗材可入库即消耗，二三级库均支持独立配置。|部分|Q/QuotaPackageTraceFlowService.java:265、S/OperationalConsumptionModule.java:144、155|验证整包仅触发一次结算，二三级独立开关仅对不收费品生效。|
|19|门诊默认签收即消耗，住院默认PDA等扫码消耗。中转物资不得提前消耗。|部分|S/OperationalDeliveryModule.java:640、Q/HighValueTraceFlowService.java:239–240|可签收与调拨，核验门诊、住院及中转三种场景。|
|20|科室类型字典可维护。库房可覆盖消耗默认值，按实际接收科室判断。|未见证据|Java主源码检索“入库即消耗、签收即消耗”|核验科室类型字典、库房覆盖及共库不同接收科室。|
|21|常规申领仅见本科室目录。临时目录外申请从院内可选范围排除本科室目录，审批后一次配送，缺口可调拨或转采购，不自动准入科室。|部分|S/OperationalRequisitionModule.java:404|常规入口拒绝目录外耗材，需验证独立一次性审批及配送后目录不变。|
|22|超量或超额可配置不限、预警、强制拦截或额外审批。|未见证据|Java主源码检索“超额审批、限额”|按数量和金额分别验证四种控制策略。|
|23|采购价格按最小计量单位维护。|部分|S/PurchaseOrderService.java:348–350、531、553|有单位与单价，验证包装换算后仍按最小单位计价。|
|24|多级原厂包装与定数包分开，支持多条码、包装换算、非整包配置、科室差异及历史版本。单价6位，金额2位。|部分|S/PurchaseOrderService.java:348–350、迁移V74__version_quota_package_templates.sql|有模板版本和金额舍入，验证多级包装、多码、历史版本及六位单价。|
|25|一级库统一加工。任务来源修订为手工、申领缺口、库存预警，不按固定周期无条件制包。|部分|S/PackingTaskService.java:198–241|有创建任务逻辑，核验一级库权限和两类自动来源。|
|26|单品同编码同生产批号，一包一码，禁止跨供应商及跨生产批号凑包。|冲突|S/PackingTaskService.java:864、919–940、T/PackingTaskServiceTest.java:233–254|测试允许两个库存批次拼包，需按实际生产批号验证隔离及一码唯一。|
|27|自动任务查库存但不预占，缺料仍可建，按批分配可分次。一级库成品安全量与科室分设，每日02—03时检查，未配置跳过。|部分|S/PackingTaskService.java:198–241、S/SafetyStockService.java:126|当前手工建单要求够一包且预占，不能据此判断自动任务行为，需为自动任务支持缺料、分配时预占及凌晨独立检查。|
|28|已拆包散货退回一级库按实际合格数量冲销。|部分|S/StockReturnService.java:202–203、242–251|有退库及抵扣逻辑，核验散货以实际合格数冲销。|
|29|自动消耗后可直接从原记录发起退回，校验累计可退数量。|部分|S/OperationalConsumptionModule.java:191、229、247–256|已见反消耗限制，需验证原记录多次部分退回及累计上限。|
|30|三级库必须经二级库逐级退回。|部分|S/StockReturnService.java:202–203、Q/HighValueTraceFlowService.java:339|退一级入口限制来源，核验三级退二级及禁止跨级退。|
|31|三级退二级冲销已发生的科室消耗，保留结算属性。二级退一级冲销原结算并恢复寄售。|部分|S/StockReturnService.java:413、426–440、S/OperationalConsumptionModule.java:247–252|验证三级退回保留结算，二级退回冲销并恢复供应商产权。|
|32|整包保留码，散货重组新码。原价冲销、现价恢复库存。退回审批及加工复核可配，损耗审批，补打留痕。|部分|S/StockReturnService.java:617、S/PackingTaskService.java:485|有追溯关联与打印，核验保码换码、双价格、审批及补打记录。|
|33|内部计费可独立运行或推送HIS成功后确认，防重复。接口实施见116。|部分|S/OperationalHighValueModule.java:107–110、174–188、223|有计费回传防重，核验独立计费和成功后确认。对接方式留现场。|
|34|有效HIS退费自动恢复库存并按原结算来源处理，重复回传不得再恢复。实物已使用的风险见待决项。|未见证据|S/OperationalHighValueModule.java:110、Java主源码检索“退费、refund”|正向入口拒绝负数，需验证独立退费处理和重复回传防重。|
|35|采购需求池即计划管理入口。手工、库存预警、申领缺口、目录外、加工缺料、紧急需求六来源。计划无须选供应商，直接订单必须指定。|部分|S/PurchaseOrderService.java:229–234、366–474、627|有直接订单和需求创建，核验六来源、计划免选供应商与直接下单必选。|
|36|明细池勾选形成审批单，保留需求来源。|部分|S/PurchaseOrderService.java:299、431、S/PurchaseFlowRules.java:33–34|有需求来源及审批动作，核验勾选多明细成单仍保留来源。|
|37|一级库采购库存预警每日04—05时检查，未配置不参与。|未见证据|Java主源码检索@Scheduled、S/PurchaseOrderService.java:706|补货分析不能证明定时生成，验证04—05时执行及未配置跳过。|
|38|需求去重汇总后人工确认，审批后人工转单，按供应商及收货仓拆分，可分批或合并。增量重新审批，整包可向上取整。|部分|S/PurchaseOrderService.java:499–557、S/PurchaseFlowRules.java:33–34|已有按供应商拆分，核验仓库拆分、去重、分批合并、增量重审和取整。|
|39|缺货可等待、关闭或回池另选替代编码重新采购。|部分|S/PurchaseFlowRules.java:21–25、Java主源码检索“缺货反馈”|有关闭动作，需核验缺货等待、回池和替代编码重采。|
|40|人工下达、供应商逐行接单、分批供货、同仓合并配送、缺货待办、催单和关闭。未接单可撤回，已接单变更重新确认。|部分|S/PurchaseFlowRules.java:21–25、S/PurchaseFulfillmentService.java:22、57|有下达关闭与履约数量，核验逐行接单、合并配送、催单、撤回与变更重确认。|
