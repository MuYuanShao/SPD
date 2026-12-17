# Claude 项目入口

项目共用规则、命令和验证要求见 [AGENTS.md](AGENTS.md)。按任务范围查阅相关资料。用户当前明确指令优先于技能说明，安全和权限边界仍适用。

## 领域补充

- 控制器返回 `ApiResponse`。库存流转包括入库、先进先出扣减、调整、调拨、隔离和加锁，并写入不可变库存事件。
- 高值耗材扣减前须收到并校验 HIS、麻醉或手术系统的计费数据。
- 科室申领按 AGENTS.md 限定为当前科室目录。旧说明中的“当前科室或库房”存在口径差异，未经确认不扩大目录范围。

## 运行与验证补充

- 本地后端管理命令为 `npm run backend:start`、`npm run backend:restart`、`npm run backend:status`、`npm run backend:stop`。
- 后端修改先运行专项测试，条件允许时再运行完整后端测试。库存或单据编号变更按风险提供并发验证结果。真实 MySQL 并发测试会写入和清理数据，仅显式启用。
- 前端构建后检查 `frontend/src` 中是否生成同名 `*.js` 或 `*.vue.js`。浏览器冒烟测试位于 `tests/e2e`。
- 测试脚本或临时命令启动的隔离/临时 `mysqld`（`--no-defaults` + 独立 `--datadir`）必须在测试结束前关闭：用 `try/finally` 兜底，按 `--datadir`/PID 确认归属后先 `mysqladmin ... shutdown`，约 10 秒未退出再只强杀自有 PID，并确认端口释放；严禁误停 3306 的 `MySQL84` 服务。细则见 [AGENTS.md](AGENTS.md) 的 “Temporary MySQL Test Instances”。

## 协作资料

- GitHub Issues 和 PRD 见 [问题跟踪](docs/agents/issue-tracker.md)。
- 五角色分诊见 [标签说明](docs/agents/triage-labels.md)。
- 领域术语与架构决策见 [领域文档](docs/agents/domain.md)。
