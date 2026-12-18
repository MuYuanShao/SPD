# V131 采购订单归属与收货审批权限回归

2026-12-18 复核。2026-12-15 的收货权限补偿提案已归档，原候选 SQL 不进入 Flyway 目录。禁止在已有 V131 的环境中重放、替换同号脚本或修改迁移历史。

## 正式版本与验收范围

| 版本 | 实际职责 | 验收要点 |
| --- | --- | --- |
| [V76](../../backend/src/main/resources/db/migration/V76__secure_receiving_workflow.sql) | 在有效收货菜单下定义查看、创建、修改、审批和拒收权限 | 检查父菜单、动作类型与启用状态 |
| [V123](../../backend/src/main/resources/db/migration/V123__separate_operational_approval_permissions.sql) | 绑定审批员所需动作，移除采购员、库管员的收货审批和拒收权限 | 审批员有查看、审批和拒收权限，无创建和修改权限 |
| [V131](../../backend/src/main/resources/db/migration/V131__purchase_order_dept.sql) | 新增采购订单归属部门，按需求单、创建人顺序回填 | 检查列和迁移身份，比较角色授权、三个动作定义及审批流范围，验证重复执行零新增 |

旧环境若缺失 V76 所需父菜单或 V123 所需动作，先核查历史版本和当前角色差异。V131 不会补齐缺失权限。确需补偿时另行评审新的迁移与回退方案。隔离测试结论不能证明现有业务库已具备相同授权，也不授权执行 [V126 迁移](2026-12-15-v126-cutover-gates.md)。

## 独立验收

从仓库根目录运行 [隔离脚本](../../scripts/test-mobile-isolated.ps1)。需要 Windows、PowerShell 7、MySQL 8.4、JDK 17 和 Maven Wrapper。指定空闲的五位端口，禁止使用共享 MySQL84 的 3306 端口。

```powershell
pwsh -NoProfile -File scripts/test-mobile-isolated.ps1 -ReceivingApproval -Port 13316
```

[收货审批验收测试](../../backend/src/test/java/com/hospital/spd/supplychain/service/ReceivingApprovalMysqlAcceptanceTest.java) 默认关闭。脚本启动仅监听本机的临时实例，生成随机凭据并设置独立数据目录。测试核对端口、实例报告的数据目录及专用库名，先迁至 V130，比较单独执行 V131 前后差异，再迁至当前最新版本并校验。测试不删除历史权限来制造缺口。

| 场景 | 必须满足 |
| --- | --- |
| 审批员查看、审批、重复提交 | 首次审批入库 7 件，只产生一次批次与库存事件，重复审批被拒绝 |
| 拒收原因及终态 | 空白和空原因被拒绝，合法拒收有审计记录，不增加库存 |
| 职责分离 | 审批员不能创建或修改，采购员与库管员不能审批或拒收 |
| 科室隔离 | 跨科室查看、审批和拒收返回 HTTP 403，草稿和库存不变，同科室审批成功 |
| 禁止自审 | 创建人改为审批员后重新登录，仍不能审批或拒收自己的单据 |

验收完成后须核对 Maven 结果、测试库清理、临时进程退出及端口释放。失败时检查本轮日志与授权差异，严禁清理其他实例或把测试凭据、运行目录、回退包提交到 Git。
