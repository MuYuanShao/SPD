# AGENTS.md

## Project Positioning

This repository is an in-hospital SPD supply chain management platform.
The frontend is Vue 3 + Vite + Element Plus. The backend is Spring Boot 3 + Java 17 + MySQL + Flyway.

Before changing behavior, read the relevant local context first:

- `CONTEXT.md`
- `docs/code-standards.md`
- `docs/ARCHITECTURE.md`
- the related module source and tests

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

## Dialog And Table Standardization

Dialogs and lists are standardized on two separate tracks. Confusing them is a recurring mistake — read this section before touching either.

### Dialogs (all dialogs, site-wide)

`frontend/src/components/common/BaseModal.vue` is the **only** dialog shell in the system. Content-layer classes live in `frontend/src/styles/components/spd-modal-template.css`.

Rules:

- Every dialog must use `BaseModal`. Do not hand-roll a `modal-mask` section and do not use `el-dialog`.
- The benchmark is 库房/货位管理 → 新增货位 (`frontend/src/components/master-data/WarehouseLocationDialog.vue`), with 新增库房 (`WarehouseDialog.vue`) as the second reference.
- Shell guarantees (do not re-implement): absolutely centered, light gradient header with dark bold title and a 3px primary accent bar, borderless close button, pure white body, pure white footer with a 1px top border.
- Content layer: `.spd-modal-split` puts filters/forms on top and lists below. Form controls must be `el-input` / `el-select` / `el-date-picker` — a single border ring only, never a bordered wrapper around a bordered control. Required markers are red.
- A dialog that contains a list must use the full two-section split. A dialog with only a form uses `.spd-modal-split__form` alone (do not leave an empty list section). A text-only confirmation uses `BaseConfirmModal` and needs no split at all.
- **Lists inside dialogs are capped at 6 columns.** Pick the columns the user actually decides on (primary identifier, key state, key quantity/amount, one actions column). Push anything else into a detail area instead of widening the table. This cap applies to read-only list columns only — form inputs are form fields and are not capped.
- **Filter and form fields in a dialog lay out 2 or more per row.** A single field may take a full row only when it needs the width (date range, long text) or when it is the only field. Grid: `.spd-modal-filter-grid`, with `.spd-modal-filter-grid__full` for a full-width item.
- Lists inside dialogs use `.spd-modal-table`: `#F5F7FA` header, 700 weight, dark text, pure white rows, **no zebra striping**, hover highlight retained.
- Substantive list actions (确认 / 核销 / 终止 / 删除) must go through a confirmation dialog. Reuse `frontend/src/components/common/BaseConfirmModal.vue`.
- `ElMessageBox` is **not** a substitute for `BaseModal` or `BaseConfirmModal`. It was long broken in this project (`.el-overlay-message-box` centering was suppressed, so confirm boxes rendered in the top-left corner) and was fixed in `frontend/src/styles/components/modal.css`; prefer the shared components so the standard is not bypassed again.

### Page-level lists (not dialogs)

Page-level tables are a **separate** track from dialog tables. Do not apply dialog table styling to them.

- Header color stays as-is: primary solid fill (`rgb(31, 111, 109)`) with white text, from `.spd-unified-list .ulc-table .el-table__header th.el-table__cell`.
- Rows are pure white with **no zebra striping**.
- Hover highlight is retained: the row under the cursor is highlighted.

The only difference from dialog tables is the header color. Everything else matches.

## Verification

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

## Text And Encoding

Store source, SQL migrations, and docs as UTF-8. Mojibake in PowerShell output is not enough evidence that the file itself is corrupted.

Keep UI copy and API messages as readable Chinese. Do not commit text produced by a misconfigured terminal or editor.

## Worktree Safety

The worktree may contain user changes. Do not reset, revert, or overwrite unrelated files.

Keep edits scoped to the current task. Avoid opportunistic refactors.

Users often verify behavior through `localhost:1820`; after changing running UI or backend behavior, rebuild or restart the relevant service when needed.
