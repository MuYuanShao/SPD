# 116 项会议决议交互复核记录

主控 20261224，基线 416ed91 加本轮修复。对照 [116 项矩阵](v203-ui-matrix.md)。下表为用例数，各套件存在重叠。候选文件不等同逐项验收证据。

|范围|执行结果|边界|
|---|---|---|
|22 个模拟组件文件|100 通过，1 跳过|真实补货任务筛选、联动与分析重试需要相应数据，模拟弹窗通过|
|隔离后端扩展浏览器|66 通过，1 跳过|AI 补货问答跳过，参数审批和机构结算均通过|
|修改后固定冒烟及盘点|58 通过，3 跳过，另盘点 4 通过|固定环境缺上述两类审批结算数据和 AI 服务|
|财务修复|后端 30 通过，组件 6 例连续两轮通过|首轮曾出现列表加载超时，未稳定复现。构建通过，有分块警告|
|现有商品目录|14 条未删除商品与接口一致，8 条候选|低值采购和临时收货独立建单，异人审批后库存 7，库存事件 1，未逐件写入|

## 问题与跳过项

1. 第 79 项已修复。原单关联发票后，结算列表返回关联标志，申请冲销按钮禁用。后端申请和审批仍重新核查。真实数据库断言直接关联前后的状态，未单独实测分配关联与并发退费竞争。
2. 66 个入口首次 63 个正常加载，供应商和厂家入口跳转到合并页。定数包模板首轮加载不足，延长等待后查询、重置、新增弹窗通过。
3. 7 次操作延长等待仍未观察到请求。采购管理、召回隔离重置在代码中仅清空本地状态。库存管理、退货、字段选项重置及召回隔离、配置命中解释查询需再用有效筛选值核对。未将无请求计为失败。
4. 矩阵中至少一端未定位到直接候选测试的编号为 12、39、44、51、52、56、57、61、62、63、64、77、78、81、89、90、91、95、96、97、101、111、112、116。其余条目也未证明全部按钮、角色、状态和弹窗分支。
5. 第 48 项独立散件赋码暂缓，第 89 项等待供应商平台，第 116 项需现场外部接口。第 75 项待补列表显示前 100 条。未操作真实院内票款、库存或生产外部设备。

## 入口点击证据

首轮选取可见可用的同名首个按钮。下列请求只表示点击后观察到接口响应，弹窗只表示已打开。路由变化可能为旧入口重定向。未命中的控件没有计入。原始日志保存在本机 output 下的 116-catalog.log、116-retry.log、116-real.log、116-final-smoke.log、ui116.log、116-fin.log 和 116-credit-retry.log。

