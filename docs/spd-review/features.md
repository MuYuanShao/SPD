# 前端功能清单与差距

静态核查了院内前端的功能目录、路由和代表性页面操作，抽查移动端源码。未登录运行，未验证按钮提交结果、实际授权菜单、接口或数据。下表中“未定位”仅限本仓库已查前端，不能据此判定后端或独立部署产品不存在。

## 入口与操作

路径除首页外均省略 `/features/`。入口来自 [功能目录](../../frontend/src/config/featureCatalog.ts#L134)，实际分发见 [路由](../../frontend/src/router/index.ts#L69)。冒号后是源码行号，页面文件相对 `frontend/src/views`，未注明子目录的业务页位于 `supply-chain/`。最后一列列出应补查或补建的能力。

| 业务 | 入口 | 已定位的页面操作或菜单证据 | 与会议目标的差距 |
|---|---|---|---|
| 首页 | `/`、`todo-tasks`、`stock-warning`、`settlement-exception`、`quick-entry` | 功能目录 141–176。首页工作台与运营驾驶舱分设入口 | 验证多角色去重、岗位布局切换、个人模板跨设备保存 |
| 准入与医院目录 | `pending-product-catalog`、`hospital-product-catalog` | 申请详情、商品详情及批量编辑入口见路由 69–104。master-data/ProductDetailView.vue:291 有收费、高值选项。MasterDataListView.vue:3396 提交启停申请 | 未定位独立的“停止采购／恢复采购”按钮。不能直接沿用整品停用，需保留库存消耗能力 |
| 企业、证照与组织 | `supplier-manufacturer-management`、`license-management`、`campus-management`、`department-management` | 供应商和厂家旧入口分别跳转至同一管理页的两个页签，见路由 111–116 | 核查换证勾选产品、企业授权隔离、供应商资料修正生成院内待办 |
| 仓库与补货 | `warehouse-location-management`、`department-warehouse-catalog`、`quota-safety-stock`、`replenishment-task` | QuotaPackageView.vue:694 起有定数安全量查询，OperationalClosureView.vue:5020 有生成任务 | 未定位库房“入库即消耗”和目录“补货策略”配置。核查三级库选择及自动消耗禁用消耗驱动补货 |
| 定数包 | `quota-template-maintenance`、`packing-task-confirmation`、`quota-label-unpack`、`quota-package-events`、`packable-loose-snapshot` | QuotaPackageView.vue:185、222、891 可选模板建任务、指定包数分配 | 核查自动任务待分配、缺料及部分分配、父子码、同批号限制、拆包自动签收 |
| 采购 | `purchase-management` | PurchaseManagementView.vue:566、783–801、1212 有新增采购、新增订单、提交、审批、复制订单、生成采购需求 | 需求池内形成审批单，勿重复建计划菜单。核查按供应商和仓库拆单、待补单及原价与执行价区分 |
| 供应商协同 | 院内供应商档案及供货台账不代表供应商门户 | 当前院内路由及视图未定位独立供应商登录与企业工作台 | 需确认独立项目交付位置。验收逐行接单、配送、调价已读、先确认后开票、异议、退货通知和跨企业越权拦截 |
| 到货验收 | `receiving-acceptance` | ReceivingAcceptanceView.vue:936–990 有拒收及整单拒收原因 | 核查多批次分次验收、UDI抽检异常转全检、待上架限制。未定位送货单 OCR 核对入口 |
| 库存与盘点 | `inventory-management`、`inventory-events`、`stocktaking-management` | InventoryWorkbenchView.vue:434、1257 有定数包库存查询。余额与交易流水独立入口见功能目录 392–402 | 未定位盲盘专用选项。验证盘点导出不泄漏账面量、库存占用穿透、库龄与结算属性区分。勿增加库存事件快照模块 |
| 科室申领 | `department-requisition` | DepartmentRequisitionView.vue:890、939、1398 历史查询、新增申领、提交申领 | 未定位独立目录外临时申领。保留常规申领仅取本科室有效目录，增加院内目录差集、审批及一次性授权 |
| 拣配与签收 | `picking-distribution`、`picking-records` | OperationalClosureView.vue:3159、3436 扫码拣选、确认拣配出库。移动端另见 [拣货](../../mobile/src/pickingFlow.ts) 和 [签收](../../mobile/src/signingFlow.ts) | 实测占用是否发生在每次扫码，验证超时不自动释放或签收、代签授权、拒收回库、部分签收 |
| 消耗与收费 | `department-consumption`、`reverse-consumption`、`high-value-consumables` | 功能目录 449、482、697。旧高值路径标题为收费耗材明细查询，路由 155–163 | 核验低值收费数据、独立成本归属及跨月退费。未定位手术备台单、跟台暂存页面 |
| 退换货 | `stock-return` | StockReturnView.vue:433–445 有“科室退库至中心库”“退货给供应商”选项 | 查验三级库能否只退至二级库。补查供应商扫码交接即扣库存、免费换货继承结算、退货不等待线上确认 |
| 追溯与召回 | `udi-traceability`、`recall-isolation` | 路由 195，OperationalClosureView.vue:2425 召回确认登记 | 核查跨供应商同批号排查、在途拦截。召回排除患者关联，独立追溯按权限展示 |
| 冷链及试剂 | `cold-chain-monitoring` | ColdChainMonitoringView.vue:232–248 可登记温度异常 | 未定位独立试剂开瓶管理。需检查模块开关、设备离线、试剂多效期和结算方式 |
| 财务 | `settlement-reconciliation`、`batch-price-adjustment`、`invoice-management`、`red-flush-management` | OperationalClosureView.vue:3813 结算明细导出，InvoiceManagementView.vue:275 登记发票 | 检查分院区或汇总互斥、供应商确认、发票多对多、原价冲销、反关账。未定位可选账期管理 |
| 运营与报表 | `operation-cockpit`、`spd-his-reconciliation-report`、`supplier-delivery-ledger-report`、`centralized-procurement-progress-report`、`inventory-movement-summary-report`、`inventory-product-detail-report` | operations/OperationCockpitView.vue:228–260 按月加载；功能目录 557–603 有专项报表 | 未定位独立订阅管理。核查动态组件、轮播、只读大屏、按接收者控制导出数据 |
| 权限、审批、参数 | `user-management`、`role-permission`、`approval-flow-settings`、`system-config`、`field-option-management`、`config-hit-explanation` | system/ 下 UserRoleManagementView.vue:551 新增用户，ApprovalFlowSettingsView.vue:491、629 新增审批流及步骤，SystemConfigView.vue:329 新增配置 | 未定位临时授权完整入口。检查角色绑定仓库范围、代理、自审限制、审批版本及参数变更预览 |
| 打印、审计及运维 | `print-template-settings`、`audit-log`、`pda-offline-record` | system/PrintTemplateSettingsView.vue:278、578 新建模板、添加字段，system/AuditLogView.vue:306 导出当前页 | 未定位定时任务管理中心。核查指定提醒、报错时间、重试、工作站绑定、隔离恢复审批。生产恢复不得提供普通网页直写操作 |

## 验证顺序

1. 先用不同医院、供应商、科室账号复查查询、穿透、打印和导出的数据边界，特别关注患者信息、价格与银行信息。
2. 再按同一张业务单核对页面、请求、数据库及反向操作，覆盖扫码重试、断线重连、跨期结算与部分退货。
3. 最后核验未启用模块不展示菜单且不启动专属任务。外部接口方式按现场沟通决定，本清单不预选协议或数据覆盖策略。
