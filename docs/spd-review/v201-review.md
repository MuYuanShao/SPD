# V201 会议决议逐项核查

核查基线为唯一主控分支 `20261224` 的 `2447dc9`，另计本次打印修复。`main` 的 `48ba34f` 仅作历史对照。按[会议决议](decisions.md)和后续修订核查，独立供应商平台联调暂缓，召回排除患者关联。每条只计一次。

|阶段|完成|部分|未完成|冲突|暂缓|
|---|---:|---:|---:|---:|---:|
|修复前|69|43|2|1|1|
|打印修复后|69|44|2|0|1|

完成指院内主要路径有实现和测试或验收记录。部分包括已确认的子功能缺口和证据不足，末列列明区别。未完成指未找到核心流程。冲突指现有行为明确违背决议。暂缓按现场约定处理。计数是核查分类，不能等同于生产验收率。

## 验收前优先处理

1. 库存放行及追溯风险最高。89 缺供应商预防冻结和误报审批，须区分其他冻结。48、49 缺散货直接赋码及高值纠错，须明确已使用、已计费和占用中的处理范围。
2. 资金和成本。9、12 需补调价批量预览、排期和已读证据。74、75 低值科室及成本口径待明确。79、83 需核实财务独立冲销和供应商开票边界。
3. 权限及恢复。106、111、112 需核实撤权交接、敏感日志及独立生产授权，不以模拟身份代替正式审批。
4. 对照下表逐项补验或修复，未确认的规则不得直接改变存量业务数据。无需向 `main` 合并。

## 本轮验证

- JDK 17、Maven Wrapper。定向单测 131 例及 StocktakingScannerTest 3 例通过。
- 隔离 MySQL 共 103 例通过，另有 DeliveryMysqlAcceptanceTest 两项可选 UI 场景未启用。第一次临时目录权限及 Mockito 加载失败，改用工作区临时目录并预载 Byte Buddy。重跑 99 例中 90 通过、2 跳过、7 例迁移环境错误。同期服务启动期间 Flyway 扫描到的迁移数不稳定。单独复测 7 例并增加财务及冻结 6 例，全部通过。未修改历史迁移。
- 通过项目隔离脚本运行盘点浏览器测试，4 例通过。常规业务冒烟首次启动服务失败，改用隔离账号和服务复测，58 例通过，3 例跳过（外部 AI 服务和两例需要特定验收数据的参数审批、机构结算）。
- 前端构建通过，保留分块警告。quota-regression.spec.ts 4 例通过（3 例打印、1 例汇总下钻）。独立复核未发现新增重复登记或自动回退。两台工作站仍可能在服务端登记前分别出纸，次数校验只能阻止重复登记。未接物理打印机、真实医院外部平台，未执行生产恢复。
- 下表引用既有测试和历史记录，不表示每一条均在本轮独立执行。历史依据见 [V201 验收](v201-acceptance.md)、[V200 专项](v200-operations.md)、[寄售验证](mysql-closure.md)。


## 决议 1–40