|入口|操作|观察结果|
|---|---|---|
|/features/pending-product-catalog|重置|接口响应|
|/features/pending-product-catalog|查询|接口响应|
|/features/pending-product-catalog|新增|弹窗打开|
|/features/hospital-product-catalog|重置|接口响应|
|/features/hospital-product-catalog|查询|接口响应|
|/features/hospital-product-catalog|新增|弹窗打开|
|/features/supplier-management|重置|路由变化|
|/features/manufacturer-management|重置|路由变化|
|/features/supplier-manufacturer-management|重置|接口响应|
|/features/supplier-manufacturer-management|查询|接口响应|
|/features/campus-management|重置|接口响应|
|/features/campus-management|查询|接口响应|
|/features/department-management|重置|接口响应|
|/features/department-management|查询|接口响应|
|/features/department-warehouse-catalog|重置|接口响应|
|/features/department-warehouse-catalog|查询|接口响应|
|/features/warehouse-location-management|重置|接口响应|
|/features/warehouse-location-management|查询|接口响应|
|/features/warehouse-location-management|新增|弹窗打开|
|/features/license-management|重置|接口响应|
|/features/license-management|查询|接口响应|
|/features/quota-label-unpack|查询|接口响应|
|/features/quota-package-events|查询|接口响应|
|/features/packable-loose-snapshot|查询|接口响应|
|/features/quota-safety-stock|查询|接口响应|
|/features/purchase-management|重置|待核|
|/features/purchase-management|查询|接口响应|
|/features/receiving-acceptance|重置|接口响应|
|/features/receiving-acceptance|查询|接口响应|
|/features/inventory-management|重置|待核|
|/features/inventory-management|查询|接口响应|
|/features/inventory-events|重置|接口响应|
|/features/inventory-events|查询|接口响应|
|/features/inventory-events|详情|弹窗打开|
|/features/replenishment-task|重置|接口响应|
|/features/replenishment-task|查询|接口响应|
|/features/picking-delivery|重置|接口响应|
|/features/picking-delivery|查询|接口响应|
|/features/stock-return|重置|待核|
|/features/picking-records|重置|接口响应|
|/features/picking-records|查询|接口响应|
|/features/department-requisition|重置|接口响应|
|/features/department-requisition|查询|接口响应|
|/features/udi-traceability|重置|接口响应|
|/features/udi-traceability|查询|接口响应|
|/features/high-value-consumables|重置|接口响应|
|/features/high-value-consumables|查询|接口响应|
|/features/cold-chain-monitoring|重置|接口响应|
|/features/cold-chain-monitoring|查询|接口响应|
|/features/recall-isolation|重置|待核|
|/features/recall-isolation|查询|待核|
|/features/settlement-reconciliation|重置|接口响应|
|/features/settlement-reconciliation|查询|接口响应|
|/features/settlement-reconciliation|财务冲销|弹窗打开|
|/features/invoice-management|重置|接口响应|
|/features/invoice-management|查询|接口响应|
|/features/operation-cockpit|刷新|接口响应|
|/features/spd-his-reconciliation-report|重置|接口响应|
|/features/spd-his-reconciliation-report|查询|接口响应|
|/features/supplier-delivery-ledger-report|重置|接口响应|
|/features/supplier-delivery-ledger-report|查询|接口响应|
|/features/centralized-procurement-progress-report|重置|接口响应|
|/features/centralized-procurement-progress-report|查询|接口响应|
|/features/inventory-movement-summary-report|重置|接口响应|
|/features/inventory-movement-summary-report|查询|接口响应|
|/features/inventory-product-detail-report|刷新|接口响应|
|/features/inventory-product-detail-report|重置|接口响应|
|/features/inventory-product-detail-report|查询|接口响应|
|/features/user-management|重置|接口响应|
|/features/user-management|查询|接口响应|
|/features/role-permission|重置|接口响应|
|/features/role-permission|查询|接口响应|
|/features/approval-flow-settings|重置|接口响应|
|/features/approval-flow-settings|查询|接口响应|
|/features/approval-flow-settings|刷新|接口响应|
|/features/system-config|重置|接口响应|
|/features/system-config|查询|接口响应|
|/features/system-config|计费成本归属|弹窗打开|
|/features/field-option-management|重置|待核|
|/features/config-hit-explanation|重置|接口响应|
|/features/config-hit-explanation|查询|待核|
|/features/audit-log|重置|接口响应|
|/features/audit-log|查询|接口响应|
|/features/audit-log|详情|弹窗打开|
|/features/shortage-reminder|重置|接口响应|
|/features/shortage-reminder|查询|接口响应|
|/features/picking-distribution|重置|接口响应|
|/features/picking-distribution|查询|接口响应|
|/features/red-flush-management|重置|接口响应|
|/features/red-flush-management|查询|接口响应|
|/features/supplier-detail-caliber|重置|接口响应|
|/features/supplier-detail-caliber|查询|接口响应|
|/features/supplier-detail-caliber|财务冲销|弹窗打开|
|/features/pda-offline-record|重置|接口响应|
|/features/pda-offline-record|查询|接口响应|
|/features/quota-template-maintenance|重置|接口响应|
|/features/quota-template-maintenance|查询|接口响应|
|/features/quota-template-maintenance|新增|弹窗打开|
