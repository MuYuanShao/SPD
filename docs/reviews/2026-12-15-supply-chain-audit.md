# 供应链业务模块 PRD 审计报告 · 2026-12-15

基线为 `9b3d7bc`，依据[院内 SPD PRD](../business/院内SPD系统产品需求文档.md) §4.4（FR-SC-01~125）、相关 AC 及 §10.3 Q 清单；同时依据 AGENTS.md / CLAUDE.md 中的业务规则。本次为只读审计，未修改任何业务代码，只更新本报告。以下路径均相对 `D:\SPD-main`。

## 一、结论摘要

覆盖收货、采购（补货分析/需求/计划/订单）、库存（余额/流水/盘点/调价）、缺货与退货、申领与拣配配送、科室消耗与反消耗六个子域，逐条核对 FR 与关键后端事务、权限、迁移、前端入口和测试。

- **确认 P0 级阻断/高危问题 16 项**：采购计划整条链路缺失、订单审批流对非管理员不可用、已收货订单可作废、推荐量取整错误、收货审核不校验商品启停、收货前端无法创建采购收货、盘点差异符号反转、高值/定数包范围盘点无法调账、库存模块缺数据范围、Web 消耗请求丢幂等与高值患者字段、反消耗不回退三级库、召回未释放配送预占、退回标签不能再次拣配、缺货任务当前量取请求体、缺货分析口径错误、供应商退货不衔接结算。
- **P1/P2 问题集中在**：列表筛选与 summary 口径、必填字段缺失（灭菌批号、不合格原因、期望到货）、履约进度字段不完整、流水/消耗查询筛选缺失、审批与目录状态复查缺失、主数据停用后的草稿处理、并发/幂等边界。
- **未发现**收货审核事务内库存/余额/UDI/结算部分提交的路径；收货审核对商品集合、剩余量、最小采购量倍数、全部不合格转拒收等主流程有实现，且同事务执行。
- **PRD 与实现存在明确漂移**：采购计划功能在 PRD 中标注已实现，但 V121 已改为需求直转订单并禁用 `plan-approval`；交易类型标签、FIFO/FEFO、盘点受保护库存规则、高值计费允许状态等需产品确认或同步文档。详见第七节。

## 二、优先阻断项（P0）

### P0-01 采购计划全流程缺失（FR-SC-13、20~25）
- 证据：需求最终审核通过后直接按供应商建采购订单（`PurchaseOrderService.java:497-507,510-583`，`order_source='demand'`）；控制器无任何 `/plans` 接口（`PurchaseOrderController.java:18-120`）；`V121__purchase_demand_direct_orders.sql:6-24` 将历史 `planned` 需求退回 `approved` 并禁用 `plan-approval`；RBAC 无采购计划权限映射（`RbacAuthorizationService.java:176-198`）；前端只剩 4 个页签（`frontend/src/composables/usePurchaseManagement.ts:162-166`）。
- 影响：PRD 要求的混合计划生成、逐条指定配送商、计划审批、审批后同事务按供应商拆单、计划 `executed`、历史计划再次执行幂等均不可用；PRD 716/737/744-757/785/791 行的描述与代码矛盾。
- 整改：先与产品确认 V121 的需求直转订单是否为正式替代。若以 PRD 为准，需恢复 `/plans` 控制器、服务、审批流、计划明细/配送商投影、按供应商拆单、`executed`/`orderNos` 与历史再执行幂等；若以代码为准，同步修订 PRD 功能、接口与验收场景并清理 `purchase-demand:convert-plan` 等遗留定义。
- 复验：构造含两家配送商的混合计划并走完 `plan-approval`，断言计划 `executed`、生成 N 张 `order_source='plan'` 订单、`source_plan_id` 正确、再次执行返回原订单且不新增。

### P0-02 订单审批流对非管理员不可用（FR-SC-32）
- 证据：`PurchaseFlowCommandRunner.java:62` 调用 `recordApprovalForAction(action,"order-approval",orderNo,null,...)`，未传订单部门；`ApprovalFlowGuard.java:100-103` 按 `dataScopeAllows` 匹配审批流，`:221-223` 对 `data_scope=2`（本部门）要求 `documentDeptId != null && equals(operator.deptId())`；默认种子 `V12__approval_flow_settings.sql:53` 将 `order-approval` 配为 `data_scope=2`；仅管理员/system 绕过（`ApprovalFlowGuard.java:51-53,290-300`）。单元测试统一使用 `OperatorContext.system()` 掩盖了该问题（`PurchaseOrderServiceTest.java:57`、`PurchaseFlowCommandRunnerTest.java:34`）。
- 影响：非管理员执行订单动作时匹配不到审批流程，抛出“当前节点未配置适用的审批流程”，订单无法审批/流转。
- 整改：将订单归属部门（或创建人所属部门）传入 `ApprovalFlowGuard`，或调整 `order-approval` 种子范围并明确口径；补充真实部门的审批流测试。
- 复验：用部门范围审批人创建并审批订单，能匹配流程且状态/审批记录/审计正确；管理员行为保持不变。

### P0-03 已产生收货的订单仍可作废（FR-SC-35）
- 证据：`PurchaseFlowRules.java:74-84` 的作废/关闭规则只校验订单状态和原因，`PurchaseFlowCommandRunner.java:43-44` 已查询 `receivedQuantity` 并传入 `nextOrderStatus`（`:55-61`），但其 `void` 分支（规则 `:25`）未使用收货量。PRD 783/791 要求已产生收货不可作废。
- 影响：作废后采购闭环状态与实际入库/结算数据不一致。
- 整改：作废需满足订单无已收货量（必要时也无在途收货草稿），否则拒绝并给出原因；补单测/集成测试。
- 复验：已收货订单执行作废返回业务错误，状态不变，不产生 tracking/审计；未收货订单可正常作废。

### P0-04 推荐采购量未按最小采购量倍数取整（FR-SC-01、02）
- 证据：`ReplenishmentSuggestionCalculator.java:25` 公式正确，但 `:27-31` 只做 `setScale(0, CEILING)`；PRD 726 要求大于 0 时 `max(公式, 最小采购量)` 向上取整到最小采购量整数倍。现有测试 `PurchaseOrderServiceTest.java:644-652` 以最小采购量 10、公式 13 断言推荐 13，固化了错误口径；`PurchaseOrderService.java:430` 创建需求时要求数量为最小采购量正整数倍。
- 影响：分析页显示非倍数建议量；直接生成需求会整单校验失败（如公式 13、最小采购量 10 应推荐 20，现推荐 13）。
- 整改：当公式量 > 0 时按 `ceil(max(formulaQty, minPurchaseQty)/minPurchaseQty)*minPurchaseQty` 计算，最小采购量空/≤0 按 1 处理；同步修正测试。
- 复验：参数化用例覆盖公式 0/1/10/13/25/101 与最小采购量 10，预期 0/10/10/20/30/110；真实接口分析后转需求，需求数量均为最小采购量正整数倍且成功。

### P0-05 收货审核不校验商品启用/删除（FR-SC-47）
- 证据：保存时 `ReceivingOrderService.java:886-895` 已过滤 `deleted=0 AND status=1`，但审核明细查询 `:607-621` 的 `JOIN product p` 未带启停/删除条件，随后 `:660-665` 建批次并入账；`QuotaPackagePricingService.java:27-33` 锁商品时同样不校验状态。
- 影响：草稿保存后停用/删除商品，审核仍会生成批次、库存、UDI 追溯与结算，违反 PRD 商品启用要求。
- 整改：在商品锁内逐行复核 `deleted=0 AND status=1`，发现异常整单回滚并保留草稿，不能跳过失效行导致部分入库。
- 复验：保存两行草稿，停用其中一项后审核；应返回业务错误，草稿保留，批次、余额、事件、采购已收量、结算均不变。