|编号|会议要求|状态|证据与待办|
|---:|---|---|---|
|1|寄售库存按实际业务触发结算，未触发前保留供应商归属。|完成|ReceivingOrderService 保留寄售归属，DeliveryMysqlAcceptanceTest 验证实签后结算一次。|
|2|高值由收费属性决定计费或非收费消耗。低值按定数包或散货区分，锁价以10、18为准。|部分|DepartmentPolicyService 区分收费属性，DeliveryMysqlAcceptanceTest 验证高值计费，待补非收费高值和同编码不同路径组合。|
|3|低值散货二级库签收触发结算，保留实物库存，后续消耗只扣库存。|完成|DeliveryMysqlAcceptanceTest.signedConsignmentBillsOnlyAcceptedUnitsOnce 验证散货按实签结算，后续消耗不重复计入。|
|4|供应商申报、院内新增、Excel导入、外部同步均进待审核目录。供应商独立平台维护资质、申报、接单、配送、查结算。|部分|PendingProductImportExportService、ProductApprovalService 有导入及审批，四入口统一进待审待验，独立供应商平台联调暂缓。|
|5|医院建档或供应商自注册，统一社会信用代码查重，可配置审批。企业资质过期预警且禁新增采购。|部分|SupplierService 已查重统一社会信用代码，LicenseEligibilityService 有准入控制，自注册、可配审批及资质过期禁采待联验。|
|6|一品一供。同产品不同供应商分别编码，采购员手选。计划与直接采购见35。|部分|PurchaseProductSelectionTest 已验按供应商选品，待验同品双供分别编码及采购员手选。|
|7|系统流水号兼容导入外部编码。同供应商调价沿用原编码。|完成|ProductCodeServiceTest 验证流水号，ProductServiceTest 验证外部编码回填，ProductApprovalServiceTest 验证调价只改价格。|
|8|名称、规格、型号、厂家、注册证号、供应商联合查重。人工停采立即生效，余货可流转。清零自动停用前检查停采前5个工作日的在途，并拦截更早未完及当天停采前已下达的在途订单。|部分|CatalogDuplicateGuard、PurchaseStopJob、ProcurementControlMysqlTest 已覆盖查重、停采与未完收货拦截，历史型号格式和五工作日节假日边界待核。|
|9|独立调价单支持批量、导入、预览、审核、生效时间和差额记录。未触发结算的寄售存货随调价重估。|部分|BatchPriceAdjustmentService 支持建单审批，QuotaPackagePricingMysqlTest 验证重估和锁价，独立批量导入、预览、定时生效待核。|
|10|触发结算时锁价，待结算也不再调价。厂家全院共享，注册证独立建档，一证多品多供，换证沿用原编码，注册证过期预警。|部分|QuotaPackagePricingMysqlTest 验证待结算锁价，LicenseService 管理证件，一证多供及换证保码、过期预警待联验。|
|11|共享档案精确匹配，厂家、证件、产品可分别或合并申报。医院勾选换证范围。双方可申请调价，供应商使用独立前端和授权接口。|部分|ManufacturerService、LicenseService 已有共享档案，组合申报、勾选换证范围待核，供应商端联调暂缓。|
|12|供应商修正生成院内审批待办。双方独立保留申报与正式单价、注册证。调价须已读，不以已读决定生效。|部分|CatalogApplicationSnapshotService 保留审批快照，供应商修正待办、双方双值留存和调价已读不阻断生效待核。|
|13|已下达订单保留原单价，包括未配送和在途订单。原始订单单价与当前执行单价分开记录，入库后按最新寄售库存价格管理。|完成|ReceivingOrderService、ConsignmentPricing 分开处理订单原价与入库执行价，mysql-closure.md 记录订单保留 10 元、入库按 12 元。|
|14|同机构跨院区同耗材统一采购价。结算支持按院区拆分或合并，明细不可重复占用。|部分|SettlementCampusMysqlTest 验证拆合与历史冻结，同机构跨院区统一采购价和重复占用保护待联验。|
|15|结算归属可按采购院区、原始入库院区或触发院区配置，与统计范围、消耗归属分开。|完成|SettlementCampusMysqlTest.distinctCampusSourcesSplitMergeAndFreezeHistory 已验采购、入库及触发院区三种归属。|
|16|公共二级库可下设多个三级库，出库指定目标，分别统计本级及下属库存。|部分|WarehouseDepartmentAssignmentService、DepartmentPolicyMysqlTest 已有共享库与三级库流转，多个目标及上下级独立统计待验。|
|17|有下级库时禁止在二级库就地拆包。选择三级库扫码拆包，原子完成调拨与自动签收。|部分|OperationalConsumptionModule 限制多目标必须指定三级库，DeliveryMysqlAcceptanceTest 已验转入，仍待核就地拆包拦截和失败回滚。|
|18|定数包拆包即整包结算。仅不收费耗材可入库即消耗，二三级库均支持独立配置。|完成|DeliveryMysqlAcceptanceTest.packageToLooseOnce、DepartmentPolicyMysqlTest 验证拆包结算、库房覆盖和收费品排除。|
|19|门诊默认签收即消耗，住院默认PDA等扫码消耗。中转物资不得提前消耗。|完成|DepartmentPolicyService、DepartmentPolicyMysqlTest 验证门诊和住院默认策略及中转库存保留。|
|20|科室类型字典可维护。库房可覆盖消耗默认值，按实际接收科室判断。|完成|DepartmentPolicyService 提供科室类型维护，DepartmentPolicyMysqlTest 验证实际接收科室及库房覆盖。|
|21|常规申领仅见本科室目录。临时目录外申请从院内可选范围排除本科室目录，审批后一次配送，缺口可调拨或转采购，不自动准入科室。|部分|OperationalRequisitionModule 有申领处理，待联验目录外排除本目录、一次配送、缺口转采购及不自动准入。|
|22|超量或超额可配置不限、预警、强制拦截或额外审批。|完成|DepartmentPolicyMysqlTest.limitModes 覆盖数量和金额超限的不限、预警、拦截及额外审批。|
|23|采购价格按最小计量单位维护。|完成|ProductPackagingService、ProductPackagingMysqlTest 验证最小单位价格和原厂包装数量换算。|
|24|多级原厂包装与定数包分开，支持多条码、包装换算、非整包配置、科室差异及历史版本。单价6位，金额2位。|完成|ProductPackagingMysqlTest 验证多层包装、条码归属、科室覆盖及历史版本，StocktakeBoundaryMysqlTest 验证六位单价和两位金额。|
|25|一级库统一加工。任务来源修订为手工、申领缺口、库存预警，不按固定周期无条件制包。|完成|PackingTaskService、PackingDemandJob 支持手工、申领缺口和库存预警，LocatedReceiptPackingMysqlTest 验证多货位按验收单加工。|
|26|单品同编码同生产批号，一包一码，禁止跨供应商及跨生产批号凑包。|完成|PackingTaskService 按生产批号和供应商隔离组包，DeliveryMysqlAcceptanceTest.mixedLotCannotReprintOrRepackUsingUnrelatedStock 验证混批限制。|
|27|自动任务查库存但不预占，缺料仍可建，按批分配可分次。一级库成品安全量与科室分设，每日02—03时检查，未配置跳过。|完成|PackingDemandJob 每日 02:15 检查已配置成品安全量，InventoryAuditMysqlTest 验证缺料建单及分配前不占用。|
|28|已拆包散货退回一级库按实际合格数量冲销。|完成|StockReturnService、DeliveryMysqlAcceptanceTest.partialUnpackedReturnPreservesPaidStockAndNeverReactivatesPackage 验证拆包散货部分退回按量冲销。|
|29|自动消耗后可直接从原记录发起退回，校验累计可退数量。|部分|OperationalConsumptionModule 校验原拆包行累计可退数，自动消耗原记录直接发起多次部分退回待验。|
|30|三级库必须经二级库逐级退回。|部分|DeliveryMysqlAcceptanceTest 已验散货三级退二级再退一级，整包及高值跨级退回拦截待验。|
|31|三级退二级冲销已发生的科室消耗，保留结算属性。二级退一级冲销原结算并恢复寄售。|完成|OperationalConsumptionModule、StockReturnService、DeliveryMysqlAcceptanceTest 验证三级退二级保留结算，二级退一级冲销原结算。|
|32|整包保留码，散货重组新码。原价冲销、现价恢复库存。退回审批及加工复核可配，损耗审批，补打留痕。|部分|StockReturnService、PackingTaskService 已有退回与重组，整包保码、散货新码、审批复核和补打留痕待联验。|
|33|内部计费可独立运行或推送HIS成功后确认，防重复。接口实施见116。|部分|ChargeCaptureService、OperationalConsumptionModule 有独立计费及防重，推送失败不扣库与回执确认待验，现场接口另定。|
|34|所有有效 HIS 退费均自动恢复可用库存，包括实物已使用的情形。低值先绑定原消耗明细，按原库房和批次恢复，按原结算来源处理，重复回传不得再恢复。|部分|LowValueRefundMysqlTest、DeliveryMysqlAcceptanceTest 本轮验证原批恢复、防重、已核票、已付款和关账后的部分及全额退费。其他来源及已使用实物的账实核对待补。|
|35|采购需求池即计划管理入口。手工、库存预警、申领缺口、目录外、加工缺料、紧急需求六来源。计划无须选供应商，直接订单必须指定。|部分|PurchaseOrderService.createDemand 已有需求入口，六来源、计划免选供应商及直接订单必选待联验。|
|36|明细池勾选形成审批单，保留需求来源。|部分|PurchaseOrderService 保留需求明细，跨来源勾选形成审批单并追溯原需求待验。|
|37|一级库采购库存预警每日04—05时检查，未配置不参与。|完成|ProcurementControlService.daily 每日 04:15 检查一级库，ProcurementControlMysqlTest 已有未配置跳过和同日防重记录。|
|38|需求去重汇总后人工确认，审批后人工转单，按供应商及收货仓拆分，可分批或合并。增量重新审批，整包可向上取整。|完成|PurchaseDemandOrderMysqlTest 验人工转单、拆合及防重，PurchaseOrderService 限制增量另审，PurchaseManagementView.vue 提供整包向上取整。|
|39|缺货可等待、关闭或回池另选替代编码重新采购。|部分|ProcurementControlService 已有拒收回池，缺货等待、关闭、另选替代编码重新采购待核。|
|40|人工下达、供应商逐行接单、分批供货、同仓合并配送、缺货待办、催单和关闭。未接单可撤回，已接单变更重新确认。|部分|PurchaseFlowRules、PurchaseFulfillmentService 已有订单流转及分次履约，逐行接单、同仓合并、催单、撤回和变更重确认待验。|

