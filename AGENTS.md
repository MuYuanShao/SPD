# AGENTS.md

## Project Positioning

This repository is an in-hospital SPD supply chain management platform.
The frontend is Vue 3 + Vite + Element Plus. The backend is Spring Boot 3 + Java 17 + MySQL + Flyway.

Use the affected source and tests to understand existing behavior. Consult these references as needed:

- Business rules, inventory, billing or UDI — `CONTEXT.md`
- Naming and implementation conventions — `docs/code-standards.md`
- Module boundaries, APIs and dependencies — `docs/ARCHITECTURE.md`
- Schema changes — related Flyway migrations and affected data models
- Architectural decisions — relevant records in `docs/adr/`. Surface conflicts explicitly.

## Instruction Priority and Completion

The user's current explicit instructions take precedence over skill instructions, subject to applicable safety and permission boundaries. Use skills only for their stated purpose and stay within the requested scope.

Complete authorized work and applicable verification. Continue independent work when a step is blocked.

Confirm authorization before deletion, payment, external publication or irreversible actions. Commit or push only with user authorization.

## 通用开发约定

1. **按需讲解。** 用户要求了解项目，或复杂改动需要说明背景时，结合入口、主要流程和关键文件讲解。仅要求讲解或排查时，保持只读。
2. **澄清关键问题。** 先查阅现有代码、测试和文档。目标、范围和验收标准明确且已获授权时直接执行。只有缺失信息会影响结果或需要额外授权时才向用户确认，等待期间继续不依赖该决定的工作。
3. **说明方案取舍。** 沿用项目已有的可行做法。存在影响业务行为、数据安全或维护成本的重大取舍时，说明可行方案、影响和建议，待用户选定后再实施相关部分。已选定的方案无需重复确认。
4. **保护敏感信息。** 按任务范围检查凭据暴露、输入校验和访问控制。发现风险时说明影响，不展示密钥、凭据或敏感数据原文。已授权的修复可直接执行，超出范围的修复先征得确认。
5. **优先验证高风险场景。** 涉及生产或关键业务时，按严重程度列出可能的故障及影响，优先为后果最严重的场景编写并运行测试，标明尚未验证的风险。
6. **列明删除范围。** 清理疑似废弃的代码或文件前，列出候选项、判断依据和受影响的入口。仅删除用户已明确授权的项目，发现新增候选项时另行确认。
7. **交代结果。** 说明实际改动、验证方法和结果、未验证项及原因、重要假设和遗留问题。如需用户复核，给出具体入口和预期行为。

## Common Commands

Frontend:

```powershell
npm --prefix frontend run build
npm run dev:frontend
```

Backend:

```powershell
mvn -f backend/pom.xml test
mvn -f backend/pom.xml spring-boot:run
```

Root verification commands:

```powershell
npm run build:frontend
npm run build:backend
npm run verify:release
npm run verify:prd
npm run test:smoke:business-ui
```

One-click startup and offline deployment packaging:

```powershell
npm run start:dev           # 一键启动前后端（检查 MySQL → 后端 → 前端）
npm run package:offline     # 打包后端 jar + 前端构建产物 + JDK17 + 一键脚本到 output/offline-bundle
```

Opt-in real MySQL concurrency verification:

```powershell
$env:SPD_MYSQL_INTEGRATION_TESTS='true'
mvn -f backend/pom.xml "-Dtest=OperationalHighValueMysqlConcurrencyTest" test
```

The MySQL concurrency test mutates and cleans up fixture data. Keep it opt-in; do not enable it implicitly in the normal unit-test suite.

Local defaults:

- Frontend: `http://localhost:1820`
- Backend API: `http://localhost:1818/api`
- Database: MySQL `ISPD`

## Code Map

Backend:

- `backend/src/main/java/com/hospital/spd`
- `backend/src/main/resources/db/migration`
- `backend/src/test/java/com/hospital/spd`

Frontend:

- `frontend/src/views`
- `frontend/src/api`
- `frontend/src/router`
- `frontend/src/config`
- `frontend/src/components`
- `frontend/src/styles`