### P0-06 收货前端无法创建采购收货单（FR-SC-41）
- 证据：`frontend/src/composables/useReceivingOrderForm.ts:26,86-98` 固定 `sourceType='temporary'`；`ReceivingAcceptanceView.vue:868-910` 无采购订单选择器，仅编辑时只读展示采购单；`fetchPurchaseOrderReceivingItems` 已定义但未被调用（`frontend/src/api/receivingOrders.ts:154`）；新增明细不带 `purchaseOrderItemId`（`ReceivingAcceptanceView.vue:356-362`）。
- 影响：用户无法选择已审批/已发送采购订单、无法带入明细和剩余可收量；页面层 FR-SC-41 不可用，只能依赖 MCP 或直接调用 API。
- 整改：增加采购订单选择器与明细带入，提交 `purchaseOrderItemId`，展示 `pendingQuantity`/最小采购量/高值 UDI 提示；前后端校验保持一致。
- 复验：新建收货单选择 approved/sent 采购订单，带出商品、单位与剩余量；超量前端阻断且后端拒绝；保存后采购明细关联正确，审核回写已收量正确。

### P0-07 盘点明细差异符号反转（FR-SC-112、Q-31）
- 证据：后端按实盘减账面计算（`InventoryService.java:402`、`:570`）；前端 `InventoryWorkbenchView.vue:73-77` 计算 `systemQty - actualQty`，`:2328-2329` 反向展示。纯预览弹窗不含差异列（`:2251-2255`），问题位于盘点明细展示。
- 影响：账面 10、实盘 8 时后端生成盘亏 2，页面显示“+2”；盘盈 2 显示“-2”，审批人易误判。
- 整改：前端直接使用后端返回的 `diffQty`（或改为 `actualQty - systemQty`），同步修正注释与盈亏样式判断。
- 复验：账面 10、实盘 8 显示 -2 并呈盘亏样式，审批后生成 `stocktaking_loss` 2、余额 8；账面 10、实盘 12 显示 +2、盘盈。

### P0-08 高值/定数包受保护库存的范围盘点非零差异无法审批（FR-SC-111、114）
- 证据：`InventoryService.java:603-615` 在非零差异时检查商品高值标记、存在 `pending_print/available/delivered/signed` 定数包标签或未终结唯一码追溯，命中即抛“高值唯一码或完整定数包库存不能直接按散货盘盈盘亏…”，调用点 `:658-660`；测试 `InventoryServiceTest#refusesScalarAdjustmentsToProtectedPackageOrUniqueCodeStock` 固化了该行为。PRD FR-SC-111 明确将高值耗材、定数包纳入范围盘点，FR-SC-114 要求审批后按差异调账。
- 影响：含高值或未消耗定数包的库房/商品，范围盘点只能盘平，任何非零差异都会在审批时失败，形成“可建单不可完成”。
- 整改：需产品决策二选一：①按 FR-SC-111/114 支持范围盘点差异，并同步调整唯一码/标签追溯身份；②若维持安全策略，修订 PRD 并在范围选择/预览阶段直接排除或拦截，给出明确提示，避免审批时才失败。
- 复验：按选定方案制造高值或定数包非零差异，验证审批成功并生成 `stocktaking_profit/loss` 且余额变化；若排除，则创建阶段即提示且不生成草稿。

### P0-09 盘点、批次、调价缺少数据范围隔离（Q-30）
- 证据：盘点列表 `InventoryService.java:707-730` 无 `dataScopes.appendScope`；仓库查找 `:515-523`、动态盘 `findBalance :734-746`、盘点明细 `:526-538`、审批 `:636-640` 均仅按名称/单号，无范围校验；批次查询 `:360-394`、调价列表 `BatchPriceAdjustmentService.java:126-140` 同样无范围；对照余额/定数包/唯一码/流水已有范围（`InventoryService.java:69,88,191,303`、`InventoryEventQueryService.java:179-183`）。
- 影响：拥有盘点权限的用户可读取并处理其他科室/库房的盘点单、批次与调价数据，违反 §5.13/Q-30。
- 整改：盘点列表/详情/保存/审批、仓库查找、批次、调价列表统一追加数据范围谓词；审批前校验单据所属库房在操作者范围内；补充跨科室隔离测试。
- 复验：范围用户只看到本科室单据；按外科室单号查询/审批/处理返回无权或不存在。

### P0-10 Web 消耗请求丢失 operationId/patientNo/tertiaryWarehouseId（FR-SC-103、109、116）
- 证据：`backend/src/main/java/com/hospital/spd/supplychain/OperationalCommandRequests.java:65-75` 的 `ConsumptionRequest` 无 `operationId/patientNo/patientNameMasked/tertiaryWarehouseId`；`OperationalClosureService.java:222-224` 只映射现有字段；服务层依赖这些字段（`OperationalConsumptionModule.java:71-72,84-85,93-95`）。前端高值患者字段无输入，唯一码输入未进入 payload（`OperationalClosureView.vue:200-223,2334-2337,1322-1346`）。
- 影响：Web 端无法传 `operationId`，消耗幂等不可用；手工高值消耗的 `patientNo` 恒为空，若科室恰有一个三级库会静默转为 `high_value_tertiary_transfer`（不结算），无或多个三级库则报错；无法显式指定三级库。
- 整改：DTO 增加字段并纳入兼容映射与校验；前端补患者号输入、唯一码提交与三级库选择；补控制器/DTO 级测试。
- 复验：同一 `operationId` 重复提交返回同一 XH 单且仅一次库存/结算；带患者号的高值请求生成 `manual_high_value` 并结算；多三级库未指定返回“请指定 tertiaryWarehouseId”，指定后成功。

### P0-11 反消耗不回退三级库库存（FR-SC-105、109）
- 证据：`OperationalConsumptionModule.java:284-319` 仅按原库房 `receiveAvailable(...)` 回补二级库，未使用明细 `tertiary_warehouse_id`；定数包反消耗只恢复标签状态（`QuotaPackageTraceFlowService.java:303-324`）；高值未绑患者转移（`OperationalConsumptionModule.java:476-498`）走 `transferSpecificBatch` 写 `warehouse_transfer_out/in`，明细不写 `tertiary_in_event_id`，反消耗时按普通消耗回补且不恢复唯一码状态（`:302-317`）。
- 影响：三级库消耗后反消耗，二级库 +1 而三级库仍保留 +1，库存双计；定数包/高值追溯状态与实物不一致，违反 AC-38/39 的库存守恒。
- 整改：二选一：①对涉及三级库/高值转移的消耗禁止反消耗并明确提示；②反消耗时按明细从三级库扣回并写反向事件、恢复唯一码/标签位置，同时给高值转移补 `tertiary_in_event_id` 与正确事件类型。
- 复验：散货/定数包转入三级库后反消耗，二级库恢复、三级库扣回、余额非负、事件链完整；高值转移反消耗按选定方案拒绝或完整回退。

### P0-12 召回/隔离未释放配送预占，召回库存仍可签收（FR-SC-85、108 及 §4.5 召回）
- 证据：`spd_delivery_reservation` 只在 `OperationalDeliveryModule` 使用（如 `:145,289,647,734,750,787,830,839,843,846`），召回模块未读写；召回候选包含锁定库存（`OperationalRiskModule.java:326,337`），执行时只释放打包任务预占（`:407-419`），未处理配送预占；召回出库 ```consumeSpecificBatchEvent``` 只扣 `available_qty`（`InventoryMovementService.java:163-193`）；签收 `OperationalDeliveryModule.java:598-848` 未校验批次/唯一码召回或隔离状态。
- 影响：召回量大于剩余可用量时失败；从可用量扣减成功后 `locked_qty` 与配送预占残留；已拣未签的召回/隔离库存仍可签收入科室。
- 整改：召回/隔离事务内处理未签 `spd_delivery_reservation`（释放或取消配送单）；召回候选剔除已预占部分；签收增加召回/隔离校验；补充批次/唯一码/定数包召回与预占交互测试。
- 复验：拣配未签后发起召回并确认：召回成功、预占释放、原配送单不可签收或被取消；余额与事件一致。

