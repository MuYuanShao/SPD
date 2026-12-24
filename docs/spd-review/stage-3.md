# 第三阶段｜逐项对照与运行验证

**后续补测见[真实 MySQL 业务闭环验证](mysql-closure.md)**。此前在受限环境中未能看到 MySQL 服务，后续在本机确认原有服务存在，另起隔离实例完成重点交易验证。下文保留首轮结果。

基线 4d93535。按[会议决议](decisions.md)逐条核查，编号与业务场景不是一一对应关系。已完成静态对照和分层测试，未完成真实数据库端到端验收。

## 逐项索引

- [1–40 基础资料、目录、定数包及采购](check-01.md)
- [41–76 配送、验收、库存及运营](check-41.md)
- [77–116 结算、质量、统计、权限及系统管理](check-77.md)

|核查结论|项数|解释|
|---|---:|---|
|冲突|5|发现与要求相反的代码路径，详见下表|
|部分|85|有相关实现，仍缺少整条要求的验收证据|
|尚未定位|25|合并表中“未定位”13 项和“未见证据”12 项。须核对其他入口和独立部署范围|
|现场确认|1|第 116 项按现场沟通处理，未展开接口方案|

## 优先处理的三组问题

|决议|已核实的行为|仍需验收|
|---|---|---|
|1、3、45|[批次创建](../../backend/src/main/java/com/hospital/spd/supplychain/service/ReceivingOrderService.java#L844)写入医院自有。直接调用结算点方法，低值非定数返回 purchase_in，低值定数返回 department_consumption，高值返回 actual_sale。普通散货存在提前结算路径。|寄售低值散货一级库入 100 支、二级库实签 60 支、重复签收。预期一级库零结算，二级库累计仅 60 支，剩余 40 支保留寄售属性。|
|13|[订单行取价](../../backend/src/main/java/com/hospital/spd/supplychain/service/ReceivingOrderService.java#L690)使用预估单价，经 737–745、856 行写入批次。原单保留旧价时存在库存沿用旧价的路径。|下单 10 元后审批调至 12 元，再分次到货。逐项核对原单 10 元、入库寄售库存 12 元及调价后消耗 12 元。|
|26|[来源校验](../../backend/src/main/java/com/hospital/spd/supplychain/service/PackingTaskService.java#L864)检查供应商、产权、结算方式。实测同供应商不同生产批号通过，异供应商被拒绝。|不同生产批号各 5 支，每包 10 支，完整流程应生成 0 包。补测同生产批号分次入库。核验历史来源仍可追溯。|

第 27 项手工建单路径会预占，尚未确认自动建单复用同一路径，因此归入部分。第 13 项按已下达原单留价的最终决定核对。

## 测试记录

|范围|通过|失败|说明|
|---|---:|---:|---|
|后端采购、调价、消耗、组包、收货、结算和退货|219|0|16 个测试类|
|后端库存、审批、供应商、库房、风险和统计等|209|0|21 个测试类|
|浏览器定数包及红冲|5|0|模拟接口|
|浏览器审批刷新及采购收货|10|0|模拟接口|
|浏览器收费查询|2|5|4 项 tbody 匹配到 3 个元素，1 项找不到精确名称“刷新”，快照显示“刷新数据”|
|浏览器库存流水及解包|0|5|1 项等待“高级筛选”，3 项等待带数字 2 的详情按钮，快照显示“更多”和“详情”。1 项点击解包时按钮脱离页面后超时|

后端两批均无跳过。现有测试包含对旧行为的断言，不能折算为决议通过率。浏览器失败应先按实际操作区定位，再核验查询、只读权限、流水明细和解包备注。未修改原测试，未将中断后的业务断言标为通过。失败记录保存在本机 output/phase3-review-03。

### 复现

在仓库根目录使用 PowerShell。首次 JVM 动态加载代理失败，终止后改为显式加载。JaCoCo 提示旧执行数据与部分现有类不匹配，未引用覆盖率。Vite 在沙箱内监听 1820 受限，浏览器测试在获准的本机环境执行。重跑时为输出目录使用新名称。

```powershell
$env:JAVA_HOME=(Resolve-Path .tools/jdk-17).Path; $m=(Get-ChildItem $HOME/.m2/wrapper -Recurse -Filter mvn.cmd | Select-Object -First 1).FullName; & $m -o -f backend/pom.xml "-Dtest=BatchPriceAdjustmentServiceTest,DepartmentRequisitionSmartServiceTest,HighValueTraceFlowServiceTest,OperationalConsumptionModuleTest,OperationalHighValueModuleTest,OperationalRequisitionModuleTest,OperationalSettlementModuleTest,PackingTaskServiceTest,PurchaseFlowRulesTest,PurchaseOrderServiceTest,PurchasePermissionGuardTest,PurchaseProductSelectionTest,QuotaPackagePricingServiceTest,ReceivingOrderServiceTest,SettlementPointServiceTest,StockReturnServiceTest" "-DargLine=-javaagent:$HOME/.m2/repository/net/bytebuddy/byte-buddy-agent/1.17.8/byte-buddy-agent-1.17.8.jar" test
$env:JAVA_HOME=(Resolve-Path .tools/jdk-17).Path; $m=(Get-ChildItem $HOME/.m2/wrapper -Recurse -Filter mvn.cmd | Select-Object -First 1).FullName; & $m -o -f backend/pom.xml "-Dtest=InventoryEventServiceTest,CatalogApprovalRouteServiceTest,DepartmentWarehouseCatalogServiceTest,ProductApprovalServiceTest,ProductApprovalSortTest,SupplierServiceTest,WarehouseDepartmentAssignmentServiceTest,WarehouseServiceTest,InventoryTransactionTypeTest,DailyInventorySummaryServiceTest,InventoryEventQueryServiceTest,InventoryMovementServiceTest,InventoryServiceTest,OperationalRiskModuleTest,OperationalShortageModuleTest,StocktakingScannerTest,ApprovalDocumentWorkflowTest,ApprovalFlowGuardTest,ApprovalFlowServiceTest,OperationCockpitServiceTest,OperationCockpitSnapshotServiceTest" "-DargLine=-javaagent:$HOME/.m2/repository/net/bytebuddy/byte-buddy-agent/1.17.8/byte-buddy-agent-1.17.8.jar" test
node node_modules/@playwright/test/cli.js test --config playwright.mock.config.ts quota-reversal.spec.ts quota-regression.spec.ts --workers=2 --output=output/phase3-review-02
node node_modules/@playwright/test/cli.js test --config playwright.mock.config.ts charge-detail-regression.spec.ts receiving-purchase-v213.spec.ts inventory-event-ledger.spec.ts catalog-approval-refresh.spec.ts --workers=2 --output=output/phase3-review-03
```

[方法验证程序](probes/LotProbe.java)使用上一批打包测试的类路径，直接执行现有方法，无数据库写入。固定第一来源为生产批号 A、供应商 1、5 支，第二来源也是 5 支。A/1、B/1 均通过，A/2 抛出 IllegalArgumentException。仅证明该方法的边界，不代表完整交易已放行。

```powershell
[xml]$r=Get-Content -Raw (Get-ChildItem backend/target/surefire-reports -Filter '*PackingTaskServiceTest.xml').FullName; $cp=($r.testsuite.properties.property | Where-Object name -eq 'java.class.path').value; & .tools/jdk-17/bin/java.exe -cp $cp docs/spd-review/probes/LotProbe.java
```

### 验收边界

当前环境未发现运行中的 mysqld 或 MySQL84 服务。本轮未启用需显式开启的真实 MySQL 并发测试，未向开发库写入模拟交易。后续按[验收清单](acceptance.md)优先核对上述三组场景的单据、库存和结算记录，再验证跨月、重复提交及权限边界。
