# 决议 41—76 后端静态核查

J 对应 `backend/src/main/java/com/hospital/spd/`，S 对应其下的 `supplychain/service/`，T 对应 `backend/src/test/java/com/hospital/spd/supplychain/service/`。部分表示有相关实现，仍需核验所列场景。未见证据仅限所列检索范围。本表未执行交易或测试。

|编号|业务要求|状态|具体源码文件及行号或检索范围|差距或验收动作|
|---|---|---|---|---|
|41|紧急无单配送须经医院前置审批。|未见证据|J 检索“紧急配送”，S/ReceivingOrderService.java:398、457、490–494|常规路径核对订单及供应商。验证无单申请审批前不可发货，通过后可配送。|
|42|多批次、手工扫码及 Excel、双端 UDI、一单一码、效期控制与紧急补单。|部分|S/ReceivingOrderService.java:490–494、794|已有订单数量校验。验证各端批次录入、过期拒收及近效配置，紧急送10收8仅补单8，重试不重复。|
|43|统一配送单与原始随货单并存，保留三种金额。|部分|S/ReceivingOrderService.java:738|核对单价之外的原始、发货、入库金额，部分拒收后可回查两张原单。|
|44|本地异步 OCR、双端核对、原件归档、确认导入及映射。|未见证据|J、frontend/src 检索 OCR、ocr_、OCR识别|用拍照、图片和多页 PDF 分别验证，人工确认前不写入业务单。|
|45|按仓配置验收入库、分次拒收和高值追溯，寄售入库不结算。|冲突|S/ReceivingOrderService.java:468、527、844–872，S/SettlementPointService.java:47–58|存在医院产权及采购入库结算路径。两种验收模式均需保证寄售零结算并保留差异及逐件记录。|
|46|按仓配置即时上架、延后上架或无货位。|部分|S/UdiTraceabilityService.java:148|上架事件标签不足以证明策略生效，分别验证三仓入库后的货位和待上架状态。|
|47|拒收分流、三区管理、推荐货位、分批上架、移位及待上架拣货授权。|部分|S/ReceivingOrderService.java:468，S/OperationalRiskModule.java:93–99|有拒收原因和隔离。验证补送、关闭、回池、待处理及货位流转，普通人员不得拣待上架货。|
|48|低值按批号、定数包或单件追溯。|部分|J/masterdata/service/ProductTraceabilityPolicy.java:14、43–47，S/InventoryService.java:66、195、305|有库存分类，分别用低值三种身份从收货追至消耗并反查批号。|
|49|全院唯一码、多码关联、审批修正及组拆包父子码。|部分|S/OperationalDeliveryModule.java:103、685，S/PackingTaskService.java:932|已有稳定追溯引用和批次来源。验证跨院区重码拒绝、改码审批和拆包后父子关系可查。|
|50|可配出库策略，默认近效期优先，同效期先进先出，明确扫码优先。|部分|S/InventoryMovementService.java:89、224、329，S/OperationalDeliveryModule.java:277|有效期与批次排序。用批次编号与入库顺序相反的库存核验，再指定扫码远效期可用件。|
|51|全院及局部冻结，账面不变且重叠占用去重。|部分|S/OperationalRiskModule.java:59、93–99、462|可隔离库房批次。先冻结10件中的3件再全冻，账面10可用0，解除全冻后可用7。|
|52|质量冻结不可紧急绕过，管理冻结须审批解除。|部分|S/OperationalRiskModule.java:93–99、263–280|有隔离状态，分别验证紧急出库阻断和管理解冻审批前后可用量。|
|53|明盘、盲盘及账面数量防泄露。|部分|S/InventoryService.java:511、654、736，类内检索 blind、盲盘|核对盲盘人的列表、详情响应及导出均不含账面量，明盘可查。|
|54|盘亏按责任和原因配置结算并防重。|部分|S/SettlementPointService.java:258–273，S/InventoryInstanceLossService.java:48、75、120|有既有结算明细判断，补验不同责任及原因组合，同一已结算实例不得新增结算。|
|55|盘盈纠错、未知来源隔离、三种盘点锁及审批。|部分|S/InventoryService.java:829、848、906、938–950|有审批及来源批次校验。验证未知来源隔离待查、全锁与局部锁边界、动态盘点期间流水对账。|
|56|同级科室支持调拨及借调。|未见证据|J 检索“借调”，S/OperationalShortageModule.java:149，S/ReceivingOrderService.java:751|仓库转移不能证明同级借调，分别验证同级两科室的调拨单和借调记录。|
|57|借调按使用归属结算，已结算保留原成本，仅提示归还。|未见证据|J 检索“借调”，S/ReceivingOrderService.java:751|甲借乙已结算和未结算各1件，乙使用后仅未结算件新增乙成本，未归还不阻断业务。|
|58|混合库存按扫码、效期、同批结算属性和入库顺序选取。|部分|S/InventoryMovementService.java:89、224、329，T/InventoryMovementServiceTest.java:62、99|同批较晚入库的已结算散货应先出，指定扫码时按可用扫码件出库。|
|59|过期未结算寄售由供应商承担，退货不结算。|部分|S/InventoryMovementService.java:394–395，S/StockReturnService.java:112–121|存在退货效期例外。核验过期件可选、普通出库受阻、实物退回后无新增应付。|
|60|滞销再采购按等级与范围提醒、限制或审批。|未见证据|J 检索“滞销”|同一滞销耗材分别从需求池和直接订单发起，核对三种策略及范围外正常采购。|
|61|已结算散货经多次有效提醒仍过期，由医院承担并报损。|部分|T/InventoryMovementServiceTest.java:45，S/InventoryInstanceLossService.java:48、75|过期报损需关联提醒送达记录，原结算金额不变且无新增结算。|
|62|任务失败原因、时间、权限和指定人员提醒。|部分|J/system/service/DailyInventorySummaryJob.java:23、J/system/service/DailyQuotaStatisticsJob.java:30|调度入口已存在，模拟失败，核验授权人员可见报错及时间，指定人员收到提醒。|
|63|任务、独立健康监控及消息记录三个中心，支持补偿、升级、恢复和审计。|未见证据|J/system/service/DailyInventorySummaryJob.java:23、J/system/service/DailyQuotaStatisticsJob.java:30|仅凭任务入口无法确认独立监控，模拟调度停摆后核验告警、升级、补跑防重及恢复通知。|
|64|调拨、效期、滞销和报损联查，提醒故障先报损调查。|部分|S/InventoryInstanceLossService.java:48、75，T/InventoryMovementServiceTest.java:45|对照61，模拟提醒失败，报损可继续，保留调查依据且不自动归责科室。|
|65|按科室、仓库、耗材配置补货及确认方式。|部分|S/SafetyStockService.java:126，S/DepartmentRequisitionSmartService.java:48、81、226–227|有科室、产品和模板上下限，核验同科两库同品不同补货和确认配置。|
|66|入库即耗仅可人工或定期定量补货。|未见证据|S/OperationalShortageModule.java:42、113、149–152|验证该模式不能配置消耗触发补货，连续签收不循环产生任务。|
|67|申领和独立补货任务统一拣配并保留来源。|部分|S/OperationalShortageModule.java:149–152，S/OperationalDeliveryModule.java:324|验证两类同品任务合并拣货后可逐行反查原单和数量。|
|68|实际扫码占用，取消未发出拣货释放，签收转移。|部分|S/OperationalDeliveryModule.java:103、141、197、252、308、925–928|存在确认时锁定和签收转移路径。验扫码前零占用、扫码即占用、取消释放及重复签收不重复转移。|
|69|超时仅提醒，核实实物后人工释放。|部分|S/OperationalDeliveryModule.java:758|退回核实不足以证明超时策略。超时后拣货员与负责人收到提醒，人工核实前占用保持。|
|70|科室库房目录补货、按单及汇总波次协作、扣除在途、历史优先。|部分|S/DepartmentRequisitionSmartService.java:226，S/OperationalDeliveryModule.java:324，T/ReplenishmentSuggestionCalculatorTest.java:13、36|核验申领首页历史列表，需10未完成4仅补6，三种拣货方式多人操作不重复。|
|71|可配单方签收、双人交接和电子签名。|部分|J/mobile/MobileSigningService.java:45、56、76、94|存在扫码校验及提交，逐模式核验单方、双人及签名凭证要求。|
|72|超时不自动签收，代签需授权并记录实际人员。|部分|J/mobile/MobileSigningService.java:76、94，S/OperationalDeliveryModule.java:625|超时仍待签，未授权代签失败，授权后可查实际人员及交接记录。|
|73|配送路线、箱码、部分签收、拒收分流与回收核实。|部分|S/OperationalDeliveryModule.java:758、1067、1141|按路线扫箱，10件签8拒2，核实退回前保留拒收占用，验证补送与关闭。|
|74|区分患者所属、开单、执行、使用科室及扣减仓库。|部分|S/OperationalHighValueModule.java:59–68、113–128|有科室及患者字段。四科不同且共用仓时核验四个归属分别可查，扣减指定库。|
|75|按场景配置成本归属，已触发结算的调拨不重复核算。|部分|S/OperationalHighValueModule.java:59–68，S/SettlementPointService.java:258–273|盘亏防重不能证明调拨防重。核验两种归属配置及已结算跨科转移后全院总成本不变。|
|76|多入口识别患者、双向扫码、计费暂存、异常补采及防重。|部分|S/OperationalHighValueModule.java:74、83、113–128，T/OperationalHighValueMysqlConcurrencyTest.java:598|两种扫码顺序分别暂存，异常进入待办，补采与重复提交合计只扣一次。现场接口方式遵循116。|