### P0-13 部分签收退回标签不能再次拣配，returned 过滤缺失（FR-SC-82、87、108）
- 证据：可拣标签查询 `OperationalDeliveryModule.java:429-430` 对任意历史绑定做 `NOT EXISTS`，未区分 `returned`；已拣量/状态更新/读模型只过滤 `recalled=0`，漏 `returned=0`（`:1047-1048`、`:1151`、`OperationalClosureReadModel.java:309`）；移动端 `MobilePickingRepository.java:21-22` 同样漏过滤；部分签收退回标签置 `returned=1`、`status='available'`（`:948`）；`validateLabelSet`（`:1081-1092`）未校验无有效绑定。
- 影响：退回标签永久不出现在可拣列表，违反“退回标签可再次拣配”；同时仍计入已拣量，显示已拣超申请；直接 API 重复绑定可造成重复入账/并发脏数据。
- 整改：以“无 `returned=0` 的绑定”定义可拣；已拣量、状态更新、读模型、移动端统一加 `returned=0`；拣配时在标签锁内校验无有效绑定。
- 复验：拣配后部分签收只选部分标签，退回标签重新出现在可拣列表并可再次拣配，已拣量不重复计数；重复/并发调用不产生两条有效绑定。

### P0-14 缺货任务当前库存直接取自请求体（FR-SC-71、Q-08）
- 证据：`OperationalShortageModule.java:52-53` `currentQty = decimal(body,"currentQty",BigDecimal.ZERO)`，`:62-65` 参与建议量计算，`:79-86` 直接写入 `current_qty`；前端默认 `currentQty: 0` 并原样提交（`OperationalClosureView.vue:208,473-479`）；测试 `OperationalShortageModuleTest.java:42-70` 显式传入 `currentQty=3`。
- 影响：有权限用户可将当前量填 0 制造大额补货任务，或填高掩盖缺货；下限 `minQty` 仅落库不参与触发；列表展示的手工快照会误导业务。
- 整改：服务端按科室/商品/库房查 `inventory_balance.available_qty` 作为当前量（必要时含锁定），忽略或拒绝请求体值；明确 `minQty` 触发逻辑；补归属 ID 与权限校验。
- 复验：真实库存 100、请求传 `currentQty=0/minQty=10`，服务端按 100 计算且不生成（或补货量为 0）；无权限科室提交返回 403。

### P0-15 缺货智能分析口径包含非消耗负向事件与 reversed（FR-SC-72）
- 证据：`OperationalShortageModule.java:145-177` 只按 `qty_change < 0`、库房未删除有部门过滤，无 `event_type` 限制、无 reversed 排除、无 30 天下界；正确口径见 `DepartmentRequisitionSmartService.java:200-207`（限定 `department_consumption_out/quota_package_scan_out/high_value_billing_deduct` 并用 `NOT EXISTS ... status='reversed'`）。
- 影响：供应商退货、调拨、召回等负向事件被计作科室消耗，reversed 消耗重复计入，5/7/15/30 天推荐量系统性偏大；30 天外还会出现零推荐行。
- 整改：统一复用申领智能分析的事件口径与 reversed 排除，增加 30 天窗口下界；统一两套分析表写入结构（见 P1）。
- 复验：同库房构造 `supplier_return_out=100`、`department_consumption_out=50`、一条 reversed 消耗 30，5/7/15/30 天消耗都应只统计 50。

### P0-16 供应商退货不校验、不冲减结算（FR-SC-121、Q-11）
- 证据：`StockReturnService.java:102-116` 供应商退货创建即完成，`:126-145` 确认逻辑只针对科室退库，全文无 `settlement_bill` 查询/冲减；`V113__stock_returns.sql` 仅建退货表。
- 影响：已确认结算/已计费的高值耗材或定数包可被直接退供应商，库存减少但结算/应付不变，形成账实不符与虚增应付。
- 整改：明确财务规则：已结算/已计费禁止退供应商，或生成负向结算/红冲明细并审计；按商品/批次/唯一码/标签反查结算；补联动测试。
- 复验：已确认结算的高值唯一码退供应商应被拒或生成红冲、结算金额减少；未结算批次退货成功且结算不变。

## 三、其他整改项（P1/P2）

