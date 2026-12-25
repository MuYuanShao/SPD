# V182 会议复验记录

最新进展见[10 项补验记录](v182-gap-evidence.md)。第 33、85、112 项新增部分证据，以下为原回归基线。

按 [V175 台账](v175-recheck.md) 的 64 项逐条匹配本次 MySQL、单元测试及浏览器通过记录。54 项有相关分支通过，10 项缺直接证据（12、33、43、85、99、100、105、108、111、112）。不据此认定整项通过。末列保留历史问题供核对，新增覆盖以下述结果为准。

- 28、30、31 验证拆包部分退回、原码不复用和逐级退回的结算属性。
- 34 按原消耗批次部分退费，保留已确认原单并生成负向记录。已开票、已付款的财务后续处理仍需验证。
- 48、49 覆盖单批定数包内单件关联、修正及拆包历史。散货直入单件、高值错码审批还需补验。
- 54、70 覆盖实例责任分流及按原单顺序扫码分配。仍需现场验证多人扫码与并发异常恢复。
- 76 院内暂存、补采与计费扣库分离。患者外部识别按现场对接范围另验。

|编号|会议要求|本轮通过的相关分支|V175 原待验说明|
|---|---|---|---|
|2|高值由收费属性决定计费或非收费消耗。低值按定数包或散货区分，锁价以10、18为准。|`DepartmentPolicyMysqlTest.chargeableStockIsNotConsumedOnReceipt`、`DeliveryMysqlAcceptanceTest.bindAndBillOnce`|签收结算和计费回传各有断言，需补不收费高值及同编码两路。|
|4|供应商申报、院内新增、Excel导入、外部同步均进待审核目录。供应商独立平台维护资质、申报、接单、配送、查结算。|页面 · 待审批目录取消字段导航|核验导入、自建、申报、同步四入口审批及独立平台业务。|
|5|医院建档或供应商自注册，统一社会信用代码查重，可配置审批。企业资质过期预警且禁新增采购。|页面 · 供应商和厂家操作|信用代码长度与准入校验已有，需验证自注册、过期禁采及配置。|
|6|一品一供。同产品不同供应商分别编码，采购员手选。计划与直接采购见35。|`PurchaseProductSelectionTest.orderSelectionFiltersCountAndRowsBySupplierAndKeyword`|核验相同产品不同供应商分码与人工选择。|
|7|系统流水号兼容导入外部编码。同供应商调价沿用原编码。|`ProductCodeServiceTest.shouldAllocateGeneratedCodeWithoutRuntimeDdl`、`ProductServiceTest.should_backfill_product_code_from_tender_sub_code`、`ProductApprovalServiceTest.priceApprovalOnlyWritesPrices`|核验外部批量编码冲突与调价编码不变。|
|8|名称、规格、型号、厂家、注册证号、供应商联合查重。人工停采立即生效，余货可流转。清零自动停用前检查停采前5个工作日的在途，并拦截更早未完及当天停采前已下达的在途订单。|页面 · 医院目录停用商品显示启用、`ProcurementControlMysqlTest.stopIsImmediateAndIdempotentButIsolatedStockPreventsDisable`、`ProcurementControlMysqlTest.pendingReceiptsAlwaysProtectStoppedCatalog`、`ProcurementControlMysqlTest.stopBlocksDirectOrderButExistingUnitsRemainUsableUntilLastIssue`、`ProcurementControlMysqlTest.stoppedCatalogRejectsManualDisableAndLaterReactivation`|未定位五工作日、早期未完单及停采当日订单一起拦截自动停用的闭环。|
|9|独立调价单支持批量、导入、预览、审核、生效时间和差额记录。未触发结算的寄售存货随调价重估。|`QuotaPackagePricingMysqlTest.batchAdjustmentRepricesUnsettledAndMixedPackagesWithoutChangingSourcesOrExistingBills`、`QuotaPackagePricingMysqlTest.preservesSuccessiveAdjustmentsAndIgnoresDuplicateApproval`、`QuotaPackagePricingMysqlTest.rollsBackCatalogVersionPackagesAndLedgerTogether`|核验批量导入、预览、生效时间、锁价范围和差额。|
|10|触发结算时锁价，待结算也不再调价。厂家全院共享，注册证独立建档，一证多品多供，换证沿用原编码，注册证过期预警。|`QuotaPackagePricingMysqlTest.repricesUnbilledAndConsumedPackagesButFreezesAnyExistingSettlement`|候选注册证过期被拦截，需区分新准入与存量预警，验证一证多供及待结算锁价。|
|11|共享档案精确匹配，厂家、证件、产品可分别或合并申报。医院勾选换证范围。双方可申请调价，供应商使用独立前端和授权接口。|页面 · 切换厂家页签|核验精确关联、组合申报、选择范围换证和双端授权。|
|12|供应商修正生成院内审批待办。双方独立保留申报与正式单价、注册证。调价须已读，不以已读决定生效。|缺直接证据|核验修正待办、双值留存、已读记录和未读生效。|
|14|同机构跨院区同耗材统一采购价。结算支持按院区拆分或合并，明细不可重复占用。|`SettlementCampusMysqlTest.distinctCampusSourcesSplitMergeAndFreezeHistory`|院区归属有测试，另验使用人选择拆分或汇总、全院同价和重复结算保护。|
|16|公共二级库可下设多个三级库，出库指定目标，分别统计本级及下属库存。|`DepartmentPolicyMysqlTest.tertiaryTransitRemainsInStock`、`DepartmentPolicyMysqlTest.sharedPackagesUseActualRecipient`|核验多个三级库选定目标及上下级分开统计。|
|17|有下级库时禁止在二级库就地拆包。选择三级库扫码拆包，原子完成调拨与自动签收。|`DeliveryMysqlAcceptanceTest.departmentConsumptionSettlesAndMovesEquivalentLooseStockToTertiary`|核验多目标禁止本地拆包和转入签收异常回滚。|
|18|定数包拆包即整包结算。仅不收费耗材可入库即消耗，二三级库均支持独立配置。|`DeliveryMysqlAcceptanceTest.packageToLooseOnce`、`DepartmentPolicyMysqlTest.chargeableStockIsNotConsumedOnReceipt`|核验整包一次结算、二三级独立开关和收费品排除。|
|21|常规申领仅见本科室目录。临时目录外申请从院内可选范围排除本科室目录，审批后一次配送，缺口可调拨或转采购，不自动准入科室。|`PurchaseProductSelectionTest.departmentSelectionUsesResolvedDepartmentAndActiveCatalogWithoutDuplicatingProducts`、`PurchaseProductSelectionTest.departmentOutsideAuthorizedScopeIsRejected`、页面 · 科室申领从历史列表|核验独立目录外审批、缺口及一次性配送。|
|25|一级库统一加工。任务来源修订为手工、申领缺口、库存预警，不按固定周期无条件制包。|`InventoryAuditMysqlTest.packingPreviewsChangedTemplateAndReservesOnlyAfterVersionConfirmation`|手工有测试，申领缺口和预警自动建任务仍需分开核对。|
|27|自动任务查库存但不预占，缺料仍可建，按批分配可分次。一级库成品安全量与科室分设，每日02—03时检查，未配置跳过。|`DeliveryMysqlAcceptanceTest.summaryAndFefoExcludeExpiredAndShowOnlyPackingReservations`|未定位 02–03 时成品下限触发全链路。验证缺料建单但不占库存。|
|28|已拆包散货退回一级库按实际合格数量冲销。|`DeliveryMysqlAcceptanceTest.looseQuotaReceiptRevaluesOnlyOutstandingStockAndReturnOffsetsOriginalPrice`、`DeliveryMysqlAcceptanceTest.partialUnpackedReturnPreservesPaidStockAndNeverReactivatesPackage`、`DeliveryMysqlAcceptanceTest.tertiaryLooseReturnPreservesReceiptUntilSecondaryReturn`|新签收散货有退回冲销路径，需补拆包来源及合格数量分摊。|
|29|自动消耗后可直接从原记录发起退回，校验累计可退数量。|`InventoryAuditMysqlTest.reversingOneConsumptionPreservesOtherItemsAndExactSharedBillTotal`|反消耗按单改变状态，需验证原记录多次部分退回及上限。|
|30|三级库必须经二级库逐级退回。|`InventoryAuditMysqlTest.departmentReturnReservesThenTransfersOnlyOnConfirmation`、`DeliveryMysqlAcceptanceTest.partialUnpackedReturnPreservesPaidStockAndNeverReactivatesPackage`、`DeliveryMysqlAcceptanceTest.tertiaryLooseReturnPreservesReceiptUntilSecondaryReturn`|StockReturnService:206 限制二级库发起。高值有按原领用退回路径，散货、整包三级逐级退回待验。|
|31|三级退二级冲销已发生的科室消耗，保留结算属性。二级退一级冲销原结算并恢复寄售。|`OperationalConsumptionModuleTest.reversesTheExactTertiaryBatchBeforeRestoringSource`、`DeliveryMysqlAcceptanceTest.looseQuotaReceiptRevaluesOnlyOutstandingStockAndReturnOffsetsOriginalPrice`、`DeliveryMysqlAcceptanceTest.partialUnpackedReturnPreservesPaidStockAndNeverReactivatesPackage`、`DeliveryMysqlAcceptanceTest.tertiaryLooseReturnPreservesReceiptUntilSecondaryReturn`|二退一有原价冲销路径，核验三退二保留结算及跨期部分多次退回。|
|32|整包保留码，散货重组新码。原价冲销、现价恢复库存。退回审批及加工复核可配，损耗审批，补打留痕。|`InventoryAuditMysqlTest.departmentReturnKeepsThePackageAndDoesNotDoubleCountLooseStockAtCenter`、`DeliveryMysqlAcceptanceTest.printRetryAndUnpackAreIdempotentAndTerminationPreflightsAllSources`|核验完整包保码、散货重组新码、损耗审批和补打记录。|
|33|内部计费可独立运行或推送HIS成功后确认，防重复。接口实施见116。|缺直接证据|核验独立计费、推送后确认和失败不扣库存，现场接口待定。|
|34|有效HIS退费自动恢复库存并按原结算来源处理，重复回传不得再恢复。已使用实物也按有效退费恢复。|`DeliveryMysqlAcceptanceTest.refundButtonRestoresExactStockOnce`、`DeliveryMysqlAcceptanceTest.hisRefundOnce`、`LowValueRefundMysqlTest.confirmedConsumptionRefundsOnlySelectedBatchesAtOriginalCost`、`DeliveryMysqlAcceptanceTest.lowValueBindingRestoresOriginalBatchOnlyOnce`、`DeliveryMysqlAcceptanceTest.batchTestRefundRejectsDuplicatesRollsBackInvalidLineAndReplays`|最新决议覆盖已使用实物。已验高值单件重放防重，低值、批量及全部有效退费待验。|
|35|采购需求池即计划管理入口。手工、库存预警、申领缺口、目录外、加工缺料、紧急需求六来源。计划无须选供应商，直接订单必须指定。|`PurchaseDemandOrderMysqlTest.approvalWaitsForManualConversionAndSplitsBySupplier`、`PurchaseProductSelectionTest.orderSelectionFiltersCountAndRowsBySupplierAndKeyword`、页面 · 采购需求池显示查看入口|核验六种来源和计划不选供应商，直接订单必选。|
|36|明细池勾选形成审批单，保留需求来源。|`PurchaseDemandOrderMysqlTest.rejectsDuplicateSourceOrDisabledWarehouseWithoutConsumingApproval`|核验跨需求勾选明细及保留各来源。|
|38|需求去重汇总后人工确认，审批后人工转单，按供应商及收货仓拆分，可分批或合并。增量重新审批，整包可向上取整。|`PurchaseDemandOrderMysqlTest.mergesByProductAndSplitsByWarehouseAndPreservesRemainder`、`PurchaseDemandOrderMysqlTest.competingConversionsCannotDoubleOrder`、页面 · 采购需求最终审核后|已验按供应商和仓库拆单及并发。未证增量重审、合并及向上取整。|
|39|缺货可等待、关闭或回池另选替代编码重新采购。|`DeliveryMysqlAcceptanceTest.signedStockFillsOldestShortageOnce`|核验缺货等待、关闭、回池换码。|
|40|人工下达、供应商逐行接单、分批供货、同仓合并配送、缺货待办、催单和关闭。未接单可撤回，已接单变更重新确认。|页面 · 采购订单提交期间|核验逐行接单、分批合并配送、催单、撤回和变更重确认。|
|42|多批次、手工扫码及Excel、双端UDI、一单一码。拒绝过期、近效期可配。紧急配送按验收合格量自动补单，不重复执行。|`ReceivingBoundaryMysqlTest.multipleLotsPartialRejectionAndReplay`、页面 · 新增收货表内填写批号|ReceivingBoundaryMysqlTest 已验分批、拒收与补单防重，Excel、双端 UDI、近效期组合待验。|
|43|统一配送单与原始随货单并存，保留原始金额、发货金额、入库金额。|缺直接证据|部分拒收后追溯两份原单与三类金额。|
|44|本地异步OCR支持图片、多页PDF及拍照。双端核对，原件归档，人工确认后导入及保存映射。|`DeliveryOcrMysqlTest.reviewIsPersonalAndDoesNotCreateReceipt`|院内 OCR 已验，供应商侧复核与映射复用待验。|
|45|按仓配置验收即入库或分离。支持分次、部分拒收、差异记录，高值逐件追溯，验收方式可配，寄售入库不结算。|`DeliveryMysqlAcceptanceTest.signedConsignmentBillsOnlyAcceptedUnitsOnce`、`ReceivingBoundaryMysqlTest.multipleLotsPartialRejectionAndReplay`|分批拒收、寄售收货有测试，两种验收入库模式切换及补送待验。|
|47|拒收可补送、关闭、回池或待处理。区分待验、隔离、合格区，支持推荐货位、分批上架、扫码移位，待上架拣货须授权。|`ReceivingBoundaryMysqlTest.explicitRefusalClosesDispatchEvenWhenDraftWasQualified`、`ProcurementControlMysqlTest.shipmentRequiresApprovalAndPutawayReleasesOnce`|未证完整的四类采购拒收、分批多货位上架及授权拣货。配送拒收测试不能替代。|
|48|低值支持批号、定数包及单件三类追溯。|`InventoryAuditMysqlTest.groupedPackageStockReturnsOnlyTheCurrentPackagesUniqueCodes`、`LowUnitTraceMysqlTest.oneIdentitySurvivesCorrectionAndUnpacking`|批号和包码有路径，低值单件从验收到消耗反查未闭环。|
|49|全院唯一码唯一，一物多码以稳定追溯身份关联，错误修正审批。低值单件组包建立父子码，拆包保留历史。|`InventoryAuditMysqlTest.highValueIsolationUpdatesStableIdentityAndTimeline`、`LowUnitTraceMysqlTest.oneIdentitySurvivesCorrectionAndUnpacking`|未证低值父子码组拆历史和错码更正审批。|
|54|盘亏按责任和原因配置结算，已触发结算不得重复。|`StocktakeBoundaryMysqlTest.settledPortionNotChargedAgain`、`StocktakeBoundaryMysqlTest.lossPostsOnceAndOnlyHospitalOrDepartmentCompensates`、`DeliveryMysqlAcceptanceTest.settledHighValueLoss`、`DeliveryMysqlAcceptanceTest.signedPackageLoss`、`DeliveryMysqlAcceptanceTest.supplierLossDoesNotCreatePayable`|散货责任分摊与已结算防重通过。InventoryInstanceLossService:38、109 实例盘亏仅传原因，未按责任分流，需明确是否同样适用。|
|63|任务、独立健康监控、消息记录三个中心，支持补偿、升级、恢复提醒及审计。|`JobWatchMysqlTest.failedTaskHasEvidenceEscalatesAndRecoversOnce`、`JobWatchMysqlTest.firstHeartbeatPreservesOutageAndReportsRecoveryOnlyOnce`|补偿、升级和恢复有测试，独立进程及宕机现场演练待验。|
|70|科室库房目录配置补货，支持按单、汇总、波次拣货及多人协同，扣除未完成补货。历史申领列表优先。|`PickingWaveMysqlTest.onlyBoundTaskReceivesDeliveryAndOnlyOnce`、`PickingWaveMysqlTest.exclusiveClaimsDoNotReserveInventory`、`ReplenishBoundaryMysqlTest.sharedWarehouseConfirmationAndLock`、页面 · 科室申领历史按查询条件、`PickingWaveMysqlTest.summaryAllocatesByOriginalOrderAndSigningOnlySettlesBoundSource`、`PickingWaveMysqlTest.summaryRejectsForeignClaimAndWrongScannedProduct`|两人抢同一明细仅一人成功。PickingWaves.vue 汇总可展开，执行仍按原单逐行。若要求合并扫码后自动分摊，尚未实现。|
|75|成本归属按场景可配，已触发结算库存调拨不重复核算。|`DeliveryMysqlAcceptanceTest.chargeUsesConfiguredDepartmentAndNeverReassignsOnReplay`、`PeerStockMysqlTest.mixedLoanSettlesOnlyUnpaidPortionAtActualConsumer`|高值常规、手术有配置，同级借调防重有测试。其他场景的配置覆盖待验。|
|76|多入口患者识别及双向扫码顺序，计费暂存、异常待办、补采与防重，接口具体方式服从116。|`DeliveryMysqlAcceptanceTest.bindTertiaryUdi`、`DeliveryMysqlAcceptanceTest.bindAndBillOnce`、`DeliveryMysqlAcceptanceTest.conflictingBillingReceiptSurvivesRollback`、`DeliveryMysqlAcceptanceTest.captureExceptionCanBeCompletedWithoutDeduction`|高值回传及重放有测试，双向扫码、暂存、异常待办和补采仍需联验。|
|79|正式冲销申请由业务自动生成或财务发起，关联原明细，审批后生效。跨月本身不构成冲销。|`InventoryAuditMysqlTest.approvalInProgressBlocksConsumptionReversal`、`InventoryAuditMysqlTest.invoicedPendingSettlementRejectsReversalBeforeChangingStock`|验证业务和财务两入口关联原单，审批前不冲账，跨月正常计费不自动冲销。|
|80|收费明细含高低值，支持按患者、耗材、来源及退费状态查账。|页面 · 收费耗材明细支持筛选|以同一患者高低值混合明细验证来源和退费筛选。|
|81|计费差异按异常类型配置是否限制相关结算，不误冻结独立来源。|`DeliveryMysqlAcceptanceTest.conflictingBillingReceiptSurvivesRollback`|验证异常类型对应的结算限制，同期其他来源可结算。|
|83|自主开票上传与开票接口兼容，默认自主上传。|`InvoiceCampusMysqlTest.confirmedAllocationsCannotBeReusedAcrossModes`、`InvoiceServiceTest.refusesAnotherSuppliersSettlementBeforeCreatingInvoice`|查供应商默认上传、附件和重复票校验，外部方式留现场。|
|85|账期及到期提醒可选，未配置不限制付款登记。|缺直接证据|用空账期验证仍可登记，有账期时验证到期提醒。|
|88|明细池、灵活周期、分批及补结算。多对多发票、尾差核对、分次付款。差异冲销或调差，业务关账可选。|`FinanceLedgerMysqlTest.paymentIsIdempotentAndCappedAtVerifiedAmount`、`InvoiceServiceTest.rejectsUnacknowledgedRoundingOrDuplicateOccupancyBeforeNumbering`、`QuotaPackagePricingMysqlTest.supplierFilteredCatchupKeepsPreviouslyBilledPartAndUsesOtherBatchPrice`|单字段不能证明多对多。测试跨单开票、分票分付、尾差、补结算和差异冲销。|
|89|供应商发起召回，立即预防性冻结，医院核查，误报审批解除。|`InventoryAuditMysqlTest.recallReleasesAndIsolatesPackingReservations`|验证供应商发起即冻结，误报须院方审批解除。|
|90|召回仅追至使用科室和数量。本期排除患者关联、患者清单及随访，独立UDI追溯保留。|`InventoryAuditMysqlTest.signedPackageRecallCountsItsPhysicalUnitsOnlyOnce`|核对已用科室和数量，召回页面和导出均排除患者，独立追溯另验。|
|91|质量异常按类型及等级配置单件、数量、批次或全院冻结。|`FreezeBoundaryMysqlTest.qualityHoldSurvivesManagementApproval`|验证按等级切换四种范围，局部冻结不影响非目标库存。|
|95|跨码召回、质量异常、部分退换、旧新码关联、正反向追溯。冷链人工及设备采集。试剂本期建设，使用可选。|`InventoryAuditMysqlTest.recallIncludesUnprintedAndInTransitPackages`、`InventoryAuditMysqlTest.recalledPartOfDeliveryDoesNotStrandHealthyPackageOrReplacementPicking`|验证部分退换后新旧码双向查询和跨码召回，设备接入留现场，试剂见96–97。|
|98|首页工作台与驾驶舱分入口，岗位模板复用统一指标，按授权穿透。|`DashboardWorkbenchMysqlTest.paginationSearchAndDepartmentIsolationAreConsistent`|验证同指标跨岗位一致，穿透不扩大权限。|
|99|多岗位待办去重汇总，布局及任务可按岗位切换。|缺直接证据|同一待办命中两个角色只显示一次，切换岗位验证布局和范围。|
|100|大屏只读授权、轮播、定时刷新及敏感数据隐藏。|缺直接证据|普通驾驶舱手动刷新不能证明大屏自动轮播，另验只读及隐藏敏感字段。|
|103|统一待办、标准及自定义报表、异步导出、可选绩效。七类权限、多角色、个人例外及临时授权。|`ReportingP2MysqlTest.subscriptionRechecksRecipientAtGenerationAndDownload`|逐类核对七类权限、例外和到期撤权，另验自定义报表、异步导出、待办和绩效开关。|
|105|人员档案与账号独立，可无登录账号。|缺直接证据|独立建人员不建账号，验证可分配岗位且不能登录。|
|106|多科室任职、权限与数据范围绑定、显式禁止优先、离职失效和任务移交。|`InventoryAuditMysqlTest.scopedConsumptionListAndOldAnalysisCannotExposeAnotherDepartment`|验证跨科任职范围、显式拒绝优先，离职撤权并移交未办任务。|
|107|强制审批未配置禁止生效，可选审批可显式关闭，预置模板。|`DeliveryMysqlAcceptanceTest.frozenApprovalQuorum`、`ApprovalFlowGuardTest.adminCannotBypassFrozenStep`|分开验证未配流程与无候选人，检查系统上下文、可选关闭和预置模板。|
|108|PC及移动审批，外部办公审批按业务可选，现场对接见116。|缺直接证据|配置页和移动拣货状态不能证明移动审批可办，验双端同单仅一次生效。外部办公留现场。|
|109|参数分级审批、影响预览、定时生效、变更通知。|`SystemConfigServiceTest.should_default_effective_mode_when_create_given_null_effectiveMode`|验证高风险审批、影响范围预览、生效时间及通知送达。|
|111|接口报文按需采集、脱敏、加密、授权和审计，凭据不入日志。|缺直接证据|通用审计无法证明报文保护，用模拟凭据查日志、导出、授权、加密及采集关闭。|
|112|生产恢复须隔离验证、独立授权及恢复前备份。|缺直接证据|核对恢复前备份、独立授权和隔离演练记录，不操作生产库。|
|113|默认单医院，集团多机构按需启用。|`InstitutionTransferMysqlTest.independentInstitutionRequiresExactlyOneCompleteAuthorization`|多院区不能证明多机构隔离，验默认单院与集团开关。|
|115|流程版本和代理、编号模板、归档备份、离线部署、多机构隔离。跨机构价格及结算独立配置。|`InstitutionTransferMysqlTest.highValueMovesOnlyAuthorizedUnitAndLinksBothEvents`|另查流程版本、代理、编号模板、归档恢复，分机构验证价格及结算隔离。|

## 执行记录

隔离回归 403 项，397 通过、1 跳过、5 项报错。V95 调价测试库缺净消耗视图，补入 V179 视图后调价 15 项及附加 27 项全部通过。未重复运行整个 403 项套件。浏览器业务页面 59 通过、1 跳过，配送 8 通过。现有 ISPD 已迁移到 V182，库存合计 1576、可用 846、流水 104 条、结算明细 12 条合计 2200 元，迁移前后一致。

## 修复后完整复跑

隔离 MySQL 8.4.9 原套件 403 项，402 通过、0 失败、0 错误、1 跳过。单独开启 SPD_HOME_UI_TESTS 后，首页实库测试 browserReadsRealDataWithoutChangingHomeComponents 通过。合计 403 项均取得通过记录。浏览器子用例另计，业务页面 59 通过、1 跳过，配送 8 通过。两次均已清理临时实例。
