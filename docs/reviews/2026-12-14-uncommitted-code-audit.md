# 本地与 CODEX 未提交代码审计

2026-12-14 · 工作区 `D:\SPD-main` · 只读审计

## 范围与方法

- 本地已提交代码：`main @ b9291cc`。
- 未提交改动：33 个已跟踪文件（后端 18、前端 3、测试 8、文档与脚本）+ 10 个新增未跟踪文件，包括 `CampusSupplyGrant*`、`CampusSupplyPolicy`、`RequisitionRoute`、V123/V125 迁移、`campusSupply.ts`、`CampusSupplyDialog.vue`。
- CODEX worktree：`output/catalog-push-worktree`（分支 `codex/catalog-product-edit`，HEAD `0695d05`，已被 main 包含），工作区干净，无未提交改动。
- 方法：逐文件 diff 审查、关键调用链阅读、聚焦单元测试（见文末）。PRD 基线按工作区事实描述（含未提交迁移 V123/V125）。

## 结论

未提交改动把“跨院区供货”从建议落成可执行路线：来源库、收货库、目录、拣配、签收与移动端共用 `RequisitionRoute` / `CampusSupplyPolicy` 的同一套 SQL 谓词，并以 `campus_supply_grant` 显式授权。默认仅同院区供货；跨院区仅限一级/中心库向科室库供货，必须命中有效期内授权。

主要风险：授权方向仅限一级库→科室库；目录不随授权扩展；授权撤销后移动端任务不可见；来源库按名称比对保存路线。

## 关键逻辑

1. **统一路线**：`RequisitionRoute` 提供来源库解析（同院区或授权）、路线锁定、移动端资格谓词；申领、智能申领、拣配、签收、移动端、定数包与收货库房建立全部复用它。
2. **显式授权**：`campus_supply_grant` 支持院区/科室/库房三级范围，含有效期与审批依据；同院区授权直接拒绝，时段重叠拒绝，撤销仅限未到期；状态派生 `生效中/未生效/已到期/已撤销/归属异常`。
3. **收货库房建立**：科室收货库房必须存在同院区供货一级/中心库或有效跨院区授权；非科室库绑定科室时必须与科室同院区。
4. **目录可用性**：取消中心库“跨院区可用”例外；空院区视为不可用；科室与库房院区必须一致。
5. **配送目的库**：新配送单写入 `spd_delivery_order.destination_warehouse_id`；签收时与申领收货库比对，不一致拒绝；拣配来源库必须等于申领保存的来源库。
6. **待办口径**：待审批目录侧边计数与待办列表使用同一可见性条件（节点资格、科室、数据范围、自审规则）。
7. **权限**：`/master-data/warehouses/supply-grants` 的查询、新增、撤销统一要求 `warehouse-location-management:authorize`；前端入口按该权限显示。
8. **移动端**：拣配与签收任务只展示路线有效记录；授权失效后未完成任务被拦截。

## 证据（主要文件）

- `backend/src/main/java/com/hospital/spd/supplychain/service/RequisitionRoute.java`（新增）
- `backend/src/main/java/com/hospital/spd/masterdata/service/CampusSupplyPolicy.java`（新增）
- `backend/src/main/java/com/hospital/spd/masterdata/service/CampusSupplyGrantService.java`（新增）
- `backend/src/main/java/com/hospital/spd/masterdata/CampusSupplyGrantController.java`（新增）
- `backend/src/main/resources/db/migration/V123__separate_operational_approval_permissions.sql`（新增）
- `backend/src/main/resources/db/migration/V125__campus_supply_authorization.sql`（新增）
- `backend/src/main/java/com/hospital/spd/supplychain/service/OperationalRequisitionModule.java`、`OperationalDeliveryModule.java`、`DepartmentRequisitionSmartService.java`、`OperationalClosureReadModel.java`、`QuotaTemplateService.java`
- `backend/src/main/java/com/hospital/spd/masterdata/service/WarehouseDepartmentPolicy.java`、`WarehouseService.java`、`DepartmentWarehouseCatalogService.java`、`DepartmentService.java`、`ProductApprovalService.java`
- `backend/src/main/java/com/hospital/spd/mobile/MobileDeliveryRepository.java`、`MobilePickingRepository.java`
- `frontend/src/api/campusSupply.ts`、`frontend/src/components/master-data/CampusSupplyDialog.vue`、`DepartmentRequisitionView.vue`

## PRD 同步项

| 优先级 | 章节 | 问题 | 影响 | 建议 |
| --- | --- | --- | --- | --- |
| P1 | 4.2.5 | 跨院区授权仅覆盖一级/中心库向科室库供货，跨院区目录与反向共享未支持 | 部分跨院区业务场景无法配置 | 若需扩展，单独立项并先明确目录授权口径 |
| P1 | 4.4.6 | 拣配来源库按名称比对申领保存路线 | 同名库房可能误判来源库 | 改为按 warehouseId 比对 |
| P2 | 4.4.6 | 授权撤销或到期后，移动端与拣配列表不再显示相关任务 | 历史追溯需走后台查询 | 确认是否保留只读历史入口 |
| P1 | 4.2.4 | 目录可用性要求科室与库房同院区，跨院区授权不使目录行可用 | 跨院区申领的目录口径待确认 | 明确目录是否随授权扩展 |

## 验证

在 `backend` 目录执行（`JAVA_HOME` 指向 JDK 17）：

```powershell
.\mvnw.cmd "-Dtest=DepartmentServiceTest,ProductApprovalServiceTest,WarehouseServiceTest,WarehouseDepartmentAssignmentServiceTest,OperationalRequisitionModuleTest,OperationalDeliveryModuleTest,QuotaTemplateServiceTest" test
```

结果：141 项测试全部通过，构建成功。

未执行：真实 MySQL 并发/验收用例（需显式启用并写入清理数据）；浏览器冒烟（未改页面交互流程，仅新增授权弹窗与供货库下拉文案）。