| 级别 | 范围/FR | 问题与证据 | 整改建议 |
| --- | --- | --- | --- |
| P1 | 收货 FR-SC-40 | 列表缺少库房与时间筛选，summary 在状态/分组条件追加前固定（`ReceivingOrderService.java:107-127,165-175`；`ReceivingAcceptanceView.vue:560-575`） | 增加库房/时间条件，并让 summary 与列表共用完整过滤；前端补控件 |
| P1 | 收货 FR-SC-44 | 批次效期必填未落实，生产批号/日期可空（`ReceivingOrderService.java:1092-1096,919-921`；`V1__core_schema.sql:407-442`）；无灭菌批号字段（`ReceivingItemRequest.java:5-15`） | 增加灭菌批号列与 Flyway 迁移；前后端必填校验；缺项拒绝保存 |
| P1 | 收货 FR-SC-45 | 请求、表、页面均无不合格原因字段（`ReceivingItemRequest.java:5-15`；`ReceivingAcceptanceView.vue:945-962`） | 增加不合格原因必填（不合格量>0 时）并展示 |
| P1 | 收货 FR-SC-47/AC-04 | 保存与审核超收按 `qualifiedQuantity` 汇总，收货 12/合格 10/不合格 2 可绕过剩余 10 的校验（`ReceivingOrderService.java:689-694,955-961`） | 同时校验 `quantity ≤ 剩余量`；错误信息带可收量；补用例 |
| P1 | 收货 FR-SC-46/AC-06 | UDI 按合格量判断整件，2 收 1 合格 1 不合格可配 1 个 UDI；同单多行重复 UDI 仅在数据库唯一键报错 500（`ReceivingOrderService.java:735-748`；`V21__udi_traceability.sql:24`） | 明确“数量”口径；保存即做数量与单内去重校验；捕获唯一键冲突转业务错误 |
| P1 | 收货 Q-30 | 收货权限仅校验功能码，无数据范围（`ReceivingPermissionGuard.java:19-35`，`ReceivingOrderService` 的 list/detail/action/options 均未调用范围服务） | 按库房部门/创建人等追加范围谓词；详情越权返回 403 |
| P1 | 收货 FR-SC-47 | 供应商/库房停用后草稿仍可见，但审核/拒收主查询因 JOIN 过滤查不到单，抛 `EmptyResultDataAccessException` 返回 500（`ReceivingOrderService.java:366-368`；`GlobalExceptionHandler.java:69-74`） | 查询与业务校验分离，允许拒收历史草稿，审核返回明确业务错误 |
| P2 | 收货 FR-SC-41/49 | 采购明细接口缺 `productId/minPurchaseQty/isHighValue` 等字段（`ReceivingOrderService.java:575-600`） | 补齐字段，支持前端倍数与 UDI 提示 |
| P2 | 收货 FR-SC-47 | 二级/三级库收货时实际入库的一级库未校验 `receiving_enabled`（`ReceivingOrderService.java:852-875`） | 在 resolveReceiptWarehouse 或审核前校验实际入库库房收货能力 |
| P2 | 收货 界面 | 创建/编辑时强制 `isAgent: undefined`，表单字段永不提交（`useReceivingOrderCreateActions.ts:51-53,73`） | 确认是否仍需代收货标记；保留则正常提交，废弃则清理 |
| P2 | 采购 FR-SC-10 | 需求录入缺“期望到货”字段（`PurchaseManagementView.vue:1404-1540`；`PurchaseOrderService.java:451-457`；`V1__core_schema.sql:359-377`） | 新增 Flyway 列、接口与表单；明确生成订单时沿用需求日期还是 +7 |
| P1 | 采购 FR-SC-14 | 需求查询无时间筛选，关键词仅匹配商品名；列表不返回备注/分析来源，无法追溯建议量（`PurchaseOrderService.java:281-297,324-342`；`usePurchaseManagement.ts:98-100`） | 增加 `create_time` 区间、编码/规格关键词；返回备注与分析单号/来源 |
| P1 | 采购 FR-SC-03 | 分析转需求只校验已提交的调整项，未要求覆盖全部分析明细；遗漏行在分析单标记 `demand_created` 后丢失（`PurchaseOrderService.java:381-407,436-443,460-466`） | 先锁并读取全部分析明细，要求提交集合完整一致；补部分提交拒绝用例 |
| P1 | 采购 FR-SC-30 | 手工建单可传 `plan/demand` 来源但不写/不校验 `source_plan_id/source_demand_no`（`PurchaseOrderService.java:956-966,226-242`；`PurchaseOrderRequest.java:5-11`） | 来源由服务端按关联单据推导，禁止客户端伪造；必要字段落库 |
| P1 | 采购 FR-SC-37 | 订单明细级履约进度缺少已收量/剩余量/百分比展示（`PurchaseOrderService.java:189-209`；`PurchaseManagementView.vue:449-462,1263-1314`） | 明细返回进度字段并在列表/详情展示 |
| P1 | 采购 Q-30 | 订单动作与备注未做订单数据范围校验（`PurchaseOrderService.java:251-277`；`PurchasePermissionGuard.java:37-53`） | 所有动作/备注/附件写操作复用 `requireOrderScope` |
| P1 | 采购 §5.5/§5.7 | 状态条件更新未检查影响行数，异常时静默成功或重复动作返回错误而非幂等（`PurchaseFlowCommandRunner.java:65-75`；`PurchaseOrderService.java:103-109,460-466`） | 校验 `updated==1`；明确重复审批/动作的幂等语义 |
| P2 | 采购 FR-SC-02 | 分析弹窗无行勾选，默认汇总全部 `recommendedQty>0` 行（`PurchaseManagementView.vue:1129-1210`；`usePurchaseManagement.ts:504-536`） | 增加勾选列，只提交选中行；后端允许显式未选行按 0 处理 |
| P2 | 采购 FR-SC-03/38 | 建议量输入未限制整数/最小采购量倍数（`PurchaseManagementView.vue:1182-1188`；`usePurchaseManagement.ts:488-495`） | 输入按商品最小采购量校验并提示 |
| P2 | 采购 审计追溯 | 需求创建/转订单审计 `biz_id` 使用单号数字，而审批使用真实 `demand_id`（`PurchaseOrderService.java:469,582,993-999`） | 统一使用需求 ID，或全链路统一按单号并修订约定 |
| P2 | 采购 建单数据 | 手工建单可空单价/任意单位且备注被丢弃（`PurchaseOrderService.java:222-224,802-811`；`PurchaseOrderRequest.java:5-11`；`PurchaseManagementView.vue:1595-1598`） | 校验单价非负与单位合法；请求和落库补 `remark` |
| P2 | 采购 附件安全 | 扩展名取用户文件名、MIME 映射不全、内联返回无 nosniff（`PurchaseOrderAttachmentService.java:115-118,131-153`） | 服务器生成文件名、扩展名白名单、`X-Content-Type-Options: nosniff`、下载受订单范围约束 |
| P2 | 采购 列表 | 列表 summary 仅叠加数据范围，未应用筛选条件（`PurchaseOrderService.java:144-155`） | summary 与列表使用同一过滤条件 |
| P1 | 库存 FR-SC-51 | 余额行只返回合计数量，缺锁定/隔离/定数包内数量；summary 缺定数包内数量与在途（`InventoryService.java:147-160,172-177`；`InventoryWorkbenchView.vue:714-728`） | 输出 available/locked/isolated/quotaPackageQty 及合计，前端增列 |
| P1 | 库存 FR-SC-52 | 金额按 `p.purchase_price` 目录价而非批次单价，summary 无金额（`InventoryService.java:151-153,79-80,172-177`） | 按 `inventory_balance.batch_id` 关联批次单价计算，补 summary 金额 |
| P1 | 库存 FR-SC-53 | 定数包库存按库房+模板+商品汇总，缺包号/状态/来源批次（`InventoryService.java:238-242,194`；`InventoryWorkbenchView.vue:1100-1128`） | 增加按 `quota_package_label` 的逐包视图与来源批次信息 |
| P1 | 库存 FR-SC-55 | 批次查询跨仓 `SUM` 合并、无数据范围，前端未接入（`InventoryService.java:360-394`；`InventoryWorkbenchView.vue:197-202`） | 按库房展开分布与三量，追加范围，并接入批次选择器 |
| P1 | 库存 FR-SC-60 | 流水前端筛选对象缺 `eventNo`、`sourceBizType`（`InventoryEventLedger.vue:111-115,268-313`） | 后端已支持，补前端控件与参数 |
| P1 | 库存 FR-SC-62 | 流水详情无变动前数量、操作人姓名与追溯关联数展示（`InventoryEventService.java:63-88`；`InventoryEventQueryService.java:63-89,100-118`；`InventoryEventLedger.vue:535-548`） | 详情返回 `qtyBefore`（或增加快照列）、操作人姓名；前端展示前后数量/操作人/traceCount |
| P1 | 库存 FR-SC-110 | 动态盘前端无入口，`findBalance` 取余额未限定主余额/启用/范围（`InventoryService.java:398,734-746`；`frontend/src/api/inventory.ts:209-210` 无页面调用） | 增加动态盘入口；按库房+商品+批次汇总主余额并校验归属 |
| P1 | 库存 FR-SC-111/114 | 范围盘盈来源批次由余额 UNION 历史事件决定，历史多批次会拒绝、历史单批次已清零仍可承接（`InventoryService.java:677-683`） | 仅按当前库存>0 的批次判断唯一来源；无现存批次应拒绝并要求登记 |
| P2 | 库存 FR-SC-61 | `quota_pack_in` 标签为“打包出库”，PRD 为“打包入库”；额外存在 `primary_out`（`InventoryTransactionType.java:10,14`） | 修正文案；确认 `primary_out` 去留并同步 PRD/测试 |
| P2 | 库存 FR-SC-61/64 | 历史事件回填仅显式映射少数字段，其余按层级/正负号兜底，历史退货/调价/盘点类型可能误归类（`V77__immutable_inventory_ledger.sql:62-73`） | 补回填分支或标记待人工确认 |
| P2 | 库存 日结 | `DailyInventorySummaryService` 未归类 `tertiary_in`，三级库日结入库遗漏（`DailyInventorySummaryService.java:18-27`；`OperationalConsumptionModule.java:148`） | 评估并纳入入库类别，补日结用例 |
| P2 | 库存 注释 | 多处注释与真实口径相反（差异符号、目录价、盘盈来源批次）（`InventoryService.java:79-80,429,525,545,570,670`） | 随代码修复同步更正 |
| P2 | 库存 盘点审批 | 盘点审批未传库房部门/创建人（`InventoryService.java:661`）；若配置按科室/负责人审批将无法匹配 | 传入实际归属，补审批流测试 |
| P1 | 申领/配送 FR-SC-81 | 前端散货拣配按批次展开但只提交总数量，后端按 FEFO 自动扣批，所选批次无效（`OperationalClosureView.vue:1038-1057`；`OperationalDeliveryModule.java:253-300`） | 入参支持逐批次数量；若保留自动选批需调整 UI 说明 |
| P1 | 申领 FR-SC-95/98 | 审批通过时不复查目录可用性、商品启停与跨院区授权（`OperationalRequisitionModule.java:205-245`；创建校验 `:111,353,373`；`RequisitionRoute.lock` 仅校验路线/授权） | 审批事务内复用创建校验，失败给具体原因 |
| P1 | 申领 FR-SC-97 | 详情无审批量/百分比，列表列 `fulfillProgress` 后端未返回（`OperationalClosureReadModel.java:272-321`；`DepartmentRequisitionView.vue:774,1705-1712`） | 输出审批量、剩余量与百分比，修正列表列 |
| P2 | 申领 FR-SC-91 | 目录按 `dept_name` 过滤，依赖库房归属兜底（`QuotaTemplateService.java:257,342,360`） | 改为按 `dept_id` 或目标库房归属过滤 |
| P2 | 申领 Q-30/Q-43/Q-42 | 动作权限粒度粗；桌面历史不校验当前路线而移动端用 `MOBILE_ELIGIBLE`；来源库按名称比对仍在（`OperationalDeliveryModule.java:226-228,534-536`；`MobilePickingRepository.java:44,88`） | 明确权限/历史口径；来源库改按 ID 比对 |
| P1 | 消耗 FR-SC-106 | 消耗列表 SQL 无任何筛选，无结算单号/状态关联（`OperationalClosureReadModel.java:183-225,397-443`；`OperationalClosureView.vue:569-572`） | 增加单号/科室/商品/时间/状态筛选并返回结算信息 |
| P1 | 消耗 FR-SC-116 | 定数包扫码消耗接口无 `operationId`，重复扫码报状态错误而非幂等返回（`QuotaPackageTraceFlowService.java:193-205`；`QuotaPackageTraceController.java:25-33`） | 增加 `operationId` 并写 `operation_id` 唯一键，复用幂等逻辑 |
| P1 | 消耗 FR-SC-116 并发 | `DuplicateKeyException` 后同事务重查在 MySQL 默认 REPEATABLE READ 下可能读不到并发已提交原单（`OperationalConsumptionModule.java:73-76,121-125`） | 使用 READ_COMMITTED 或独立事务按唯一键重查；补真实并发测试 |
| P1 | 消耗 FR-SC-100 | 扫码解析不返回批次/可用量/效期，不支持普通商品码（`OperationalConsumptionModule.java:370-419`；`OperationalClosureView.vue:1110-1142`） | 返回候选批次/可用量并支持商品码；前端展示 |
| P2 | 消耗 FR-SC-102/104 | 定数包消耗明细金额按批次单价汇总，PRD 要求按包结算价折算（`QuotaPackageTraceFlowService.java:227,232-239`；`QuotaPackagePricingService.java:258-316`） | 确认成本/结算双口径或按 PRD 调整 |
| P2 | 消耗 FR-SC-109 | 多三级库科室定数包扫码无法指定目标（`QuotaPackageTraceFlowService.java:267-284`） | 接口增加可选 `tertiaryWarehouseId` 并校验归属 |
| P2 | 消耗 高值计费 | 幂等响应不含金额；重放省略 `quantity` 被判定内容不一致（`OperationalHighValueModule.java:282-294`；`OperationalCommandRequests.java:105-111`） | 幂等响应返回原金额；仅比对非空字段 |
| P2 | 消耗 审计 | 消耗创建与定数包扫码无审计日志（`OperationalConsumptionModule.java:69-162`；`QuotaPackageTraceFlowService.java:170-265`） | 补审计记录（操作人、单号、数量金额） |
| P2 | 消耗 口径 | 反消耗拦截任何关联发票，PRD 仅要求“未关联已核验发票”（`OperationalConsumptionModule.java:241-242`）；高值计费允许 `in_stock/requisitioned` 而 AC-13 写 `signed`（`OperationalHighValueModule.java:104,176-205`）；扣减按 FEFO 而非 FIFO（`InventoryMovementService.java:89,222`）；高值转移明细未写 `tertiary_in_event_id`（`OperationalConsumptionModule.java:476-498`） | 逐项确认口径，统一 PRD 与实现 |
| P1 | 缺货 FR-SC-70 | 缺货列表缺商品/状态/时间筛选，库房筛选未传给后端（`OperationalClosureReadModel.java:427-438`；`OperationalClosureView.vue:725-728,2346-2353`） | 增加后端条件与前端控件，传库房参数 |
| P1 | 缺货 FR-SC-74/Q-09 | 概览计数未按数据范围过滤，任务无关闭/完成写入路径（`OperationalClosureReadModel.java:54`；`OperationalShortageModule.java:79-86`） | 概览复用范围；增加任务关闭/取消生命周期并补测试 |
| P1 | 缺货 FR-SC-70/71 | 补货任务仅存科室/商品名称，无稳定 ID 与库房；按名称反查 `dept_id`，重名/改名会丢失隔离（`V5__runtime_schema.sql:52-66`；`OperationalClosureReadModel.java:404-406,439`） | 表增加 `dept_id/product_id/warehouse_id` 并回填，列表按 ID 过滤 |
| P1 | 缺货 FR-SC-72/73 | 缺货分析与申领分析共用表但缺货写入缺 `dept_id/warehouse_id/source_warehouse_id/created_by` 和明细 ID，导致无法被申领生成接口接受（`OperationalShortageModule.java:209-243`；`V75__unify_department_requisition_modes.sql:6-25`；`DepartmentRequisitionSmartService.java:84-95,100-112`） | 统一分析写入服务，补全字段；缺货页转申领复用申领生成逻辑 |
| P1 | 退货 FR-SC-120/125、Q-30 | 退货确认/队列按来源科室范围，中心库人员可能无法确认其他科室退库；选项返回全部中心库/供应商（`StockReturnService.java:122-145,186-206,237-259`；`RbacAuthorizationService.java:129-132`） | 增加中心库/院区维度授权；选项按授权过滤 |
| P2 | 缺货 FR-SC-71 | 手工生成任务无查重/幂等，重复点击产生多条待补货任务（`OperationalShortageModule.java:79-86`；`V5__runtime_schema.sql:52-66`） | 增加待处理任务唯一约束或服务端查重 |
| P2 | 缺货 FR-SC-74/Q-30 | 概览各计数与退货候选选项未按数据范围过滤（`OperationalClosureReadModel.java:52-70`；`OperationalShortageModule.java:100-105`；`StockReturnService.java:237-259`） | 统一按用户范围过滤 |
| P2 | 退货 FR-SC-122 | 供应商退货候选未排除过期批次（`StockReturnService.java:131-163`） | 与产品确认过期批次能否退供应商，并在候选/提交处约束 |