Database schema changes must be implemented through Flyway migrations. Do not depend on manual database edits.

## Backend Rules

Controllers bind request parameters, call services, and return the standard response shape.

Business validation, status transitions, inventory changes, audit writes, and document number generation belong in services or shared domain services.

Paged list endpoints should return the shared page shape:

- `rows`
- `total`
- `page`
- `size`
- optional `summary`

Prefer existing shared services for cross-cutting behavior:

- `DocumentNumberService`
- `AuditLogService`
- `InventoryEventService`
- `OperatorContextProvider`

Inventory receipt, deduction, adjustment, and transfer behavior must preserve non-negative inventory and write immutable inventory events.

## Frontend Rules

Follow the existing page, router, API client, and style patterns before adding new abstractions.

Common locations:

- Pages: `frontend/src/views/**`
- API clients: `frontend/src/api/**`
- Routes: `frontend/src/router/index.ts`
- Feature catalog: `frontend/src/config/featureCatalog.ts`
- Global styles: `frontend/src/styles/main.css`

Do not commit generated `*.js` or `*.vue.js` files under `frontend/src`.

This is an operational hospital system. Prefer dense, scannable, work-focused UI over marketing-style pages.

Do not add large top overview/stat cards to business pages unless the user explicitly asks for them. Existing product direction is to remove top overview sections.

## Appearance Switching

Visual appearance is switched globally from the top-bar theme switcher, never by URL or by a separate page file.

Two orthogonal dimensions, both owned by `frontend/src/stores/theme.ts` and persisted to `localStorage`:

| Dimension | Attribute | Options |
| --- | --- | --- |
| Color scheme (配色方案) | `data-spd-theme` on `<html>` | 标准白 (default) / 静墨宣纸 / 暗夜黑 |
| Font size (界面字号) | `data-font-size` on `<html>` | 小 (14px) / 中 (16px, default) / 大 (18px) |

Rules:

- A color scheme is a whole-site visual system (background, table grid, status chips, dialogs). Its CSS lives in `frontend/src/styles/theme/*.css`, scoped to `:root[data-spd-theme='...']`.
- Never create a per-theme view file, route, or feature-catalog entry to expose a color scheme. Adding a scheme means adding it to `SCHEMES` in the theme store and writing one scoped CSS file.
- When a scheme replaces a former dedicated page, keep the old URL working by adding an entry to `featureCatalogRedirects` in `frontend/src/config/featureCatalog.ts` rather than deleting the route outright.
- The primary brand color is fixed (青玉 `#1f6f6d`) and lives in `frontend/src/styles/theme.css` under `:root`. There is no user-facing primary-color palette and no `data-theme` style switch. Do not reintroduce either without an explicit product request.

## Product Boundaries

Inventory Management is a simple inventory balance query. It is not inventory movement history.

Inventory transaction history is a separate feature and must not be mixed into Inventory Management.

Do not add or restore the "inventory event snapshot" business module. Do not show inventory event snapshot features or data in replenishment tasks, department consumption, charge consumable details, cold-chain monitoring, recall/isolation, or other business pages unless the user explicitly reverses this decision.

The old High-Value Consumables Management page should be treated as Charge Consumable Detail Query. It should support searching by patient, product, date, inpatient number, UID/unique code, supplier, manufacturer, registration certificate, and related catalog fields. Results should show hospital catalog consumable information plus charge quantity, unit price, amount, and patient information.

UDI/unique-code traceability must support both high-value consumables and low-value quota-package traceability.

Persist stable UDI relationships with `trace_code_id` when a business table owns a trace relationship. UDI and unique-code text fields may remain as integration payload and display fields, but should not be the primary relational identity.

For high-value consumable traceability, SPD records usage and deducts inventory after it receives billing data from HIS/anesthesia/surgery systems. Department take-out does not mean billing has happened.

Department requisition entry should first show historical department requisition order summaries. Creating a new requisition should show the current department catalog only, not the full hospital catalog.

## Verification