## 决议 41–80

|编号|会议要求|状态|证据与待办|
|---:|---|---|---|
|41|紧急无单配送须先经医院审批。|完成|ProcurementControlService、ProcurementControlMysqlTest 验证紧急无单配送先审批再发货及额度约束。|
|42|多批次、手工扫码及Excel、双端UDI、一单一码。拒绝过期、近效期可配。紧急配送按验收合格量自动补单，不重复执行。|部分|ReceivingBoundaryMysqlTest 覆盖多批、部分拒收及紧急补单防重。ReceivingOrderService.validateDates 拒绝过期，未定位近效期阈值、Excel 导入及双端 UDI 联验。|
|43|统一配送单与原始随货单并存，保留原始金额、发货金额、入库金额。|完成|ReceivingBoundaryMysqlTest.bothDeliveryDocumentsSurvivePartialRejectionAndReplay 覆盖双单号、三类金额及部分拒收重放。|
|44|本地异步OCR支持图片、多页PDF及拍照。双端核对，原件归档，人工确认后导入及保存映射。|部分|DeliveryOcrService、DeliveryOcr.vue、DeliveryOcrMysqlTest 覆盖院内异步识别、拍照及复核，供应商端复核及双端映射复用待验。|
|45|按仓配置验收即入库或分离。支持分次、部分拒收、差异记录，高值逐件追溯，验收方式可配，寄售入库不结算。|完成|ReceivingOrderService、ReceivingBoundaryMysqlTest、ReceivingApprovalMysqlAcceptanceTest 覆盖按仓分离验收入库、分次拒收及审批。寄售收货与追溯见 InventoryAuditMysqlTest。|
|46|按仓配置入库即上架、先入库后上架或无货位管理。|完成|ProcurementControlService、ProcurementControlMysqlTest 覆盖按仓配置直接、延后或无货位上架及防重，高值仍按唯一码管理。|
|47|拒收可补送、关闭、回池或待处理。区分待验、隔离、合格区，支持推荐货位、分批上架、扫码移位，待上架拣货须授权。|完成|ReceivingBoundaryMysqlTest、SlotMoveService、ProcurementControlMysqlTest、DeliveryMysqlAcceptanceTest 覆盖拒收处置、分区、推荐、移位、分批上架及授权。特批仅限低值散货，硬件扫码待验。|
|48|低值支持批号、定数包及单件三类追溯。|部分|LowUnitTraceService.register 支持单批整包登记单件码，已有批号和包码追溯，未定位散货直接赋单件码及从验收到消耗反查。|
|49|全院唯一码唯一，一物多码以稳定追溯身份关联，错误修正审批。低值单件组包建立父子码，拆包保留历史。|部分|LowUnitTraceMysqlTest 验证低值纠错、拆包与稳定身份。LowUnitTraceService.correct 仅支持低值单件，高值错码审批与新旧码核对未证。|
|50|出库策略可配，默认FEFO，同效期先入先出，明确扫码身份优先。|完成|InventoryIssueOrder.SQL、DeliveryMysqlAcceptanceTest 覆盖默认近效期、可选先进先出及指定批次优先。同效期按余额 ID 排序，移位后原入库次序待验。|
|51|支持全院及局部冻结，账面数量不变，重叠占用不重复扣。|完成|FreezeBoundaryMysqlTest、DeliveryMysqlAcceptanceTest 覆盖全院与局部重叠冻结、待上架锁定量及末次解除后恢复。|
|52|质量安全类禁止紧急绕过，管理类审批解除后才允许使用。|完成|OperationalRiskModule、FreezeBoundaryMysqlTest 验证管理冻结审批解除不解除质量冻结，质量冻结阻断特批。|
|53|支持明盘、盲盘，盲盘须防接口或导出泄露账面数。|完成|InventoryService.blindRow、InventoryServiceTest.blindResponseOnlyShowsCountedQuantities 验证盲盘仅返回实盘等允许字段，未定位独立盘点导出入口。|
|54|盘亏按责任和原因配置结算，已触发结算不得重复。|完成|StocktakeBoundaryMysqlTest、InventoryInstanceLossService、DeliveryMysqlAcceptanceTest 覆盖散货、单件和整包盘亏责任及原因、供应商责任免补及已结算防重。|
|55|盘盈分类纠错，未知来源隔离，盘点支持全锁、局部锁、动态盘点，调整须审批。|完成|InventoryService、StocktakeBoundaryMysqlTest 覆盖全锁、局部锁、动态盘点、未知来源隔离、审批纠错和过期审批拦截。|
|56|同级科室支持调拨及借调，借调归还以后续57为准。|完成|PeerStockService、PeerStockMysqlTest 验证同级调拨、借调、机构边界及重放限制。|
|57|借调按同级转移。未结算按实际使用归属，已结算保留原成本，仅提示归还，不强制。|完成|PeerStockMysqlTest.mixedLoanSettlesOnlyUnpaidPortionAtActualConsumer 验证借调仅未结算部分转实际使用方结算，保留原成本，无强制归还。|
|58|混合库存按扫码身份优先，散货默认FEFO，同效期同批号优先已触发结算，再按入库顺序。|完成|InventoryIssueOrder.portions、DeliveryMysqlAcceptanceTest.mixedReceiptOnlyPrioritizesTheUnconsumedSettledSlice 覆盖同效同批已结算份额优先及指定身份出库，历史缺失份额无法还原。|
|59|未结算寄售库存过期由供应商承担，办理退货，不结算。|完成|LocatedSupplierReturnMysqlTest、DeliveryMysqlAcceptanceTest 验证未结算过期寄售按原货位退回、重复交接防重且不新增应付。|
|60|滞销再采购可按等级及范围设置提醒、限制或审批。|完成|ProcurementControlService、ProcurementControlMysqlTest 覆盖滞销阈值、等级及范围控制、阻断及单次审批。|
|61|已结算散货多次有效提醒仍过期由医院承担，科室报损，保留原结算。|完成|ExpiryLossService、JobWatchMysqlTest 验证多日有效已读且已结算量足够时医院承担报损，保留原结算。|
|62|定时任务展示失败原因、报错时间，支持分权及指定人员提醒。|完成|JobWatch、JobWatchDialog.vue、JobWatchMysqlTest 覆盖任务失败时间、原因、权限及指定人员通知。|
|63|任务、独立健康监控、消息记录三个中心，支持补偿、升级、恢复提醒及审计。|部分|JobWatch、JobWatchMysqlTest 覆盖重试、升级、恢复及审计。监控线程与业务同 JVM，整进程停机期间无法实时报警，只能重启后补报。|
|64|确认调拨、效期、滞销及报损规则。提醒故障时正常报损并调查，不直接计入科室责任。|完成|ExpiryLossService、JobWatchMysqlTest 验证提醒证据不足仍可按货位报损，进入独立调查，不自动归责科室。|
|65|按科室、库房及耗材设置补货方式和确认方式。|完成|ReplenishRuleService、ReplenishBoundaryMysqlTest 覆盖科室、库房、耗材维度的补货与确认配置及共享库隔离。|
|66|入库即消耗仅允许人工或定期定量补货，防止签收触发循环。|完成|ReplenishBoundaryMysqlTest.receiptRejectsSmartAtConfigurationGenerationAndConfirmation 验证入库即消耗限制智能补货，配置、生成及确认均校验。|
|67|申领和独立补货任务统一进入拣货配送，保留来源。|完成|PickingWaveService、PickingWaveMysqlTest 验证申领与独立补货进入统一拣配队列，绑定来源逐单核销。历史未绑定任务按同科室先后抵扣。|
|68|实际扫码才占用，取消未发出拣货释放，签收正式转移。|完成|DepartmentPolicyMysqlTest、DeliveryMysqlAcceptanceTest 覆盖扫码占用、未交接取消、原码重拣及签收后正式转移。|
|69|已拣货超时仅提醒，核实实物后人工释放。|完成|DepartmentPolicyService、DepartmentPolicyMysqlTest.timeoutRemindsBothAndOnlyManualReleaseRestoresStock 验证超时仅提醒，人工核实后释放。|
|70|科室库房目录配置补货，支持按单、汇总、波次拣货及多人协同，扣除未完成补货。历史申领列表优先。|完成|PickingWaves.vue、PickingWaveMysqlTest、ReplenishBoundaryMysqlTest 覆盖按单、汇总分摊、波次、多人争抢及丢失响应重试防重，申领默认展示历史。|
|71|按配置使用单方签收、双人交接或电子签名。|完成|DeliveryHandoffService、DeliveryBoundaryMysqlTest 验证单方、双人交接与登录账号电子确认，不含外部 CA 联调。|
|72|配送超时不自动签收，特殊情况授权代签并记录实际签收人。|完成|DeliveryHandoffService、DeliveryBoundaryMysqlTest.dualAndProxy 验证代签按单限时授权并记录实际签收人，超时不自动签收。|
|73|配送路线、箱码、部分签收和拒收。拒收按原因补送或关闭，收回实物核查后释放占用。|完成|DeliveryHandoffService、DeliveryBoundaryMysqlTest、DeliveryMysqlAcceptanceTest 覆盖路线箱码、部分签收、实物核验及拒收后补送或关闭。|
|74|区分患者所属、开单、执行、实际使用科室及扣减仓库。|部分|ChargeCostService.capture、DeliveryMysqlAcceptanceTest 验证高值四类科室及扣减仓库。V188 的低值收费视图四类科室仍为 NULL。|
|75|成本归属按场景可配，已触发结算库存调拨不重复核算。|部分|ChargeCostService 仅覆盖高值常规和手术两场景，PeerStockMysqlTest 验证借调防重，低值成本归属配置未证。|
|76|多入口患者识别及双向扫码顺序，计费暂存、异常待办、补采与防重，接口具体方式服从116。|部分|HighValueChargeDetailView.vue、ChargeCaptureService、DeliveryMysqlAcceptanceTest 有双向扫码输入、暂存、异常补采与防重，患者多入口识别和组合联验待核。|
|77|跟台支持正式目录及限定患者、手术、期限的临时准入，不自动转常规目录。|完成|SurgeryService、SurgeryP2MysqlTest 覆盖正式目录、指定患者与手术临时准入、过期拒绝及不转常规目录。|
|78|备台只占用，术中追加，术后核对。跟台独立暂存，实际使用正式入库后消耗，剩余扫码交还。|完成|SurgeryP2MysqlTest 覆盖备台占用、术中追加、跟台暂存、实际使用入库消耗及余量交还，收费耗材等待计费。|
|79|正式冲销申请由业务自动生成或财务发起，关联原明细，审批后生效。跨月本身不构成冲销。|部分|StockReturnService.approveCredit、StockReturnView.vue 支持退货关联原明细和财务审核，未定位财务独立发起正式冲销入口，跨月正常计费待联验。|
|80|收费明细含高低值，支持按患者、耗材、来源及退费状态查账。|完成|V188 spd_charge_detail_all、OperationalClosureReadModel、LowValueRefundMysqlTest、HighValueChargeDetailView.vue 覆盖高低值收费合查、患者、耗材、来源和退费状态筛选。|