## 四、PRD 覆盖矩阵

| FR-SC | 结论 | 证据/缺口 |
| --- | --- | --- |
| 01 补货分析 | 部分符合 | 周期与公式正确（`PurchaseOrderService.java:1096-1102,731-738,1012-1038`），但推荐量取整错误（P0-04） |
| 02 生成需求 | 部分符合 | 分析行勾选缺失、全量合并提交（`usePurchaseManagement.ts:504-536`）；取整导致转需求失败（P0-04） |
| 03 调整量 | 部分符合 | 调整回写存在，但未要求覆盖全部分析明细（`PurchaseOrderService.java:381-407,436-443`） |
| 10 需求录入 | 部分符合 | 草稿可创建；缺“期望到货”字段（P1） |
| 11 提交审核 | 符合 | `PurchaseFlowRules.java:31-38`；数量按最小采购量倍数校验（`PurchaseOrderService.java:420-434`） |
| 12 审核 | 符合 | `PurchaseFlowCommandRunner.java:81-112`；P2 影响行数未校验 |
| 13 转计划 | 不符合 | 无计划生成，需求审批后直接建订单（P0-01） |
| 14 需求查询 | 部分符合 | 无时间筛选、关键词仅商品名、无来源字段（`PurchaseOrderService.java:281-297,324-342`） |
| 20 生成混合计划 | 不符合 | 无 `/plans` 接口/服务（P0-01） |
| 21 逐条配送商 | 不符合 | 无对应端点（P0-01） |
| 22 计划审批 | 不符合 | `plan-approval` 被 V121 禁用（`V121__purchase_demand_direct_orders.sql:22-24`） |
| 23 自动拆单 | 不符合 | 只有需求→订单拆单（`PurchaseOrderService.java:510-583`），无计划拆单 |
| 24 计划执行 | 不符合 | 无 `executed`/`orderNos` 与幂等执行（P0-01） |
| 25 历史兼容 | 不符合 | V121 仅迁移历史，无旧计划再执行接口（P0-01） |
| 30 手工建单 | 部分符合 | 来源枚举/明细/校验存在；来源可伪造（P1） |
| 31 订单修改 | 符合 | 草稿状态校验与动作权限存在 |
| 32 提交审批 | 部分符合 | 审批流非管理员不可用（P0-02） |
| 33 审核 | 符合 | 审批流/驳回/留痕已有；受 P0-02 影响实际管理员外不可用 |
| 34 发送/关闭 | 符合 | 状态规则与必填原因实现 |
| 35 作废 | 部分符合 | 未校验已收货量（P0-03） |
| 36 跟踪/备注/附件 | 基本符合 | 功能存在；附件安全需加固（P2） |
| 37 履约进度 | 部分符合 | 订单级有，明细级缺（P1） |
| 38 数量校验 | 符合 | 创建/转订单校验倍数（`PurchaseOrderService.java:430,533`） |
| 40 收货列表 | 部分符合 | 缺库房/时间筛选，summary 口径不一致（P1） |
| 41 采购收货 | 不符合 | 后端支持，前端无选择器（P0-06） |
| 42 临时收货 | 符合 | 不带采购单、不纳入 MCP（`ReceivingOrderService.java:1053-1060`；`McpPhase2Source.java:21,52`） |
| 43 MCP 草稿 | 符合 | 源标识/幂等/草稿占用已实现（`McpSupplyReceiver.java:58-93`） |
| 44 批次效期 | 不符合 | 必填与灭菌批号缺失（P1） |
| 45 合格/不合格 | 部分符合 | 数量关系校验存在；不合格原因缺失（P1） |
| 46 UDI/唯一码 | 部分符合 | 按合格量校验、预检不全（P1） |
| 47 审核入库 | 部分符合 | 主流程与事务正确；商品启停未复核（P0-05） |
| 48 拒收 | 符合 | 手动拒收/全部不合格自动转拒收（`ReceivingOrderService.java:378-390,422-433,624-630`） |
| 49 最小采购量倍数 | 符合 | 保存与审核均校验（`:632-640,903-912`） |
| 50 余额筛选/分页 | 符合 | `InventoryService.java:89-94,143-145,169` |
| 51 三量与定数包内数量 | 不符合 | 行缺三量与定数包内数量，summary 缺字段（P1） |
| 52 金额按批次单价 | 不符合 | 使用目录采购价且 summary 无金额（P1） |
| 53 定数包库存视图 | 不符合 | 按模板汇总，缺按包明细（P1） |
| 54 唯一码库存视图 | 符合 | `InventoryService.java:294-358` |
| 55 批次查询 | 不符合 | 跨仓合并、无范围、前端未接入（P1） |
| 60 流水筛选 | 部分符合 | 后端全字段，前端缺事件号/业务类型（P1） |
| 61 交易类型 | 部分符合 | 类型基本齐全；标签/额外类型/历史归类问题（P2） |
| 62 事件详情 | 不符合 | 缺变动前数量、操作人姓名，追溯数未展示（P1） |
| 63 汇总口径 | 符合 | `InventoryEventQueryService.java:185-194` |
| 64 快照来源 | 符合 | captured/legacy_backfill 已实现（附 P2 历史归类） |
| 70 缺货列表 | 部分符合 | 缺商品/状态/时间筛选，库房未传（P1） |
| 71 手工生成缺货 | 部分符合 | 当前库存取请求体（P0-14）；无幂等/ID（P1/P2） |
| 72 智能补货分析 | 不符合 | 统计全部负向事件、未排除 reversed（P0-15） |
| 73 分析转申领 | 部分符合 | 申领页满足；缺货页分析不可转申领（P1） |
| 74 缺货概览 | 部分符合 | 无范围、无关闭接口（P1） |
| 80 待拣申领 | 符合 | `OperationalDeliveryModule.java:304`；受 P0-13 计数影响 |
| 81 散货拣配 | 部分符合 | 总量预占/FEFO 自动选批；前端批次选择无效（P1） |
| 82 定数包拣配 | 部分符合 | 主流程实现；退回标签不能再拣（P0-13） |
| 83 高值唯一码拣配 | 符合 | `OperationalDeliveryModule.java:104-169` |
| 84 拣配记录查询 | 符合 | `OperationalClosureReadModel.java:566`；前端 `PickingRecordsView.vue:140-191` |
| 85 签收账务 | 部分符合 | 召回/隔离库存仍可签收（P0-12） |
| 86 签收幂等 | 符合 | 条件更新 + 重复返回（`OperationalDeliveryModule.java:598` 起）；有回归/并发测试 |
| 87 部分拣配累计 | 符合 | 超拣与状态推进实现；受 P0-13 计数影响 |
| 88 科室退货确认 | 符合 | `StockReturnService.java:249-262` |
| 89 召回确认 | 符合 | `OperationalRiskModule.java:222-291`；与配送预占脱节见 P0-12 |
| 90 历史优先加载目录 | 符合 | `DepartmentRequisitionView.vue:294-295,351-361` |
| 91 本科室目录 | 符合 | 目录按目标库房过滤；部门按名称匹配为 P2 |
| 92 申领类型字典 | 符合 | `OperationalRequisitionModule.java:95-99` |
| 93 三种明细混单 | 符合 | `OperationalRequisitionModule.java:117-129,159-163` |
| 94 提交生成 SL 单 | 符合 | 提交即 `pending_approval`（`OperationalRequisitionModule.java:141,173`） |
| 95 审批 | 部分符合 | 可调量/驳回/已拣量保护存在；审批不复查目录/商品/授权（P1） |
| 96 智能申领 | 符合 | `DepartmentRequisitionSmartService.java:48-49,81-82,161` |
| 97 履约进度 | 部分符合 | 详情缺审批量/百分比，列表字段为空（P1） |
| 98 跨院区可用性 | 部分符合 | 创建校验完整；审批未复查（P1） |
| 99 路线/目的库校验 | 符合 | `RequisitionRoute` 按 ID 固化与校验；来源库名称比对仍为口径项 |
| 100 扫码解析 | 部分符合 | 支持标签/唯一码；缺批次/可用量/商品码（P1） |
| 101 散货消耗 | 基本符合 | FEFO 扣减、隔离/过期排除（`OperationalConsumptionModule.java:139-160`；`InventoryMovementService.java:89-91`） |
| 102 定数包消耗 | 部分符合 | 整包按来源批次扣减；无 operationId、多三级库无法指定（P1/P2） |
| 103 高值消耗 | 不符合 | Web DTO 丢 patientNo/uniqueCodes 等，手工高值消耗不可用（P0-10） |
| 104 消耗单 | 符合 | XH 单、confirmed、明细追溯已实现；金额口径见 P2 |
| 105 反消耗 | 部分符合 | 前置校验与顺序完整；不回退三级库（P0-11） |
| 106 消耗查询 | 不符合 | 无筛选、无结算关联（P1） |
| 107 申领数量正整数 | 符合 | 创建/审批/拣配均校验（`OperationalRequisitionModule.java:412-417,266-271`） |
| 108 预占/部分签收 | 部分符合 | 预占与释放按数量/标签/唯一码实现；召回脱节与退回标签问题（P0-12/13） |
| 109 三级库转移/高值领用 | 部分符合 | 散货/定数包 `tertiary_in` 已写；高值转移事件与 `tertiary_in_event_id` 不一致（P0-11、P2） |
| 110 动态盘 | 部分符合 | 后端 createStocktaking 存在；前端无入口、findBalance 口径不严（P1） |
| 111 范围盘点 | 部分符合 | 范围映射/聚合预览存在；受保护库存不能调账、盘盈来源判定（P0-08、P1） |
| 112 差异方向 | 不符合（前端） | 后端 `actual-system` 正确，前端展示反向（P0-07） |
| 113 盘点审批流 | 满足 | `stocktaking-management/stocktaking-approval`（`InventoryService.java:661`）；未传部门/负责人（P2） |
| 114 调账事件与余额 | 部分符合 | 盘盈/盘亏事件与余额更新实现；受 P0-08/P1 影响 |
| 115 锁定禁止/快照校验 | 满足 | `InventoryService.java:594-601,618-624,658-660` |
| 116 消耗幂等 | 部分符合 | 服务层实现唯一键兜底；Web DTO 丢 operationId（P0-10），定数包扫码未接入（P1） |
| 120 科室退库 | 满足 | 预占→中心库确认转移（`StockReturnService.java:102-145`）；确认范围口径见 P1 |
| 121 供应商退货 | 部分符合 | 创建即完成；不校验/不冲减结算（P0-16） |
| 122 批次/唯一码/定数包选择 | 基本符合 | 候选校验较完整（`StockReturnService.java:131-232`）；过期批次口径待确认 |
| 123 requestKey 幂等 | 基本符合 | 32 位校验/唯一索引/冲突回查（`:45-50`；`V113__stock_returns.sql:1-7`）；未实测并发 |
| 124 取消释放预占 | 符合 | 仅 `pending_confirm` 可取消，逐条释放（`:148-165,458-467`） |
| 125 退货队列 | 符合 | 队列只取科室退库并按范围过滤（`:186-206`）；确认权限口径见 P1 |

