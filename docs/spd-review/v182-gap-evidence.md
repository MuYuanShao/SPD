# V182 原 64 项复验补充核查

核查范围为第 12、33、43、85、99、100、105、108、111、112 项。下表记录源代码和既有测试的覆盖边界，列出的测试名用于定位，实际执行结果由主回归记录。没有找到直接证据时保留待验状态。

|编号|已定位实现与可执行检查|仍需取得的验收证据|
|---|---|---|
|12|SupplierServiceTest.should_update_status_when_valid_request 覆盖供应商启停。ProductApprovalServiceTest.priceApprovalOnlyWritesPrices 核查院内调价写入。|从协同平台提交修正后核对院内待办和审核前后两套单价、注册证。未读时新价生效，阅读后留存人员与时间。现场联调暂缓。|
|33|InternalBillingMysqlTest 在实库验证绑定、患者冲突不扣库，成功回执仅扣库及结算一次，同流水重放及跨系统不同流水重复均无二次入账。|仍缺独立计费、推送模式切换和超时结果核实。外部接口按现场确定。|
|43|DeliveryOcrMysqlTest.reviewIsPersonalAndDoesNotCreateReceipt 验证识别复核。ReceivingBoundaryMysqlTest.multipleLotsPartialRejectionAndReplay 验证分批拒收与重放。ReceivingAcceptanceView 展示入库金额。|同笔配送保存原始随货单、统一配送单并按来源查回。使原单数量、发货量、验收入库量分别不同，验证三类金额独立，重放后金额不变。|
|85|FinancePaymentTermMysqlTest 在无账期时分两次登记 35.50 和 64.50，重放第二笔仍为两条共 100 元。|尚缺到期提醒，起算日和配置范围待确认。|
|99|DashboardWorkbenchService.todos 按权限各查采购、验收、申领一次。DashboardWorkbenchServiceTest.workbenchReturnsThirtyCalendarDaysAndNoSyntheticNotices 验证工作台部分返回。|同一人两角色同时可办一张单，核对明细与计数各一次。切换岗位后校验布局、可见范围和权限。|
|100|DashboardRealtimeView 每 6 秒轮播公告，OperationCockpitView 每秒更新时钟。DashboardWorkbenchMysqlTest.browserReadsRealDataWithoutChangingHomeComponents 覆盖首页读取。|大屏只读账号的查询、写入拒绝、跨屏轮播和数据自动重取。验证敏感数据在响应及画面均不可见。|
|105|V1 核心表含 sys_user 和 sys_user_role。AccountAndCampusMysqlAcceptanceTest.ordinaryAccountChangesPasswordAndCanOnlyLogInWithNewPassword 覆盖现有账号。|尚未定位独立人员建档入口。建档后分配岗位，不生成登录账号，验证不可登录及后续绑定账号。|
|108|ApprovalDocumentWorkflowTest.laterReviewerCannotSkipFirstStepAndDistinctVotesAreRequired 覆盖审批顺序。MobileReviewService 复核令牌针对配送操作。|同一业务审批在 PC 和移动端均可查询，两端同时提交仅推进一次并记录审批人。按业务关闭外部审批时仍可院内完成。|
|111|AuditLogQueryServiceTest.masksSensitiveFieldsRecursivelyBeforeReturningAuditPayload 和 detailAppliesOperatorDataScope 覆盖审计查询脱敏及范围。|用模拟报文核对关闭采集时无正文，开启后持久化加密、查看和导出权限、操作审计及日志不含凭据。|
|112|scripts/check-v182-restore-evidence.ps1 可核对演练输入与备份、恢复错误输出及校验结果。deploy/kylin-arm64/test-restore-guards.sh 覆盖部署恢复重试保护。|仅核对隔离演练及备份证据。独立授权、同人授权拒绝、无恢复前备份时阻止执行均待验，不执行生产恢复。|

## 补验结果

两批 Maven 专项分别通过 12 项、81 项，无失败或跳过。隔离库均已关闭。未修改正式库。表中第 100、105 项引用的历史测试不在本轮执行范围内。

- 第 34 项补验。LowValueRefundMysqlTest 分别覆盖已确认未开票、已核验发票、已付款且关账。原单 50 元，部分退费后净应付 35 元，全部退完为 0。原发票、付款和关账状态保留。仅验证院内记录，未办理外部退款或红票。
- 第 112 项补验。核对 V178 演练与升级前两份备份的 SHA-256，校验隔离恢复输入及 V182 校验日志，重复使用同一路径被拒绝。此脚本只读，不能代替生产恢复授权或执行拦截。
- 第 33、85、112 项已取得部分直接证据。第 12、43、99、100、105、108、111 项仍缺核心场景直接证据。10 项均保留开放状态。

## 五项优先事项开发复验（隔离库 V186）

以下结果更新前表的待验状态。现有 ISPD 已从 V182 升级至 V186，原有 185 张基础表行数未减少，库存及结算汇总一致。新版本使用 V184、V185、V186 三份迁移，独立计费复用现有表，因此没有 V183 迁移。

|编号|入口与本轮证据|边界|
|---|---|---|
|33|收费耗材明细 → 计费采集与补采。InternalBillingMysqlTest 验证院内计费按医院目录零售价、原库存成本结算，以及无效回执回滚和重放防重。|高值收费单件。后端 SPD_INTERNAL_BILLING_ENABLED 默认关闭。外部推送方式留现场。|
|43|收货验收。ReceivingBoundaryMysqlTest 验证双单号、原始与发货金额及部分拒收后实际入库金额。|每张收货单可手工成组登记一对单据，未覆盖影像、多单拆合和不同收货单重复录入同一原单。|
|85|发票管理 → 财务台账 → 选择发票。FinancePaymentTermMysqlTest 验证可选到期日、跨月提醒、清除、付清消除和空账期付款。|人工指定到期日。票面未付按已核验发票减已登记付款，退费冲销需复核。未设置供应商自动起算、外发消息。|
|99|首页待办。按权限各业务队列仅查一次，汇总及采购岗、验收岗、申领岗分别展示，保留数据范围。|业务队列筛选不改变登录角色，未支持自定义岗位布局。|
|105|用户管理 → 人员档案。StaffProfileMysqlTest 覆盖无账号建档、岗位登记、已有账号绑定解绑。|岗位不自动授权。|

联合 Maven 121 项通过，无跳过。浏览器子用例业务页面 59 项通过、1 跳过，配送 8 项通过。前端构建通过。未对五个新增入口逐一执行端到端点击验收。