## 决议 81–116

|编号|会议要求|状态|证据与待办|
|---:|---|---|---|
|81|计费差异按异常类型配置是否限制相关结算，不误冻结独立来源。|完成|LowValueBillingConflictMysqlTest、DeliveryMysqlAcceptanceTest 验证高低值重复计费与复核。|
|82|供应商先确认结算再开票，医院财务核对。|完成|InvoiceCampusMysqlTest 验证协同确认、线下凭证与换版失效。|
|83|自主开票上传与开票接口兼容，默认自主上传。|未完成|InvoiceService 仅查到院内登记核验，缺供应商自主上传与开票接口适配证据。|
|84|SPD登记付款或同步实际结果，资金支付由财务系统负责。|完成|FinanceLedgerMysqlTest 验证付款登记、防重及超付拦截。|
|85|账期及到期提醒可选，未配置不限制付款登记。|完成|FinancePaymentTermMysqlTest 验证空账期、人工到期日及跨月提醒。|
|86|消耗记账、结算暂估、票据核对后记账可配，暂估核销防重复。|完成|FinanceLedgerMysqlTest 验证三类记账入口和暂估核销。|
|87|未正式记账、未付款且通过审批才可反关账，财务已关账不得直接重开。|完成|FinanceLedgerMysqlTest 验证反关账独立审批与已付限制。|
|88|明细池、灵活周期、分批及补结算。多对多发票、尾差核对、分次付款。差异冲销或调差，业务关账可选。|部分|InvoiceCampusMysqlTest 覆盖跨单及尾差，灵活周期、补结算与可选关账组合待验。|
|89|供应商发起召回，立即预防性冻结，医院核查，误报审批解除。|未完成|OperationalRiskModule 仅管理冻结可申请解除，缺供应商预防冻结和误报审批。|
|90|召回仅追至使用科室和数量。本期排除患者关联、患者清单及随访，独立UDI追溯保留。|部分|OperationalClosureView 有来源科室和实物数，已用科室用量汇总待核。按修订不关联患者。|
|91|质量异常按类型及等级配置单件、数量、批次或全院冻结。|完成|FreezeBoundaryMysqlTest、DeliveryMysqlAcceptanceTest 验证冻结范围和待上架锁定恢复。|
|92|供应商退货在医院扫码交接时扣账并通知协同平台，无需供应商确认，不二次冲销。|完成|LocatedSupplierReturnMysqlTest 验证按位交接扣账及防重，外部送达另验。|
|93|等量免费换货继承原结算关系。退货重购另走正常流程。|完成|PeerStockMysqlTest 验证高值和整包等量换货沿用结算。|
|94|独立UDI追溯患者字段按权限配置，供应商不可见。|完成|UdiPatientMysqlTest 验证患者信息授权及供应商拒绝。|
|95|跨码召回、质量异常、部分退换、旧新码关联、正反向追溯。冷链人工及设备采集。试剂本期建设，使用可选。|部分|PeerStockMysqlTest 有整包保护，跨码双向追溯和冷链设备链路待验。|
|96|试剂签收、开瓶、上机或实际消耗触发结算，禁止重复。|完成|ReagentP2MysqlTest 覆盖四个触发点和单瓶防重。|
|97|试剂多重效期、余量、质控损耗、仪器关联及成本分析按需启用。|完成|ReagentP2MysqlTest 覆盖效期、仪器、余量、质控与成本。|
|98|首页工作台与驾驶舱分入口，岗位模板复用统一指标，按授权穿透。|部分|DashboardRealtimeView、OperationCockpitView 分入口，岗位指标和授权穿透待验。|
|99|多岗位待办去重汇总，布局及任务可按岗位切换。|完成|DashboardWorkbenchServiceTest、DashboardRealtimeView 支持岗位切换与去重。|
|100|大屏只读授权、轮播、定时刷新及敏感数据隐藏。|完成|DashboardWorkbenchMysqlTest、OperationDisplayView 验证只读和撤权，有轮播刷新。|
|101|供应商绩效发布范围及申诉可配置，未审核不得对外发布。|完成|ReportingP2MysqlTest 验证绩效异人审核、接收范围及申诉开关。|
|102|报表订阅可选，按接收人权限生成和下载。|完成|ReportingP2MysqlTest 验证三类订阅报表及下载权限复核。|
|103|统一待办、标准及自定义报表、异步导出、可选绩效。七类权限、多角色、个人例外及临时授权。|部分|EmergencyGrantMysqlTest 有临时授权，完整自定义报表、异步导出及个人例外组合待核。|
|104|系统、业务、审计分离，紧急授权限时审批。|完成|EmergencyGrantMysqlTest 验证新增角色冲突及授权过期，历史数据另查。|
|105|人员档案与账号独立，可无登录账号。|完成|StaffProfileMysqlTest 覆盖无账号建档、岗位和绑定解绑。|
|106|多科室任职、权限与数据范围绑定、显式禁止优先、离职失效和任务移交。|部分|StaffProfileService、RbacAuthorizationService 的跨科拒绝优先、离职撤权及移交联验不足。|
|107|强制审批未配置禁止生效，可选审批可显式关闭，预置模板。|部分|ApprovalFlowGuardTest 有未配置拦截，流程关闭及预置模板待逐业务验收。|
|108|PC及移动审批，外部办公审批按业务可选，现场对接见116。|部分|ReceivingApprovalMysqlAcceptanceTest 有并发审批防重，未定位独立移动审批页面。|
|109|参数分级审批、影响预览、定时生效、变更通知。|完成|SystemConfigReviewMysqlTest、SystemConfigView 有分级审批、排期及通知，预览不模拟库存金额。|
|110|浏览器打印默认，本地连续打印服务可选。|部分|基线优先调用已安装的 Zebra。本轮改为每次开窗默认浏览器，显式选择 Zebra，保留出纸确认。模拟测试通过，实机连续打印待验。|
|111|接口报文按需采集、脱敏、加密、授权和审计，凭据不入日志。|部分|AuditLogQueryServiceTest 有脱敏及范围校验，正文加密、授权导出和凭据过滤待验。|
|112|生产恢复须隔离验证、独立授权及恢复前备份。|部分|test-restore-evidence.ps1 有备份和隔离演练，仅模拟审批身份，未证生产独立授权。|
|113|默认单医院，集团多机构按需启用。|部分|V154、InstitutionTransferService 有独立机构代码，集团开关和全局隔离待证。|
|114|跨机构调拨默认关闭，授权、审批及双方确认后执行。|完成|InstitutionTransferMysqlTest 覆盖授权、异人审批与双方确认，范围为散货及高值。|
|115|流程版本和代理、编号模板、归档备份、离线部署、多机构隔离。跨机构价格及结算独立配置。|部分|V199、InstitutionTransferMysqlTest 验证独立定价结算，代理、编号、归档和全域隔离待证。|
|116|外部接口协议、主数据对应、频率、冲突处理、历史迁移均按现场沟通确定。保留适配能力，不强制接入。|暂缓|按会议约定，协议、映射、频率、冲突处理与迁移留现场确认。|