## 五、PRD 已知问题复核

| Q | 结论 | 证据/说明 |
| --- | --- | --- |
| Q-08 补货口径 | 仍存在 | 采购分析按配送单出库（`PurchaseOrderService.java:700-722`）；缺货任务当前量取请求体（`OperationalShortageModule.java:53`）；缺货智能分析统计全部负向事件（`:145-177`）；申领分析用限定事件类型并排除 reversed（`DepartmentRequisitionSmartService.java:200-207`），四套口径不一致 |
| Q-09 缺货任务无法关闭 | 确认 | 只有 INSERT（`OperationalShortageModule.java:79-86`），统计 `status<>'closed'`（`OperationalClosureReadModel.java:54`），全仓无关闭 UPDATE/接口 |
| Q-10 审批不自动生成拣配/补货 | 与 PRD 一致 | `OperationalRequisitionModule.java:232-238` 只更新状态与审计；PRD 明确不自动生成，建议关闭 Q 或写明口径 |
| Q-11 供应商退货不衔接结算 | 确认 | `StockReturnService.java:102-116,126-145` 无 settlement 查询/冲减（P0-16） |
| Q-12 高值无退费红冲 | 确认 | 全仓无退费/红冲接口；`high_value_charge` 无退款状态（消耗审计核实） |
| Q-28 in_transit 无写入 | 确认 | `in_transit_qty` 仅被读取/汇总（`InventoryService.java:106,176`），无 UPDATE 写入路径 |
| Q-29 预留状态未使用 | 确认 | 申领流程只写 `pending_approval/approved/partial_picked/picked/rejected`（`OperationalRequisitionModule.java:141,232`；`OperationalDeliveryModule.java:1143-1172`），`draft/signed/cancelled` 无写入 |
| Q-30 权限/数据隔离不完整 | 确认 | 收货无范围（`ReceivingPermissionGuard.java:19-35`）、盘点/批次/调价无范围（`InventoryService.java:360-394,707-730`）、订单动作无范围（`PurchaseOrderService.java:251-277`）、概览/退货选项无范围（`OperationalClosureReadModel.java:54`；`StockReturnService.java:237-259`） |
| Q-31 盘点预览符号 | 确认仍存在 | 前端 `InventoryWorkbenchView.vue:73-77` 反向，后端正确（P0-07） |
| Q-42 来源库按名称比对 | 确认 | `OperationalDeliveryModule.java:226-228,534-536` 仍按名称；签收/路线校验按 ID |
| Q-43 授权撤销后任务可见性 | 确认 | 桌面历史查询不校验路线（`OperationalClosureReadModel.java:330-335`）；移动端用 `MOBILE_ELIGIBLE` 过滤（`MobilePickingRepository.java:44,88`） |
| Q-44 跨院区目录可用性 | 确认 | 目录查询不读 `campus_supply_grant`（`QuotaTemplateService.java:249-361`），创建由路线校验拦截，审批不复查（P1） |