Before every Git commit, review the staged diff and run the tests and verification applicable to that commit's changes. Verify the code and files that will be committed. If the staged changes are updated after verification, rerun the checks affected by those updates before committing.

Record the verification in the commit message under a `Verification` heading:

- For each check run, record the exact command and its result. Include the failure details when a check fails.
- For each applicable check that was not run, record the intended command or manual check and the specific reason it could not run.
- If no tests apply, explain why and record the checks performed on the staged diff. Report a skipped or failed check as such.

After backend changes, run focused tests when possible:

```powershell
mvn -f backend/pom.xml "-Dtest=TargetTestClass" test
```

After frontend changes, run:

```powershell
npm --prefix frontend run build
```

After changes to critical business-page interactions, run the fixed Playwright smoke flow when the local MySQL environment is available:

```powershell
npm run test:smoke:business-ui
```

The smoke flow covers authentication, real API loading, filtering, pagination, empty state, and horizontal table interaction. On Windows it uses the installed Chrome by default; override with `PLAYWRIGHT_CHROME_PATH` when needed.

For frontend/backend integration changes, verify:

- API paths include `/api`
- authentication state is considered
- backend data is read from or written to the database
- frontend uses real API clients instead of static mock data

## Temporary MySQL Test Instances

Any script or ad-hoc command that starts an isolated or temporary `mysqld` (test harness, acceptance run, fixture bootstrap, agent verification) must shut that instance down before it exits. On Windows a child `mysqld.exe` does not exit with its parent; a test run that ends without cleanup leaves an orphaned server that keeps its port and permanently holds several hundred MB of private memory (measured 673–737 MB per leaked instance).

Why this is a rule: on 2026-12-17, eight orphaned `output\dictionary-test-*` instances (started 11:39–12:37 by test runs whose launchers had already exited) held about 5.7 GB of private memory and contributed to system commit exhaustion that crashed unrelated processes.

Requirements:

- Start the temporary `mysqld` from a script, never as a bare interactive one-liner, and register cleanup in `try { ... } finally { ... }` (PowerShell) or `try/finally` (Python, Node) before or immediately after launch.
- Cleanup must run on every exit path: test pass, test failure, thrown exception, timeout. Do not rely on the test framework's normal teardown alone. When a JUnit test starts `mysqld` from `@BeforeAll`, register a JVM shutdown hook (or equivalent) so an abnormal exit still shuts it down.
- Never sweep all `mysqld.exe` processes. Identify your own instance by its unique `--datadir` (and the PID returned by `Start-Process` / `subprocess.Popen`), and only touch processes whose `ExecutablePath` and `CommandLine` match that data directory. The shared `MySQL84` service on port 3306 is the development database and must not be stopped.
- Shut down gracefully first: `mysqladmin --no-defaults --protocol=TCP --host=127.0.0.1 --port=<port> --user=root shutdown` (with the test password when one was set), then wait for the process to exit.
- If the process has not exited after about 10 seconds, force-kill only the owned PID (`$process.Kill()` / `taskkill /PID <pid> /T /F`), then confirm the port is no longer listening.
- After any isolated-MySQL run, check for leftovers:

```powershell
Get-CimInstance Win32_Process -Filter "Name='mysqld.exe'" | Select-Object ProcessId, CreationDate, CommandLine
```

Only the `MySQL84` service processes (no `--datadir` argument) may remain. Canonical reference implementation: `scripts/test-mobile-isolated.ps1` (cleanup block in `finally`) — ownership check by data directory, `mysqladmin shutdown`, 10-second wait, then kill only the owned PIDs.

## Text And Encoding

Store source, SQL migrations, and docs as UTF-8. Mojibake in PowerShell output is not enough evidence that the file itself is corrupted.

Keep UI copy and API messages as readable Chinese. Do not commit text produced by a misconfigured terminal or editor.

## Worktree Safety

The worktree may contain user changes. Do not reset, revert, or overwrite unrelated files.

Keep edits scoped to the current task. Avoid opportunistic refactors.

Users often verify behavior through `localhost:1820`; after changing running UI or backend behavior, rebuild or restart the relevant service when needed.