## 六、验证范围和结果

- 文档校验：`npm run verify:prd` 通过（FR 302、Q 44、AC 40、基线 `V129__consumption_operation_id.sql`）。该命令只校验文档结构、计数与基线，不代表业务验收。
- 后端专项测试：在 `backend` 目录使用 JDK 17 与 Maven Wrapper 离线运行 19 个测试类，`BUILD SUCCESS`，`Tests run: 198, Failures: 0, Errors: 0, Skipped: 0`。命令要点：`$env:JAVA_HOME='D:\SPD-main\.tools\jdk-17'`；`.\mvnw.cmd -o "-DargLine=-javaagent:$HOME\.m2\repository\net\bytebuddy\byte-buddy-agent\1.17.8\byte-buddy-agent-1.17.8.jar" "-Dtest=ReceivingOrderServiceTest,PurchaseOrderServiceTest,PurchaseAuditRegressionTest,PurchaseFlowRulesTest,PurchaseFlowCommandRunnerTest,PurchaseDemandPaginationTest,PurchaseProductSelectionTest,PurchasePermissionGuardTest,OperationalDeliveryModuleTest,OperationalRequisitionModuleTest,OperationalConsumptionModuleTest,OperationalShortageModuleTest,InventoryServiceTest,InventoryMovementServiceTest,InventoryEventQueryServiceTest,InventoryTransactionTypeTest,DailyInventorySummaryServiceTest,DepartmentRequisitionSmartServiceTest,DeliverySigningRegressionTest" test`。
- 静态审计：收货、采购分析/需求/计划、采购订单、库存/流水/盘点、缺货/退货、申领/配送、消耗/反消耗共 7 个子域逐条核对代码、迁移、前端与测试；关键结论已人工复核（审批流部门范围、作废收货量、消耗 DTO、缺货当前量/分析 SQL、退回标签与召回预占等）。
- 未执行：真实 MySQL 并发/集成用例（`SPD_MYSQL_INTEGRATION_TESTS`、`SPD_AUDIT_MYSQL_TESTS`、`SPD_INVENTORY_QUERY_MYSQL_TESTS`、`SPD_PHASE3_REVIEW_TESTS` 均未启用）、浏览器端到端冒烟、财务对账及真实主数据停用后审核复验。这些路径的结论来自源码与现有测试覆盖，不应视为已实测通过。
- 已知限制：`target/jacoco.exec` 与当前 class 不匹配，未使用覆盖率结论；前端未运行构建（本次只改审计文档）；部分测试类使用 `OperatorContext.system()` 或直接调用 service，未覆盖 Web 层 DTO/审批流/数据范围。

## PRD 同步项

| 优先级 | 章节 | 问题 | 影响 | 建议 |
| --- | --- | --- | --- | --- |
| P0 | §4.4（PRD 716、737、744-757、785、791） | 采购计划（FR-SC-13、20~25）在 PRD 标注已实现，但代码 V121 已改为需求直转订单并禁用 plan-approval | 文档与实现矛盾，计划功能、接口与验收不可执行 | 产品确认：恢复计划全流程，或修订 PRD 功能、接口、状态与验收并清理遗留权限定义 |
| P0 | §4.4 收货验收（FR-SC-47、46；AC-04、AC-06） | AC-04/AC-06 的“数量”未区分收货量与合格量，代码按合格量校验，超收和高值 UDI 边界与文字不一致 | 验收用例与实现口径不同，可能放过不规范收货 | 明确定义并统一 PRD、AC 与代码：超收校验对象、UDI 数量对象、部分不合格记录规则 |
| P0 | §4.4 盘点（FR-SC-111、114） | FR-SC-111/114 将高值与定数包纳入范围盘点调账，但代码对受保护库存非零差异一律拒绝 | 范围盘点无法用于高值/定数包，需求与安全策略冲突 | 产品确认：支持追溯身份联动调账，或明确规定不含追溯身份库存并在界面与 PRD 中同步 |
| P0 | §4.4 收货（FR-SC-44） | FR-SC-44 要求灭菌批号及生产批号/日期必填，当前表结构与请求均无灭菌批号字段且日期允许为空 | 批次追溯与效期告警数据不完整 | 将必填范围写入 PRD 数据表并补 Flyway 迁移、前后端校验与测试 |
| P0 | §10.3 Q-11 | 供应商退货未校验/未冲减已确认结算 | 已结算耗材退货造成账实不符、应付虚增 | 明确财务规则：已结算禁止退供应商或生成红冲单据，更新 PRD 并补联动测试 |
| P1 | §10.3 Q-08 | 采购分析、缺货任务、缺货分析、申领分析存在多套补货口径 | 同商品建议量不一致，误导补货 | PRD 明确统一事件类型、reversed 排除、真实库存取数与时间窗口，代码统一实现 |
| P1 | §10.3 Q-09 | 缺货任务无关闭/完成状态写入 | 待补货任务持续累积，概览失真 | 补任务生命周期（完成/忽略/关闭）与统计口径，或明确永不关闭并调整统计 |
| P1 | §10.3 Q-28 | `in_transit_qty` 无任何业务写入路径 | 库存视图在途数量口径缺失 | 明确是否需要调拨在途：需要则补写入与展示，不需要则从 PRD 展示要求中删除 |
| P1 | §10.3 Q-12 | 高值耗材无退费红冲接口 | 已计费高值无法通过系统撤销 | 明确退费红冲业务范围与接口，或标注线下处理并同步 PRD |
| P1 | §10.3 Q-31 | 盘点差异方向在前端展示与后端/PRD相反 | 审批人误判盘盈盘亏 | 前端修复后复核并关闭 Q；PRD 保持“实盘-账面”定义 |
| P1 | 5.1 库存扣减 | PRD 写 FIFO，代码按有效期 FEFO 选批（`InventoryMovementService.java:89,222`） | 文档与业务实现不一致，审计/培训误导 | 确认采用 FEFO 并更新 PRD，或按 PRD 改回 FIFO |
| P1 | §4.4 流水（FR-SC-61） | `quota_pack_in` 标签为“打包出库”，且存在 PRD 未列的 `primary_out` | 流水展示含义相反、类型清单漂移 | 修正标签；确认 `primary_out` 去留并同步交易类型表与测试 |
| P1 | §4.5 高值计费（AC-13） | AC-13/§4.5.2 写唯一码为 `signed` 才可计费，代码允许 `signed/patient_bound/in_stock/requisitioned` 并写 consumed | 计费扣减边界可能扩大 | 确认允许计费的生命周期清单并同步 PRD/代码与用例 |
| P1 | §4.4 消耗（FR-SC-102、104） | PRD 定数包消耗按包结算价折算，代码消耗明细按批次成本价，结算时才按包价分摊 | 消耗页金额与结算金额不一致 | 确认采用成本+结算双列，或统一按包价折算并同步 PRD |
| P1 | §4.4 采购（FR-SC-10） | FR-SC-10 列出“期望到货”字段，但没有表结构与接口字段，需求生成订单固定 +7 天 | 字段定义与实现缺失，生成订单日期口径不清 | 明确字段是否必填、是否沿用需求日期生成预计到货，并同步数据模型与 PRD |
| P2 | §10.3 Q-30 | PRD Q-30 仍列“权限与数据隔离不完整”，代码在收货/盘点/批次/调价/订单动作/缺货概览/退货选项多处仍成立 | 越权查看或处理风险 | 将各模块的数据范围责任写入权限章节与验收，修复后逐项关闭 |
| P2 | §10.3 Q-42/Q-43/Q-44 | 来源库按名称比对、授权撤销后桌面历史仍可见/移动端历史消失、目录查询不体现跨院区授权 | 界面与权限口径不一致 | 明确来源库按 ID、历史可见性、跨院区可用性展示口径并写入 PRD |
| P2 | §10.3 Q-10/Q-29 | 申领审批不自动生成拣配/补货、预留状态未使用在 PRD 中仍标待确认 | 长期挂起，影响需求闭环判断 | 若现状即产品口径，在 PRD 中确认并关闭 Q；否则补实现 |
| P2 | §4.4 收货（FR-SC-40、41、44） | 收货前端无采购订单选择、库房/时间筛选、灭菌批号；摘要与筛选不一致等界面能力缺失 | 用户无法按 PRD 完成采购收货与查询 | 完成前端能力后按 PRD 验收场景补自动化测试，并同步任何口径调整 |

## 采购专项复核

1. **计划流程与 PRD 冲突（FR-SC-20～25）**。V121__purchase_demand_direct_orders.sql:5–24 保留历史计划关系，回退部分未履约需求并停用计划审批。system/service/ApprovalFlowService.java:52 隐藏该节点。PurchaseOrderService.java:554–579 从需求直接生成 approved 订单，需求置 ordered。当前没有独立计划编制、逐行分配、审批和执行入口。需先确认是否沿用 V121，再决定调整 PRD 或恢复流程。
2. **默认部门审批范围无法匹配订单（FR-SC-31～32）**。V12__approval_flow_settings.sql:53 设订单审批范围为 2（本科室），PurchaseFlowCommandRunner.java:62 传入空科室，system/service/ApprovalFlowGuard.java:87–103、214–228 对全局审批管理员放行，对部门范围要求非空科室。默认配置下普通审批人首次审批会找不到适用流程。自定义全院范围并满足步骤授权时不一定受影响。需定义订单归属并验证同科室、跨科室和多科室来源。未查询现场配置。
3. **已收货仍可作废（FR-SC-35 及第 783 行）**。PurchaseManagementView.vue:803–807 仅检查状态和权限。PurchaseFlowCommandRunner.java:55–61 传入已收量，但 PurchaseFlowRules.java:25、74–84 作废分支只看状态与原因。直接调用规则，approved 订单采购 10，已收 1 和 10 均返回 voided。sent 已被状态限制。应在事务内复核收货记录并同步限制界面。
4. **推荐采购量未按最小采购量进位（§4.4.1）**。PurchaseOrderService.java:1019–1025 调用 ReplenishmentSuggestionCalculator.java:26–31，仅向上取整到整数。直接调用计算器，缺口 11、最小采购量 10 得到 11，预期 20。生成需求时 PurchaseOrderService.java:430 的倍数校验会拒绝此建议。建议采购专用规则按缺口除以最小采购量向上取整后乘回，零缺口保持零，避免影响科室补货。

后两项使用 JDK 17 直接调用已编译规则类验证，未写入业务数据。前两项依据迁移与源码核对。

