# 院内 SPD 供应链管理系统 · 产品需求文档（PRD）

| 项目 | 内容 |
| --- | --- |
| 文档名称 | 院内 SPD 供应链管理系统产品需求文档 |
| 文档版本 | v2.3（库存核心链路闭合版） |
| 产品版本 | VL1.10（页面版本取自 `frontend/src/config/appVersion.ts`） |
| 数据库基线 | Flyway `V130__quota_active_binding_and_event_operator.sql` |
| 编写日期 | 2026-12-03（v2.3 更新于 2026-12-14） |
| 文档状态 | 评审稿（供院方耗材管理、采购、库房、财务、信息科及研发测试评审） |
| 适用范围 | 院内 SPD 管理端（Web）、移动端/PDA 接口、MCP 对接中的院内一侧 |
| 事实来源 | 仓库代码、Flyway 迁移、`docs/` 现有设计与评审记录（详见附录 D） |

> **阅读约定**
>
> 1. 本文以**现有仓库代码为唯一事实源**。凡标注「已实现」的功能，均指前端存在入口、后端存在 API、数据落 MySQL 三者齐备；「部分实现」指后端能力已具备但前端未接入或仅部分场景可用；「待建」指仅有菜单/占位或明确未实现。
> 2. 接口路径统一省略 `/api` 前缀；实际调用为 `/api/...`。
> 3. 枚举值一律使用代码中的英文原值，并在括号内给出中文含义，避免文档与实现漂移。
> 4. 金额单位默认为人民币元，数量单位默认为商品最小单位（基础单位）。

---

## 0 执行摘要

- **产品**：院内 SPD 供应链管理系统，覆盖「主数据准入 → 采购 → 收货 → 库存 → 定数包 → 科室申领 → 拣配签收 → 消耗/计费 → 结算 → 报表追溯」全链路。
- **范围**：7 大菜单组、11 个功能域、**302 条功能需求（FR）**、**44 项待确认差距（Q）**；同时给出库存、审批、追溯、结算、权限、幂等六类底层原理。
- **基线**：产品版本 VL1.10，数据库 Flyway V125；所有状态枚举、接口路径、表名与约束均按当前代码核对，标注「已实现 / 部分实现 / 待建」。
- **关键结论**：
  1. 库存与追溯主链路完整：批次、余额、不可变事件、FEFO 扣减、`trace_code_id` 追溯、高值计费后才扣减。
  2. 采购、收货、申领、拣配、签收、消耗、结算均可端到端运行；结算点前移到批次是核心设计。
  3. 主要 P0 缺口集中在：补货口径可被请求体绕过、供应商退货不冲结算、高值无退费/红冲、冷链无处置闭环、结算确认无前端入口、部分写接口缺动作权限、盘点预览差异方向相反。
  4. 2026-12-14 主数据审计结论已纳入：负责人补派、主体与证照准入校验、目录可用性口径、按操作数据范围、院区供货授权均按当前实现规则描述；存量空负责人节点、历史主体缺失与跨院区授权范围仍为开放项（见 10.3 Q-32～Q-40，来源 `docs/reviews/2026-12-14-*.md`）。
  5. 未提交代码审计（2026-12-14）确认：跨院区供货统一为“同院区或显式授权”，来源库、收货库、拣配、签收与移动端共用同一路线校验；授权仅覆盖一级/中心库→科室库，目录不随授权扩展（见 Q-41～Q-44）。
- **用途**：可直接作为评审底稿、测试用例来源与迭代拆分依据；第 10.3 节即需求池，第 10.4 节给出建议迭代顺序。

## 1 文档说明

### 1.1 编写目的

本文档面向院内 SPD 系统的产品、研发、测试、实施与院方业务方，回答四个问题：

- **做什么**：系统覆盖哪些业务、每个菜单承担什么职责、边界在哪里；
- **怎么流转**：一张单据从创建到关闭经过哪些状态、由谁触发、写入哪些库存与账务数据；
- **为什么这样设计**：库存守恒、追溯链、审批、结算、幂等等关键逻辑的原理与约束；
- **还差什么**：代码与目标之间的缺口、含糊点与待确认事项，作为后续迭代输入。

本文档不替代接口文档与数据库字典，二者分别以 Controller/Service 代码和 `docs/database-dictionary.md` 为准。

### 1.2 读者与用法

| 读者 | 重点关注章节 |
| --- | --- |
| 院方业务负责人（耗材科/采购/库房/财务） | 2、4、5.1–5.9、9 |
| 产品经理 | 全文，尤其是 4、5、10 |
| 后端研发 | 4、5、6、7、附录 B/C |
| 前端研发 | 3.3、4、5.15–5.16、附录 A |
| 测试 | 4 的验收要点、5 的状态机、9 的场景用例 |
| 实施/运维 | 3.2、8、10 |

### 1.3 需求编号与优先级

- 功能需求编号：`FR-<域代码>-<两位序号>`，域代码见第 4 章各节标题（AUTH/DASH/MD/QP/SC/QC/FN/OD/SYS/MOB/MCP）。
- 优先级：**P0** 上线必需（账实、合规、资金安全）；**P1** 核心效率；**P2** 体验与增强。
- 实现状态：`已实现` / `部分实现` / `待建`。

### 1.4 修订记录

| 版本 | 日期 | 修订人 | 说明 |
| --- | --- | --- | --- |
| v1.0 | 2026-12-03 | 产品/研发联合整理 | 首版：基于 VL1.10 与 Flyway V118 代码基线，完成功能、流程、逻辑原理与缺口梳理 |
| v1.1 | 2026-12-14 | 产品/研发联合整理 | 吸收主数据审计、目录整改与跨院区核查结论：新增 FR-MD-09/17/36/45/57、FR-SC-98 与 Q-32～Q-40；补充负责人补派、主体与证照校验、目录可用性、数据范围与院区供货授权规则；基线更新至 V125，新增验收场景 AC-23～AC-28 |
| v1.2 | 2026-12-14 | 产品/研发联合整理 | 审计工作区未提交的跨院区供货与配送路线改动：补充 FR-MD-46、FR-SC-99 与 Q-41～Q-44；修正授权接口权限、目录可用性、配送目的库与移动端可见性口径 |
| v1.3 | 2026-12-14 | 产品/研发联合整理 | 目录与待审批目录的最小采购量、中包装数量、采购包装数量强制为正整数：新增 FR-MD-18、AC-34；空值与历史零值归一为 1，并增加 V126 库级约束 |
| v1.4 | 2026-12-14 | 产品/研发联合整理 | 采购与收货/验收按最小采购量校验：新增 FR-SC-38、FR-SC-49、AC-35；推荐采购量向上取整到最小采购量整数倍，需求/订单/收货数量与合格数量必须为正整数倍 |
| v1.5 | 2026-12-14 | 产品/研发联合整理 | 科室申领数量强制为正整数：新增 FR-SC-107、AC-36；创建申领、智能申领与审批调整均拒绝小数，定数包包数同样必须为正整数 |
| v1.6 | 2026-12-14 | 产品/研发联合整理 | 固化库存核心链路口径：验收→一级库→打包→申领→拣配预占→签收（部分签收回库）→消耗→二级/三级库→高值计费；新增 §5.1.5 不变量与后续 Q 清单 |
| v1.7 | 2026-12-14 | 产品/研发联合整理 | 落地配送预占与部分签收：新增 V127 预占表/签收数量/请求键；散货拣配 available→locked；散货按数量、定数包按标签、高值按唯一码部分签收，未签回一级库；新增 FR-SC-108、AC-37 |
| v1.8 | 2026-12-14 | 产品/研发联合整理 | 高值拣配补 locked 预占并接入部分签收；FR-SC-108 转已实现，关闭高值预占差距 |
| v1.9 | 2026-12-14 | 产品/研发联合整理 | 落地二级库→三级库转移与高值领用：低值扫码结算并转三级库（定数包解包）、高值未绑患者只登记转三级库；新增 FR-SC-109、AC-38、AC-39；关闭三级库与高值患者两项差距，剩余关联项重编号 |
| v2.0 | 2026-12-14 | 产品/研发联合整理 | 消耗幂等落地：department_consumption 增加 operation_id 唯一键，重复提交返回原单；补充定数包签收数量一致性校验；新增 FR-SC-116、AC-40，关闭消耗幂等差距并将关联项重编号 |
| v2.1 | 2026-12-14 | 产品/研发联合整理 | 拣配记录页接入部分签收：列表返回配送类型与高值唯一码，页面按数量/标签/唯一码选择签收；定数包签收数量与来源批次一致性校验 |
| v2.2 | 2026-12-14 | 产品/研发联合整理 | 新增真实 MySQL 验收用例：部分签收将已签部分入二级库、未签部分释放回一级库；二级库扫码消耗生成结算并把等量散货转入三级库 |
| v2.3 | 2026-12-14 | 产品/研发联合整理 | 补充预占审计与设计口径：打包/配送预占通过 locked_qty、spd_delivery_reservation 与审计记录追踪，不写 inventory_event；关闭关联事件差距 |

### 1.5 术语表

| 术语 | 定义 |
| --- | --- |
| SPD | Supply, Processing & Distribution，院内耗材供应链一体化管理（供应、加工、配送）。 |
| MCP | 供应商协同平台（院外一侧）。本文只描述院内 SPD 与 MCP 的对接契约，不描述 MCP 自身功能。 |
| 医院目录 | 经院内审批后生效、可供本院采购与申领的商品主数据（`product`）。 |
| 待审批目录 | 供应商或院内提交、尚未完成准入审批的商品申请（`pending_product_application`）。 |
| 科室库房目录 | 科室（或科室库房）可申领的商品范围（`department_warehouse_catalog`），决定申领页可见商品。 |
| 一级/二级/三级库 | 库房类型。一级库为中心库/院级库，二级库为科室库，三级库为病区/诊室库；由 `warehouse.warehouse_type` 文本区分。 |
| 批次 | 一次验收形成的库存批次（`inventory_batch`），承载供应商、生产批号、效期、采购价、结算点。 |
| 库存余额 | 某库房 + 货位 + 商品 + 批次的当前数量快照（`inventory_balance`），含可用/锁定/在途/隔离四量。 |
| 库存事件 | 一次库存变动对应的不可变流水（`inventory_event`），记录变动前后数量与业务来源。 |
| 定数包 | 按固定数量打包的低值耗材单元（`quota_package_label`），可整包扫码拣配、签收、消耗。 |
| 追溯单元 | UDI/唯一码对应的稳定身份（`udi_trace_code.trace_code_id`），覆盖高值单件与低值定数包。 |
| 拣配占用 | 扫码拣选高值唯一码后，该件被本次配送独占，其他单据不可再拣。 |
| 签收 | 科室对配送单确认收货，同一事务内完成来源库出库与目标库入库。 |
| 消耗 | 科室实际使用耗材并扣减科室库存；高值须以外部计费回传为准。 |
| 计费回传 | HIS/麻醉/手术等系统回传的患者使用与收费数据，是 SPD 扣减高值库存的触发条件。 |
| 结算点 | 批次上快照的结算触发方式：`purchase_in`（入库结算）、`department_consumption`（消耗结算）、`actual_sale`（实销结算）。 |
| 红冲 | 对已确认消耗的反向操作（`consumption_red_flush`），回补库存并冲减未确认结算。 |
| 审批路由快照 | 单据提交时固化的审批节点、审批人、最少通过人数等配置，之后改配置不影响在途单据。 |
| 计划单号/订单号等 | 见 3.6 单据编号规则。 |

---

## 2 产品概述

### 2.1 业务背景

院内耗材管理长期存在五类结构性问题，本系统围绕它们设计：

1. **主数据多源**：供应商、厂家、注册证、商品资料分散在供应商与科室手中，同名不同码、同码不同证，采购与验收无法自动校验。
2. **以领代耗**：科室领用即计消耗，库房账与科室实际使用脱节，无法定位差异发生在验收、配送、签收还是使用环节。
3. **账实不符**：库存只有结果没有过程，盘点差异无法追溯到具体单据；高值耗材尤其容易出现“已用未记、已记未用”。
4. **合规压力**：证照过期、批次效期、冷链超温、召回隔离需要事前拦截与事后可查，而不是纸质台账。
5. **结算滞后**：供应商结算依赖手工对账，结算时点（入库/消耗/实销）口径不统一，退换货与红冲后金额难以还原。

### 2.2 产品定位

本系统是**院内耗材供应链的操作系统**，以“一套主数据、一条库存账、一条追溯链、一套结算规则”为骨架：

- **一套主数据**：商品从待审批目录进入医院目录，再通过科室库房目录下沉到科室；供应商、厂家、证照、库房、货位统一维护。
- **一条库存账**：所有数量变化都经过库存流转服务，写余额 + 写不可变事件，任何时刻余额不得为负。
- **一条追溯链**：高值单件与低值定数包共用 `trace_code_id`，串联供应商 → 验收批次 → 入库 → 拣配 → 签收 → 消耗/计费 → 结算。
- **一套结算规则**：结算点前移到批次，按供应商 + 期间自动归集，来源业务唯一，红冲可回退。

### 2.3 产品边界

| 范围 | 做 | 不做 / 不在本期 |
| --- | --- | --- |
| 组织 | 集团/租户 → 医院 → 院区 → 科室 → 库房/货位 | 多医院独立部署的租户计费与开通流程 |
| 主数据 | 医院目录、待审批目录、供应商、厂家、证照、库房、货位、科室库房目录 | 供应商侧商品资料维护（在 MCP） |
| 采购 | 采购需求、混合采购计划、采购订单、订单跟踪、附件、备注、关闭、作废 | 招标、合同、集采配额分配（仅报表统计集采进度） |
| 收货 | 自建收货、临时收货、MCP 供货草稿、验收审核、拒收 | 供应商侧发货与物流跟踪 |
| 库存 | 库存余额查询、库存交易流水、盘点、批次调价、退货 | 库存事件快照类业务模块（明确禁止恢复） |
| 科室 | 科室申领、补货任务、拣配配送、签收、消耗、反消耗、缺货提醒 | 科室二级库独立采购 |
| 高值 | 唯一码追溯、患者绑定、计费回传扣减、收费明细查询 | 直接对接医保结算 |
| 结算 | 结算单生成/确认、发票登记与核验、红冲 | 付款、银行代发、税务开票 |
| 合规 | 证照与效期、冷链异常、召回隔离、审计日志 | 药监平台直报 |
| 集成 | MCP 双向对接、HIS 收费明细、移动端/PDA | MCP 端界面与供应商操作 |

### 2.4 用户角色与职责

角色以 `sys_role.role_code` 为准，基线授权来自 `V29__enforce_rbac_permissions.sql` 及后续迁移；实际以「角色权限」页面配置为准。

| 角色码 | 角色 | 主要职责 | 典型菜单 | 数据范围 |
| --- | --- | --- | --- | --- |
| `admin` | 系统管理员 | 账号、角色、审批流、配置、全部业务 | 全部 | 全部 |
| `purchaser` | 采购员 | 目录准入、采购需求/计划/订单、收货协同 | 基础数据、采购、收货 | 全部/院区 |
| `warehouse` | 库房管理员 | 验收、库存、补货、拣配、盘点、库房货位 | 收货、库存、补货、拣配 | 全部/指定库房 |
| `dept_user` | 科室用户（护士长/库管护士） | 申领、签收、消耗、PDA | 科室申领、科室消耗、PDA | 本科室 |
| `doctor` | 临床使用者 | 高值使用确认、收费明细查询、追溯查询 | 科室消耗、收费耗材明细、UDI | 本科室 |
| `finance` | 财务 | 结算对账、发票、调价审核、红冲 | 结算、发票、红冲 | 全部 |
| `qc` | 质控/院感 | 目录审核、证照、冷链、召回、审计 | 待审批目录、冷链、召回、审计 | 全部 |
| `approver` | 审批人 | 目录审批、审批流设置 | 待审批目录、审批流 | 按审批配置 |
| `leader` / `operator` / `auditor` | 院领导/运营/审计 | 驾驶舱、报表、只读查询 | 运营与决策、报表 | 全部（只读） |
| `supplier` | 供应商（院内协同账号） | 查看本院目录、采购与收货进度 | 医院目录、采购、收货（只读） | 本供应商 |
| `rbac_catalog_reader` / `rbac_department_reader` | 权限验证专用 | 保留用于自动化验证，不用于生产 | — | 只读/本科室 |

> 「数据范围」列描述业务预期。当前数据层只实现科室树、本人与自定义部门；**院区与供应商维度尚未做数据隔离**，供应商账号的可见范围依赖查询条件与账号配置，不能视为强隔离（见 10.3 Q-30）。

### 2.5 核心业务指标

| 指标 | 定义 | 取数依据 |
| --- | --- | --- |
| 库存周转天数 | 期间出库成本 / 平均库存成本 | 库存事件、日结快照 |
| 缺货率 | 触发缺货提醒的商品数 / 在管商品数 | `shortage_replenishment_task` |
| 验收及时率 | 到货后 24h 内完成验收的单据占比 | `receiving_order` |
| 高值追溯完整率 | 有 `trace_code_id` 的高值消耗 / 高值消耗总数 | `high_value_charge`、`inventory_event_trace_code` |
| 证照到期处理率 | 到期前 30 天完成续证的证照占比 | `license_document`、`license_revision` |
| 结算差异率 | 结算确认金额与来源业务金额差异 / 结算总额 | `settlement_bill`、`settlement_bill_item` |
| 单据一次通过率 | 未被退回/驳回的审批单据占比 | `pending_product_approval_action`、`business_approval_run` |

> 上述指标是**产品目标口径**，部分尚未在报表中心实现。已实现的取数能力以 4.7 为准；新增指标需先确认口径与数据来源，再进入报表开发。

### 2.6 产品设计原则

1. **账实一致优先**：宁可操作失败，也不产生负库存或悬空单据；失败必须给出可理解的中文原因。
2. **过程不可变**：库存事件、审批动作、证照版本、追溯事件只追加不修改；更正通过反向单据完成。
3. **状态机驱动**：所有业务动作先校验前置状态，再以“带旧状态条件的更新”落库，影响行数不等于 1 即失败。
4. **配置与执行分离**：审批流、系统配置、字段选项、打印模板可配置；但单据提交时固化快照，避免“改配置改历史”。
5. **扫码优先**：拣配、签收、消耗、盘点以扫码为主路径，手工录入为兜底；扫码结果必须能定位到唯一业务对象。
6. **异常前置**：证照、效期、召回、冷链、库存不足等异常在提交前拦截，并给出处理指引。
7. **权限最小化**：菜单权限控制“看得见”，写权限控制“改得动”，数据范围控制“看哪些”，三者缺一不可。

---

## 3 总体设计

### 3.1 系统上下文

```mermaid
flowchart LR
  U1[院方用户<br/>采购/库房/科室/财务/质控] -->|HTTPS| WEB[SPD Web 管理端<br/>Vue3 + Element Plus]
  U2[科室护士/PDA] -->|扫码| MOB[移动端 / PDA 接口]
  WEB --> API[SPD 后端<br/>Spring Boot 3 / Java 17]
  MOB --> API
  API --> DB[(MySQL 8<br/>Flyway 迁移)]
  API <-->|订单/验收/结算/目录| MCP[MCP 供应商协同平台]
  HIS[HIS / 麻醉 / 手术系统] -->|计费回传| API
  API -->|收费明细核对| HIS
  API -->|标签/单据打印| PRN[标签打印机 / 报表打印]
```

### 3.2 组织与库存模型

```mermaid
flowchart TB
  T[集团/租户] --> H[医院]
  H --> C[院区 campus]
  C --> D[科室 sys_dept]
  D --> W2[科室库房 warehouse<br/>二级/三级]
  C --> W1[中心库 warehouse<br/>一级]
  W1 --> L[货位 warehouse_location]
  W2 --> L
  D --> DWC[科室库房目录<br/>dept + warehouse + product]
  P[医院目录 product] --> DWC
  P --> B[库存批次 inventory_batch]
  B --> BAL[库存余额 inventory_balance<br/>库房+货位+商品+批次]
```

关键约定：

- 科室是**用户归属、数据权限、申领、消耗、日清与责任成本**的维度；库房是**库存账务空间**。
- 二级/三级库必须关联科室（`warehouse.dept_id`），且库房所属科室与目录绑定科室必须一致（迁移 V72 约束）。
- 库房类型在 V122 归一化为 `一级库/二级库/三级库`；历史别名（中心库、冷库、科室库等）仅作兼容，代码判断以归一化值与 `central/department` 枚举为准。
- 默认仅同院区供货；跨院区仅限一级/中心库向科室库供货，且必须命中有效期内 `campus_supply_grant`（源库 + 目标院区/科室/库房 + 有效期 + 审批依据）。收货库房必须与科室同院区，不得依据历史库房关系或配送记录推断授权。
- 「无货位」通过生成列 `location_key = COALESCE(location_id, 0)` 归一化，保证同一库房+商品+批次只有一条无货位余额。
- 组织层级中的「医院/院区」用于展示与统计；当前库存与单据以库房为落点。

### 3.3 信息架构

菜单以 `frontend/src/config/featureCatalog.ts` 为准，权限码与路由一一对应（完整映射见附录 A）。

| 菜单组 | 功能码 | 菜单项 | 视图族 |
| --- | --- | --- | --- |
| 首页 | `dashboard` | 首页/工作台 | `dashboard` |
| 基础数据管理 | `master-data-quota` | 待审批目录、医院目录、供应商厂家管理、院区管理、科室管理、科室库房目录、库房/货位管理、证照管理 | `pending-product-catalog` / `master-data-list` / `license-management` |
| 定数包管理 | `quota-package-template` | 定数包模板维护、定数安全量、打包任务确认、定数包标签与解包、定数包事件、可打包散货快照、打印模板调整 | `quota-package` |
| 供应链业务 | `supply-chain` | 采购管理、收货验收、库存管理、库存交易流水、补货任务、拣配配送、拣配记录、退货管理、科室申领、科室消耗、盘点管理 | `supply-chain-*` / `operational-closure` / `inventory-workbench` |
| 专项与合规 | `special-compliance` | UDI/唯一码追溯、收费耗材明细查询、冷链监控、召回与隔离、PDA 离线记录、系统操作记录 | `udi-traceability` / `operational-closure` / `system-audit-log` |
| 结算与财务 | `settlement-finance` | 结算对账、红冲管理、价格调整、发票管理 | `operational-closure` / `invoice-management` |
| 运营与决策 | `operations-decision` | 运营驾驶舱、SPD-HIS 收费核对、供应商供货明细台账、集采执行进度报表、全院物资进销存汇总表、进销存商品明细 | `operation-cockpit` / `report-center` |
| 系统管理 | `system-management` | 用户管理、角色权限、审批流设置、系统配置、字段管理、配置命中说明 | `system-*` |

> 说明：`todo-tasks`、`stock-warning`、`settlement-exception`、`quick-entry` 为待建占位页（`nodeKind: 'deferred'`），当前首页通过真实待办、预警与快捷入口承担其职责。

### 3.4 权限模型

系统采用**菜单权限 + 按钮权限 + 数据范围**三层模型：

| 层 | 载体 | 规则 |
| --- | --- | --- |
| 菜单权限 | `sys_permission.perm_code`（功能码） | 控制路由与页面可见；无权限时前端跳转 `/forbidden`，后端拒绝 API。 |
| 按钮/操作权限 | `<功能码>:write` 及专用动作码 | 写操作默认要求 `:write`；采购、收货、申领、拣配、消耗另有细粒度动作码。 |
| 数据范围 | `sys_role.data_scope` + `sys_role_dept` | `1` 全部、`2` 本部门、`3` 本部门及下级、`4` 仅本人、`5` 自定义部门。SQL 层追加谓词，无法判定时按 `1=0` 拒绝（fail-closed）。 |

专用动作码示例：`purchase-order:create/submit/approve/reject/send/close/void`、`purchase-demand:create/convert-plan/submit/review/reject`、`purchase-plan:approve/reject/execute`、`receiving-order:create/update/approve/reject`、`department-requisition:create/approve/pick/smart-analysis`、`department-consumption:write`、`picking-delivery:write`、`role:assign-permission`、`user:assign-role/reset-password`。

动作权限按操作拆分：审批类角色只授予读与 `:approve/:reject`，不附带创建、拣配、收货写入（V123）；数据范围按角色 × 功能码生效，多角色取并集（原「MIN(data_scope)」口径已移除，见 5.13）。院区供货授权使用专用码 `warehouse-location-management:authorize`（V125），查询、新增与撤销统一要求该码。合并入口（如供应商厂家管理）必须只展示用户有权访问的页签，仅授权单一页签时不得默认请求另一页签（见 Q-38）。

### 3.5 端到端主流程

```mermaid
flowchart LR
  A[供应商/院内提交<br/>待审批目录] --> B{准入审批}
  B -->|通过| C[医院目录]
  B -->|退回/拒绝| A
  C --> D[科室库房目录]
  D --> E[采购需求/智能补货]
  E --> F[混合采购计划]
  F --> G[按配送商拆采购订单]
  G --> H[供应商供货/MCP 申报]
  H --> I[收货验收]
  I -->|合格入库| J[库存批次+余额+事件]
  I -->|全部不合格| I2[拒收]
  J --> K[打包定数包]
  K --> L[科室申领]
  L --> M[审批]
  M --> N[拣配配送<br/>散货/定数包/唯一码]
  N --> O[科室签收<br/>在途转科室库]
  O --> P[科室消耗]
  J --> P
  P --> Q{结算点}
  Q -->|入库| R[入库结算]
  Q -->|消耗| S[消耗结算]
  Q -->|实销| T[高值计费回传→实销结算]
  R --> U[结算单确认]
  S --> U
  T --> U
  U --> V[发票登记/核验]
  P --> W[红冲/反消耗]
  W --> U
  J --> X[盘点/调价/退货/召回]
  P --> Y[追溯与报表]
```

### 3.6 单据编号规则

所有业务单号由 `DocumentNumberService` 统一分配，格式为 **前缀 + `yyyyMMdd` + 定宽序列**，序列持久化在 `sys_sequence`，并回查业务表最大序号对账，避免历史导入后重号。

| 单据 | 前缀 | 宽度 | 示例 |
| --- | --- | --- | --- |
| 供应商 / 厂家 | `SUP` / `MFR` | 5 | SUP2026120300001 |
| 采购需求 | `XQ` | 4 | XQ202612030001 |
| 采购计划 | `JH` | 4 | JH202612030001 |
| 采购订单 | `CG` | 3 | CG20261203001 |
| 收货单 | `RK` | 3 | RK20261203001 |
| 库存批次 | `PC` | 5 | PC2026120300001 |
| 库存事件 | `KC` | 5 | KC2026120300001 |
| 盘点单 | `PD` | 5 | PD2026120300001 |
| 批次调价 | `TJ` | 5 | TJ2026120300001 |
| 商品申请 | `SP` | 3 | SP20261203001 |
| 缺货补货任务 | `QH` | 5 | QH2026120300001 |
| 科室申领 | `SL` | 5 | SL2026120300001 |
| 配送单 | `PS` | 5 | PS2026120300001 |
| 科室消耗 | `XH` | 5 | XH2026120300001 |
| 消耗红冲 | `FXH` | 5 | FXH2026120300001 |
| 结算单 | `JS` | 5 | JS2026120300001 |
| 供应商发票 | `FP` | 5 | FP2026120300001 |
| PDA 离线记录 | `PDA` | 5 | PDA2026120300001 |
| 冷链异常 | `LL` | 5 | LL2026120300001 |
| 召回/隔离 | `ZH` | 5 | ZH2026120300001 |
| 退货单 | `TH` | 5 | TH2026120300001 |
| 高值收费记录 | `GZ` | 5 | GZ2026120300001 |
| 高值唯一码 | 空 | 6 | 20261203000001 |
| UDI 追溯事件 | `UT` | 6 | UT20261203000001 |
| 打包任务 | `DB` | 5 | DB2026120300001 |
| 定数包标签 | `D` | 6 | D20261203000001 |
| 定数包事件 | `DBSJ` | 5 | DBSJ2026120300001 |
| 定数包模板 | `DS` | 5 | DS2026120300001（编码策略已定义，当前实际使用「商品编码+3 位序号」） |

### 3.7 单据状态总览

| 单据 | 状态字段 | 状态集合 | 详见 |
| --- | --- | --- | --- |
| 商品申请 | `approval_status` | `pending_initial` / `pending_final` / `pending_step_N` / `routing` / `returned` / `rejected` / `approved` | 4.2.1 |
| 采购需求 | `demand_status` | `draft` / `pending_review` / `approved` / `planned` / `rejected` | 4.4.1 |
| 采购计划 | `plan_status` | `draft` / `approved` / `executed` / `rejected` | 4.4.1 |
| 采购订单 | `order_status` | `draft` / `pending_approval` / `approved` / `sent` / `closed` / `voided` / `rejected` | 4.4.1 |
| 收货单 | `receiving_status` | `draft` / `approved` / `rejected` | 4.4.2 |
| 退货单 | `status` | `pending_confirm` / `confirmed` / `cancelled` | 4.4.10 |
| 科室申领 | `status` | `pending_approval` / `approved` / `partial_picked` / `picked` / `rejected`（`draft`/`signed`/`cancelled` 预留未写入） | 4.4.7 |
| 配送单 | `status` | `picked` / `signed` / `cancelled` | 4.4.6 |
| 科室消耗 | `status` | `confirmed` / `reversed` | 4.4.8 |
| 盘点单 | `status` | `draft` / `approved` | 4.4.9 |
| 打包任务 | `status` | `pending_confirm` / `need_recalculate` / `confirmed` / `cancelled` / `terminated` | 4.3 |
| 定数包标签 | `status` | `pending_print` / `available` / `picked` / `delivered` / `signed` / `consumed` / `settled` / `void` | 4.3 |
| 高值收费 | `status` | `charge_ready` / `charged` | 4.5.2 |
| 结算单 | `status` | `pending_confirm` / `confirmed`（DDL 默认 `draft` 未使用） | 4.6.1 |
| 发票 | `status` | `pending_verification` / `verified` | 4.6.4 |
| 批次调价 | `status` | `draft` / `approved` | 4.6.3 |
| 召回/隔离 | `status` | `pending_receipt` / `received` / `isolated` | 4.5.4 |
| 冷链异常 | `status` | `pending_dispose`（当前无处置/关闭状态写入） | 4.5.3 |

> 各状态的中文名、允许流转、触发动作与并发保护，在 4.x 与 5.5 展开。

---

## 4 功能需求

本章按菜单组织，每节给出：目标、入口与权限、功能点、业务流转、关键规则、异常与边界、接口、验收要点。编号 `FR-<域>-NN` 可直接作为需求条目追溯到测试用例。

### 4.1 认证与工作台（域代码 AUTH / DASH）

#### 4.1.1 登录与账号

**目标**：以最小成本完成身份认证，并把“我是谁、能看什么、能改什么”一次性下发给前端。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-AUTH-01 | 账号密码登录 | 用户名 + 密码；账号禁用返回 403「账号已禁用，请联系管理员」；用户名或密码错误统一返回 401「用户名或密码错误」，不区分账号是否存在 | P0 | 已实现 |
| FR-AUTH-02 | JWT 会话 | 登录成功返回 `token/userId/username`；后续请求携带令牌，服务端解析 `currentUserId/currentRoles/currentPermissions/currentDataScope` | P0 | 已实现 |
| FR-AUTH-03 | 登录日志 | 每次成功登录写 `sys_login_log`（用户、时间、IP、状态、消息）；IP 优先取 `X-Forwarded-For` 首段，其次 `X-Real-IP` | P1 | 已实现 |
| FR-AUTH-04 | 当前用户信息 | `GET /auth/me` 返回用户资料、角色、权限码、菜单码、数据范围；`ROLE_ADMIN` 权限码返回 `*` | P0 | 已实现 |
| FR-AUTH-05 | 修改密码 | 校验原密码，新密码按 `AccountPasswordService` 规则加密存储；未登录返回 401 | P0 | 已实现 |
| FR-AUTH-06 | 未授权页 | 无菜单权限访问业务路由时跳转 `/forbidden`，不暴露页面骨架 | P1 | 已实现 |

**交互要点**

1. 登录页只保留账号、密码、登录按钮与版本号；回车提交，提交中禁用按钮，失败在表单顶部提示。
2. 登录成功后按 `permissionCodes` 渲染菜单；无任何业务菜单时仍进入首页，首页只显示授权范围内的数据。
3. 令牌失效（401）时清理本地会话并跳转登录页，避免停留在空数据页面。

#### 4.1.2 首页工作台

**目标**：让不同角色在 10 秒内看清“今天要处理什么、哪里异常、关键指标如何”。

首页路由 `/` 渲染 `DashboardRealtimeView`，数据来自 `/dashboard`（指标与趋势）与 `/dashboard/workbench`（待办/异常/公告/30 天趋势）。`/dashboard/products` 端点存在，但首页未接入，当前由报表侧复用商品下钻数据。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-DASH-01 | 四项核心指标 | 在库品种（有可用库存的品规数）、今日订单（当日创建的采购单数）、低库存（可用量低于商品采购下限的余额行数）、月采购额（本月建单金额，含全部状态） | P1 | 已实现 |
| FR-DASH-02 | 业务链路 | 3 条业务链、14 个节点，按用户菜单权限过滤后展示；点击节点进入对应功能 | P2 | 已实现 |
| FR-DASH-03 | 7 日趋势 | 验收金额 vs 科室消耗金额（按日） | P2 | 已实现 |
| FR-DASH-04 | 科室 TOP5 | 本月科室消耗排行 | P2 | 已实现 |
| FR-DASH-05 | 30 天双趋势 | 出入库金额（取库存事件金额快照）、耗用与采购金额 | P2 | 已实现 |
| FR-DASH-06 | 待办事项 | 采购待审批、验收草稿、申领待审批/待配送三类；合并后最多返回 8 条，并给出各类总数；只统计当前用户有权限的模块 | P0 | 已实现 |
| FR-DASH-07 | 业务异常 | 冷链异常与召回事件，最多 8 条 | P1 | 已实现 |
| FR-DASH-08 | 公告 | 最近 20 条系统公告，弹窗查看详情 | P1 | 已实现 |
| FR-DASH-09 | 六类预警 | 库存下限、效期、不良品、缺货、证照、滞销；**当前仅工作台大屏渲染** | P1 | 部分实现 |
| FR-DASH-10 | 常用功能 | 有权限的菜单叶子节点，用户可勾选；默认取前 6 个，刷新后不保留选择 | P2 | 已实现 |
| FR-DASH-11 | 工作台大屏 | `/screen/workbench` 轮播 4 个场景，复用同一数据契约，只读 | P2 | 已实现 |

**业务规则**

- 指标与待办按**当前用户数据范围**过滤；无权限的单据不出现，也不显示数量。
- 待办、公告在主首页只弹窗展示，不直接跳转单据；跳转依赖业务链路与菜单入口（见 10.3 Q-25）。
- 首页「低库存」按 `product.min_purchase_qty` 判断，与定数安全量 `quota_safety_stock` 是两套口径，暂未统一。
- `/dashboard` 的 7 日趋势与科室 TOP5 未过滤单据确认状态，与工作台 30 天口径存在差异，报表以报表中心为准。

**接口**：`GET /dashboard`、`GET /dashboard/workbench`。

**验收要点**：不同角色登录后待办数量与列表一致；无权限用户不出现越权待办；大屏指标与首页同源一致。

#### 4.1.3 站内通知与消息

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-NOTICE-01 | 登录投递 | 提供登录后通知投递接口，返回该用户可见公告 | P1 | 部分实现（前端未接入） |
| FR-NOTICE-02 | 已读回执 | `PUT /system-notices/{id}/read`，重复标记幂等 | P2 | 已实现 |
| FR-NOTICE-03 | 通知发布 | 管理端发布标题与正文；当前无编辑、停用、定时与展示范围配置 | P2 | 部分实现 |

### 4.2 基础数据管理（域代码 MD）

#### 4.2.1 待审批目录

**目标**：把供应商与院内提交的商品资料，按配置好的审批路由逐级审核，通过后才进入医院目录。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-MD-01 | 申请队列 | 按类型页签展示：新品准入、信息变更、资质更新、价格调整、停用申请；另提供「我的待办 / 已退回 / 已通过 / 已处理」视图 | P0 | 已实现 |
| FR-MD-02 | 新建申请 | 录入商品、供应商、厂家、注册证、价格、分类、UDI、储存条件、附件等；提交即生成审批单 | P0 | 已实现 |
| FR-MD-03 | 模板导入导出 | 按 34 列 Excel 模板导入；导出当前筛选结果；单附件 ≤20MB，每单 ≤10 个，校验文件签名 | P1 | 已实现 |
| FR-MD-04 | 多级审批 | 通过、退回修改、驳回；支持批量通过/退回/驳回，批量结果返回成功数、失败数与失败单号 | P0 | 已实现 |
| FR-MD-05 | 审批轨迹 | 详情页展示审批时间线、每轮动作、意见、操作人、变更差异 | P0 | 已实现 |
| FR-MD-06 | 退回重提 | 退回后可修改并重新提交，`approval_round + 1`，重新生成路由快照；驳回为终态，不可重提 | P0 | 已实现 |
| FR-MD-07 | 资质阅览 | 在审批前集中查看该申请的证照与附件，支持在线预览与下载 | P1 | 已实现 |
| FR-MD-08 | 重复校验 | 按 `sys_validation_rule.rule_code='pending_product_duplicate'` 配置的字段组合查重，默认商品名+规格+厂家+供应商+注册证 | P1 | 已实现 |
| FR-MD-09 | 指定负责人与补派 | 审批流程节点选择具体人员；提交时校验负责人必填、账号启用且具备目录审批权限；已生成的空负责人节点经预览确认后补派 | P0 | 已实现 |

**申请类型与状态（逐字）**

| 维度 | 取值 |
| --- | --- |
| `application_type` | `新品准入`、`信息变更`、`资质更新`、`价格调整`、`停用申请`（API 兼容 `new/change/qualification/price/disable`） |
| `approval_status` | `pending_initial`（待审批）、`pending_final`（流转中）、`pending_step_N`（第 N 级待审批）、`routing`（提交中间态）、`returned`（退回修改）、`rejected`（已驳回）、`approved`（已通过） |

**业务流转**

```mermaid
stateDiagram-v2
  [*] --> routing: 提交
  routing --> pending_step_1: 生成路由快照
  pending_step_1 --> pending_step_2: 达到最少通过人数
  pending_step_2 --> approved: 末级通过
  pending_step_1 --> returned: 退回修改
  pending_step_2 --> returned: 退回修改
  pending_step_1 --> rejected: 驳回
  pending_step_2 --> rejected: 驳回
  returned --> routing: 重新提交（轮次+1）
  approved --> [*]
  rejected --> [*]
```

**审批路由原理**

1. **只按功能节点选流**：`价格调整` 走 `batch-price-adjustment / price-adjustment-approval`，其余四类固定走 `pending-product-catalog / initial-review`。
2. **按适用范围优先级选唯一流**：科室级（3）> 角色级（2）> 全局（1）；同优先级存在多条启用流程时报「审批流程配置冲突」，不猜测。
3. **提交即固化快照**：把流程、步骤、审批人类型（角色/指定用户/科室负责人）、最少通过人数、是否允许自审批、数据范围写入 `pending_product_approval_route_step`；之后改配置不影响在途单。
4. **逐级顺序审批**：当前步骤达到 `min_approvals` 才进入下一级；同一人同一轮同节点只能投一次（唯一键 `(application_id, approval_round, step_order, actor_id)`）。
5. **通过后的落地动作**：新品准入插入/更新 `product`；信息变更、资质更新、价格调整同步目录并触发定数包价格重算；停用申请置 `product.status=0`；启用申请仅允许 `0→1` 且必须恰好更新 1 行。

**关键规则与异常**

- 高值属性切换前校验库存、定数包、唯一码、未完结申领，存在占用时拒绝并提示具体原因。
- 提交人为审批人且流程不允许自审批时，提交后不能审批自己的单据。
- 审批动作重复提交返回「当前审批节点已由本人处理，请勿重复提交」；单据已结束返回「当前审批单已结束，不能继续审批」。
- `routing` 为事务中间态，正常事务内即转 `pending_step_1`；若因异常残留，需要运维按单号修复（见 10.3 Q-04）。
- 科室负责人节点在生成路由时校验：`user_id` 必填、账号启用、所属科室匹配、同时具备 `pending-product-catalog` 读与写权限；禁止自审节点不得由提交人担任负责人。
- 存量空负责人节点通过「补派负责人」处理：仅更新本轮未办理且原负责人为空的 `dept_manager` 节点，逐节点写审计日志；预览后匹配结果变化需重新预览，不得重建审批路线或直接修改审批结果。
- 节点自审判定对所有用户生效，不再对 admin/system 账号或角色放行；RBAC 的全局管理权限仍保留（见 5.6、5.13）。
- 提交与终审分别校验主体档案和证照；退回重提、重新启用同样执行证照校验。
- 提交、修改与重提时校验最小采购量、中包装数量、采购包装数量为正整数；空值按 1 保存。
- 待审批目录侧边计数与待办列表使用同一可见性条件（节点资格、科室、数据范围、自审规则），计数与列表条数一致。

**接口**：`GET/POST /pending-product-applications`、`PUT /pending-product-applications/{no}/action`、`PUT /pending-product-applications/batch-action`、`PUT /pending-product-applications/{no}/update`、`PUT /pending-product-applications/{no}/resubmit`、`POST /pending-product-applications/{no}/attachments`、`GET /pending-product-applications/{no}/qualification-attachments`、`GET /pending-product-applications/export`、`GET /pending-product-applications/import-template.xlsx`、`POST /pending-product-applications/import`。

**验收要点**：两级审批全部通过后商品出现在医院目录；退回重提后旧轮次记录仍可追溯；批量操作失败单不阻塞成功单；并发两人审批同节点只有一人成功。

#### 4.2.2 医院目录

**目标**：提供全院唯一、可采购、可申领的商品主数据，并保证任何变更都经审批留痕。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-MD-10 | 目录查询 | 按商品编码/名称/规格/厂家/供应商/注册证/分类/集采/国产进口/启停等筛选；服务端分页 | P0 | 已实现 |
| FR-MD-11 | 目录详情 | 展示基础信息、采购与价格、资质与注册、管理属性、附件 | P0 | 已实现 |
| FR-MD-12 | 新增商品 | 保存时生成「新品准入」申请，不直接写目录；商品编码可手工指定，留空取招标子编码，再空则按 `SPD+6位` 生成 | P0 | 已实现 |
| FR-MD-13 | 编辑与批量修改 | 编辑、批量修改规格/分类/价格等，均按商品逐一生成「信息变更/价格调整」申请，不直接写目录 | P0 | 已实现 |
| FR-MD-14 | 启用/停用 | 停用转「停用申请」；启用仅允许停用商品，且必须命中 1 行 | P0 | 已实现 |
| FR-MD-15 | 导出 | 按当前筛选条件导出目录；目录不提供直接导入，批量变更走批量修改/审批 | P2 | 已实现 |
| FR-MD-16 | 附件 | 查看/下载商品附件；上传在待审批目录完成，审批通过后提升为正式附件 | P1 | 部分实现 |
| FR-MD-17 | 主体与证照校验 | 新品/信息变更/资质更新须关联已启用的供应商与厂家档案、填写注册证号与有效期；重新启用时复查目录原记录；同名档案需先人工核对 | P0 | 已实现 |
| FR-MD-18 | 采购数量正数校验 | 最小采购量、中包装数量、采购包装数量必须为正整数；空值按 1 处理；导入、MCP 下发与审批写入目录同口径 | P0 | 已实现 |

**目录字段（节选）**：`product_code`（唯一）、`product_name`、`spec_model`、`manufacturer_id`、`supplier_id`、`category_id`、`unit`、`purchase_price`、`retail_price`、`min_purchase_qty`、`purchase_unit`、`conversion_rate`、`purchase_package_qty`、`udi_code`、`registration_no`、`registration_expire_date`、`production_license_no`、`business_license_no`、`contract_code`、`is_high_value`、`is_quota_managed`、`is_cold_chain`、`is_chargeable`、`is_centralized`、`storage_condition`、`status`。

**业务规则**

- **编码唯一**：占用时提示「商品编码已存在，请更换商品编码」；编码生成在目录互斥锁 `catalog_admission_mutex` 下进行，避免并发重号。
- **停用影响**：停用后不再进入采购、申领、打包、补货候选；历史单据、库存、追溯不受影响。
- **高值/定数包/冷链属性互斥约束**：高值与冷链商品不得建立定数包模板；属性切换需通过专门校验。
- **分类口径**：商品目录的「商品分类」仅用于主数据维护与检索，不直接参与补货、定数包、日清、调价等策略；策略分类在配置中心独立建模（见 `docs/ARCHITECTURE.md`）。
- **主体关联**：供应商、厂家以主体 ID 关联，名称仅作快照与展示；同名启用档案存在多条时报错，不自动选择第一条（见 Q-34）。
- **证照校验**：注册证号与有效期必填；有效期已过、证照停用或未生效时拒绝；提交、终审、重新启用共用 `LicenseEligibilityService` 同一规则（见 Q-35）。
- **扩展字段**：V124 为申请与目录增加 `additional_fields`（JSON），用于存放本次申请/审核通过的扩展属性。
- **采购数量**：最小采购量、中包装数量、采购包装数量必须为正整数，空值按 1 保存；导入与 MCP 下发同口径，审批写入目录时以 1 兜底（V126 库级 CHECK）。

**接口**：`GET/POST /master-data/hospital-products`、`PUT /master-data/hospital-products/{productCode}`、`PUT /master-data/hospital-products/batch-edit`、`PUT /master-data/hospital-products/status`、`GET /master-data/hospital-products/export`、`GET /master-data/hospital-products/{productCode}`、`GET /master-data/hospital-products/{productCode}/attachments/{attachmentId}/file`。

**验收要点**：新增商品在审批通过前不出现在目录；停用商品不可被采购/申领选中；批量修改逐商品生成申请，不直接改目录。

#### 4.2.3 供应商与厂家

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-MD-20 | 供应商档案 | 编码、名称、统一社会信用代码（18 位校验）、联系人、电话、地址、证照、启停 | P0 | 已实现 |
| FR-MD-21 | 厂家档案 | 编码、名称、联系人、电话、地址、生产许可证、启停 | P0 | 已实现 |
| FR-MD-22 | 唯一性 | 供应商编码、信用代码唯一；厂家编码唯一 | P0 | 已实现 |
| FR-MD-23 | 启停而非删除 | 不提供物理删除，仅启用/停用，保留历史单据引用 | P0 | 已实现 |
| FR-MD-24 | 导入导出 | CSV 导入导出；导入按信用代码冲突时更新既有档案 | P2 | 已实现 |

**规则**：供应商以统一社会信用代码作为唯一业务标识，18 位校验；同码不同名、同名不同码视为冲突，需人工核对后修正。停用供应商不可用于新采购订单与收货，但历史单据可查询。新增或导入时的 `已批准/启用` 仅表示档案状态，**不表示**已完成独立资质审核；历史导入档案需核实后补正，不得按名称自动合并（见 Q-34）。

**接口**：`GET/POST /master-data/suppliers`、`PUT /master-data/suppliers/{supplierCode}`、`PUT /master-data/suppliers/status`、`GET /master-data/suppliers/export`、`POST /master-data/suppliers/import`；厂家对应 `/master-data/manufacturers` 同构。

#### 4.2.4 院区、科室与科室库房目录

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-MD-30 | 院区管理 | 编码、名称、地址、负责人、电话、排序、启停；编码自动生成 `XQ001` 形式 | P1 | 已实现 |
| FR-MD-31 | 科室管理 | 科室编码、名称、上级科室、所属院区、负责人、财务/成本映射、关联库房 | P0 | 已实现 |
| FR-MD-32 | 科室层级 | `sys_dept.parent_id` 支持多级；数据范围「本部门及下级」当前实现仅向下展开一层（见 10.3） | P1 | 部分实现 |
| FR-MD-33 | 科室库房目录 | 以「科室 × 库房 × 商品」维护可申领范围；来源 `manual/inventory/quota_template/safety_stock/warehouse_binding` | P0 | 已实现 |
| FR-MD-34 | 目录绑定校验 | 库房必须归属该科室，商品必须已绑定该库房；不满足时拒绝 | P0 | 已实现 |
| FR-MD-35 | 批量维护 | 按商品批量加入/移出目录；支持从库存、定数包模板、安全量同步生成 | P1 | 已实现 |
| FR-MD-36 | 目录可用性口径 | 列表分别展示目录状态与可用状态；批量启用、可选项与申领统一复查院区、科室、库房归属和商品状态，并返回具体阻断原因 | P0 | 已实现 |

**科室库房目录的业务意义**：它是「科室申领只看到本科室目录」的唯一数据来源。新建申领时目录查询条件为 `dept_id = 当前科室 AND warehouse_id = 目标库房 AND status=1`，不在目录中的商品即使全院有库存也不可见、不可选。

**可用性口径**：

- 目录 `status=1` 只代表人工授权；商品停用、科室/库房停用、库房归属变更、院区为空或院区不符时，目录仍保留但标记不可用，不得用于申领（见 Q-36）。中心库不再按“跨院区可用”放行，库房院区必须与科室院区一致（见 Q-44）。
- 同名科室以 `dept_code` 区分；解析科室、库房以唯一命中为条件，出现重名时报错并提示核对档案。
- 手工来源与自动来源分别处理：解绑、换科、停用、恢复时逐条复查，不自动恢复被人工禁用的记录。
- 跨院区供货授权只影响来源库选择，不会把跨院区目录行变为可用（见 Q-44）。

**删除保护**：科室存在活动子科室、用户、库房、未完结申领时禁止删除；库房存在库存、收货、盘点、打包、定数包时禁止删除；院区当前**未做**引用校验（见 10.3 Q-05）。

**接口**：`GET/POST /master-data/campuses`、`PUT /master-data/campuses/{campusCode}`、`PUT /master-data/campuses/delete`；`GET/POST /master-data/departments`、`PUT /master-data/departments/{deptCode}`、`PUT /master-data/departments/delete`、`GET/PUT /master-data/departments/{deptCode}/warehouses`；`GET/POST /master-data/department-warehouse-catalogs`、`PUT /master-data/department-warehouse-catalogs/{catalogId}`、`PUT /master-data/department-warehouse-catalogs/delete`。

#### 4.2.5 库房与货位

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-MD-40 | 库房档案 | 编码、名称、类型（一级/中心、二级、三级/科室库）、所属科室、院区、收货开关 `receiving_enabled` | P0 | 已实现 |
| FR-MD-41 | 库房类型约束 | 二级/三级/科室库必须关联唯一启用科室，且与科室同院区 | P0 | 已实现 |
| FR-MD-42 | 货位管理 | 货位编码、名称、所属库房、启停；同库房内货位编码唯一 | P1 | 已实现 |
| FR-MD-43 | 库房商品绑定 | 维护库房可管理商品，单次 ≤500 条，仅启用商品 | P0 | 已实现 |
| FR-MD-44 | 收货开关 | `receiving_enabled=0` 的库房不能作为收货目标库房 | P0 | 已实现 |
| FR-MD-45 | 跨院区供货授权 | 仅用于申领配送：维护一级/中心库对目标院区/科室/库房的供货授权（有效期、审批依据）；同院区无需授权；时段重叠拒绝、撤销留痕；未命中有效授权时跨院区来源库不可选 | P0 | 已实现 |
| FR-MD-46 | 收货库房供货路线 | 科室收货库房必须存在同院区供货一级/中心库或有效跨院区授权；非科室库绑定科室时要求库房与科室同院区 | P0 | 已实现 |

**规则**：一级库用于采购收货与向科室配送；二级/三级库用于科室签收后的库存与消耗；跨库房转移必须同院区（科室退库限本库房→同院区中心库）。

- 授权粒度 `campus`（目标院区）/`department`（院区 + 科室）/`warehouse`（院区 + 科室 + 库房），源库与目标院区不得相同（表约束）。
- 授权创建与撤销写审计；历史配送记录、库房关系或 TEST 数据不得作为共享依据（见 Q-40）。
- 授权源库必须为启用的一级/中心库且院区归属有效；目标必须为启用院区下的科室库房；同院区授权直接拒绝。
- 授权状态派生 `生效中/未生效/已到期/已撤销/归属异常`；撤销仅允许未到期授权，并提示未完成的申领、拣配与签收将被拦截。
- 按科室或院区授权时，范围内后续新增的合规收货库自动适用；授权不改变各库房独立出库与签收记账。
- 授权入口位于「库房/货位管理」，需 `warehouse-location-management:authorize`。

**接口**：`GET/POST /master-data/warehouses`、`PUT /master-data/warehouses/{warehouseCode}`、`PUT /master-data/warehouses/delete`、`GET/POST /master-data/warehouses/{warehouseCode}/locations`、`PUT/DELETE /master-data/warehouses/{warehouseCode}/locations/{locationId}`、`GET /master-data/warehouses/{warehouseCode}/products`；跨院区授权：`GET/POST /master-data/warehouses/supply-grants`、`GET /master-data/warehouses/supply-grants/options`、`PUT /master-data/warehouses/supply-grants/{id}/revoke`。

#### 4.2.6 证照管理

**目标**：把商品、供应商、厂家、合同的证照统一台账化，并在准入、采购、收货前做有效性拦截。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-MD-50 | 证照台账 | 类型 `product/supplier/manufacturer/contract`；关联主体、证照号、签发日、有效期、附件 | P0 | 已实现 |
| FR-MD-51 | 有效性派生 | 由有效期与状态派生 `valid/not_effective/expired/invalid`，列表用彩色标签展示 | P0 | 已实现 |
| FR-MD-52 | 续证 | 续证日期必须为今天及以后且晚于原有效期；不得更换主体；原证照须有效 | P0 | 已实现 |
| FR-MD-53 | 版本历史 | 新增/修改/续证均写 `license_revision` 不可变快照，可查看历史版本与当时附件 | P0 | 已实现 |
| FR-MD-54 | 并发编辑 | `revision_no` 乐观锁；冲突提示「证照已被其他用户修改」 | P1 | 已实现 |
| FR-MD-55 | 准入拦截 | 商品准入、采购订单提交/发送前校验证照，命中过期/失效/未生效即拒绝并列出证照名；收货经采购订单继承该校验 | P0 | 已实现 |
| FR-MD-56 | MCP 来源保护 | `source_product_id` 非空的证照禁止本地编辑/续证/删除/换附件，须在 MCP-UI 处理 | P0 | 已实现 |
| FR-MD-57 | 统一校验复用 | 提交、终审、重新启用、退回重提共用同一证照与主体有效性校验；停用或到期后区分新采购、存量使用与历史查询，不批量清除库存关系 | P1 | 已实现 |

**规则**：证照类型 + 名称必填；签发日不得晚于有效期；附件单文件限制与商品附件一致；证照**无审批流、无主动到期通知/待办**（到期通过工作台预警与准入拦截体现，见 10.3 Q-06）。

- 长期有效、豁免品类与必备证照清单尚未形成统一口径，当前固定要求填写有效期，长期有效证照可能被误拦（见 Q-35）。

**接口**：`GET/POST /licenses`、`PUT/DELETE /licenses/{id}`、`PUT /licenses/{id}/renew`、`GET /licenses/{id}/history`、`POST /licenses/{id}/attachments`。

### 4.3 定数包管理（域代码 QP）

#### 4.3.1 定数包模板维护

**目标**：把低值耗材按固定数量定义为标准包，使科室可以“按包申领、按包扫码、按包消耗”。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-QP-01 | 模板列表 | 按模板编码/名称、商品编码/名称筛选；展示包内数量、参考单价、版本、启停 | P0 | 已实现 |
| FR-QP-02 | 新建模板 | **单商品 + 包内数量**；包内数量按基本单位规范化；采购单位按换算率折算 | P0 | 已实现 |
| FR-QP-03 | 模板版本 | 同编码再次保存即 `version_no+1`，旧版自动 `is_current=0,status=0`；按模板编码只读查询历史。新建限全院单品模板，名称跟随商品 | P0 | 已实现 |
| FR-QP-04 | 唯一性 | 同一商品只允许一个启用中的模板（`dept_id` 为空），重复报错「同一商品已存在启用中的定数包模板」 | P1 | 已实现 |
| FR-QP-05 | 属性拦截 | 高值、冷链商品禁止建立定数包模板 | P0 | 已实现 |
| FR-QP-06 | 参考价 | 只读展示「目录基本单价 × 包内数量」，模板本身不维护打包价 | P1 | 已实现 |
| FR-QP-07 | 模板编码 | 默认「商品编码 + 3 位序号」，保证可读且唯一 | P2 | 已实现 |

> **设计说明**：当前模板是“一商品一数量”的简单包，不是多组件 BOM；不支持打包优先级、所属库房，模板本身不维护打包价，`dept_id` 固定为空（无科室专属模板）。需要组合包或科室专属模板时，应作为后续需求评审（见 10.3 Q-07）。

**业务流转**：选择商品 → 填包内数量、单位、模板编码/名称 → 保存生成新版本 → 安全量/申领/打包按当前版本取数。

**接口**：`GET/POST /quota-packages/templates`、`PUT /quota-packages/templates/{templateCode}/enable`、`PUT /quota-packages/templates/{templateCode}/disable`。

#### 4.3.2 定数安全量

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-QP-10 | 安全量维护 | 按科室 + 商品 + 模板维护 `min_qty/max_qty`。相同包规换版沿用安全量，数量或单位变化时停用并提示复核。已停用、已删除或过期版本不参与推荐 | P1 | 已实现 |
| FR-QP-11 | 唯一性 | 同科室同商品唯一 | P1 | 已实现 |
| FR-QP-12 | 用途 | 用于工作台低库存计数与申领时推荐模板；**不参与补货公式** | P1 | 已实现 |

**接口**：`GET/POST /quota-packages/safety`（新增与更新均走 POST 保存）。

#### 4.3.3 打包任务确认

**目标**：把中心库散货按模板打成定数包，并保证打包过程可预占、可取消、可重算。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-QP-20 | 可打包散货 | 仅 `is_quota_managed=1`、非高值、非冷链、启用的一级/中心库、`available_qty>0` 且未过期的批次可打包。创建、分配、重算、确认时复核资格和效期，停用后仍可取消或终止 | P0 | 已实现 |
| FR-QP-21 | 创建任务 | 按模板与包数创建；不足一整包时按最小整包数截断，需二次确认（`allowPartial + expectedPackableCount`） | P0 | 已实现 |
| FR-QP-22 | 散货预占 | 创建即按 FEFO 预占 `available → locked`，写 `quota_packing_task_reservation`（`reserved`） | P0 | 已实现 |
| FR-QP-23 | 确认打包 | 校验锁定数 → 消耗预占散货（`quota_pack_out`）→ 逐包生成 `pending_print` 标签 → 任务置 `confirmed` | P0 | 已实现 |
| FR-QP-24 | 取消/终止/重算 | 取消释放预占；终止释放/回滚并结束（已确认任务要求标签未进入配送及之后环节）；重算时可用散货不足则置 `need_recalculate` | P0 | 已实现 |
| FR-QP-25 | 并发保护 | 任务、预占、余额均加行锁；确认使用带旧状态更新 | P0 | 已实现 |

**状态（逐字）**

| 对象 | 状态 | 允许流转 |
| --- | --- | --- |
| `quota_packing_task.status` | `pending_confirm` / `confirmed` / `cancelled` / `terminated` / `need_recalculate` | `pending_confirm → confirmed/cancelled/need_recalculate`；`need_recalculate → pending_confirm`（重算成功）/`terminated`；`confirmed → terminated`（标签均未进入配送/签收/消耗/结算）；`cancelled`/`terminated` 终态 |
| `quota_packing_task_reservation.status` | `reserved` / `consumed` / `released` / `terminated` | 确认 → `consumed`；取消 → `released`；终止 → `terminated` |

**业务流转**

```mermaid
flowchart LR
  A[选择模板/包数] --> B{可打包整包数}
  B -->|不足| C[二次确认部分打包]
  B -->|足够| D[创建任务 pending_confirm]
  C --> D
  D --> E[FEFO 预占散货 locked]
  E --> F[确认打包]
  F --> G[消耗散货 + 生成 N 个标签 pending_print]
  G --> H[任务 confirmed]
  D --> I[取消: 释放预占]
  D --> J[需重算: need_recalculate]
```

**接口**：`GET/POST /quota-packages/packing-tasks`、`PUT /quota-packages/packing-tasks/{taskNo}/confirm`、`PUT /quota-packages/packing-tasks/{taskNo}/cancel`、`PUT /quota-packages/packing-tasks/{taskNo}/terminate`、`PUT /quota-packages/packing-tasks/{taskNo}/recalculate`。

#### 4.3.4 定数包标签与解包

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-QP-30 | 标签列表 | 按标签号、模板、商品、库房、状态筛选；展示来源批次与包内数量 | P0 | 已实现 |
| FR-QP-31 | 标签打印 | 仅 `pending_print/available` 可打印；打印后由操作人确认实物出纸，按 `expectedPrintCount` 防重登记，再置 `available`，`print_count+1`。取消或失败不登记 | P0 | 已实现 |
| FR-QP-32 | 标签内容 | Code128 条码承载 `label_no`；字段白名单：标签号、商品名、模板名、库房、数量、批次、操作人 | P1 | 已实现 |
| FR-QP-33 | 解包 | 仅 `available` 可解包；锁定并核对来源批次商品、库房、正数量及合计后按批次 `quota_unpack_in` 回散货，标签置 `void`。终止任务时先核对全部未作废标签 | P0 | 已实现 |
| FR-QP-34 | 标签追溯 | 标签创建即生成追溯单元（`udi_code = 'QP-' + labelNo`，`unique_code = labelNo`），支持扫码查询 | P0 | 已实现 |

**标签状态（逐字）**：`pending_print`（待打印）→ `available`（可用）→ `delivered`（配送中）→ `signed`（已签收）→ `consumed`（已消耗）→ `settled`（已结算）；异常分支 `void`（已作废）。`picked` 为历史/兼容状态，当前配送流程使用 `delivered`。

**业务规则**：打印前必须已生成标签；解包与打印都要求标签未被配送/签收；召回可将 `pending_print/available/delivered/signed` 自动解包作废（见 4.5.4）。

**接口**：`GET /quota-packages/labels`、`PUT /quota-packages/labels/{labelNo}/print`、`PUT /quota-packages/labels/{labelNo}/unpack`、`GET /print-templates/label-print`。

#### 4.3.5 定数包事件与可打包散货快照

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-QP-40 | 事件流水 | 记录 `pack_confirm`、`label_print`、`delivery_out`、`unpack_to_loose`、`terminate_to_loose`、`recall_unpack_to_loose` 等事件，含前后状态、数量变化、操作人、时间 | P1 | 已实现 |
| FR-QP-41 | 可打包散货 | 按库房/商品汇总可打包散货数量、已预占、可打包包数，供打包任务选择 | P1 | 已实现 |
| FR-QP-42 | 只读查询 | 事件与快照均只读，不允许修改历史 | P0 | 已实现 |

**接口**：`GET /quota-packages/events`、`GET /quota-packages/packable-loose-stock`。

**验收要点（定数包）**：打包确认后库存散货减少、标签数为包数；解包后散货回补、标签作废；重复确认不产生第二套标签；高值/冷链商品无法建模板。

### 4.4 供应链业务（域代码 SC）

#### 4.4.1 采购管理

**目标**：把“科室需求 / 补货建议”收敛为可审批、可拆分、可跟踪的采购计划与订单。

页面含五个页签：**智能补货分析、采购需求、采购计划、采购订单、订单跟踪**。

##### （1）智能补货分析

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-01 | 周期分析 | 选择周期（5/15/30/45/60 天，默认 30 天），按“中心库 + 商品”汇总历史拣配出库、当前可用库存与建议采购量 | P1 | 已实现 |
| FR-SC-02 | 生成需求 | 勾选分析行生成采购需求，分析单标记为已生成，避免重复转需求 | P1 | 已实现 |
| FR-SC-03 | 调整量 | 允许在分析结果上调整建议量，但生成需求时必须与分析商品一致 | P1 | 已实现 |

**计算口径**：统计窗口内 `spd_delivery_order` 状态为 `picked/signed` 的配送数量作为周期需求，`公式建议量 = 周期出库量 − 一级库当前可用库存`（不足 0 取 0）；公式建议量 > 0 时，`推荐采购量 = max(公式建议量, 商品最小采购量)` 并向上取整到最小采购量的整数倍，否则推荐量为 0。不扣减在途，也不加安全库存。分析结果落 `purchase_replenishment_analysis(_item)`，状态 `analyzed`，转需求后 `demand_created`。

**接口**：`GET /purchase-orders/smart-replenishment-analysis?periodDays=30`、`GET /purchase-orders/product-selection`。

##### （2）采购需求

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-10 | 需求录入 | 选择科室、商品、数量、紧急程度、期望到货、备注；保存为草稿 | P0 | 已实现 |
| FR-SC-11 | 提交审核 | 草稿 → 待审核；提交后不可直接改数量 | P0 | 已实现 |
| FR-SC-12 | 审核 | 通过 → 已审核；驳回 → 已驳回；审核人由审批流 `demand-review` 决定 | P0 | 已实现 |
| FR-SC-13 | 转计划 | 勾选已审核需求，生成一张采购计划；需求置 `planned` | P0 | 已实现 |
| FR-SC-14 | 需求查询 | 按需求号、科室、商品、状态、时间筛选；显示建议采购量来源 | P1 | 已实现 |

**状态**：`draft`（草稿）→ `pending_review`（待审核）→ `approved`（已审核）→ `planned`（已转计划）；驳回为 `rejected`。仅 `pending_review` 可审核，更新带旧状态条件。

**数量校验**：采购需求与采购订单数量必须是商品最小采购量的正整数倍；保存需求、转订单时均校验。

##### （3）采购计划（混合计划）

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-20 | 生成混合计划 | 一张计划包含多个商品、多个配送商，不按供应商或高低值拆计划 | P0 | 已实现 |
| FR-SC-21 | 逐条指定配送商 | 仅草稿且审批未开始时允许逐条修改配送商 | P0 | 已实现 |
| FR-SC-22 | 计划审批 | 按 `purchase-management / plan-approval` 审批流；无金额或品类条件 | P0 | 已实现 |
| FR-SC-23 | 自动拆单 | 审批通过后在同一事务内按 `supplier_id` 分组，每组生成一张采购订单 | P0 | 已实现 |
| FR-SC-24 | 计划执行 | 计划置 `executed`；多单时计划不记录单一订单号，返回值给出 `orderNos` | P0 | 已实现 |
| FR-SC-25 | 历史兼容 | 已审批未执行的旧计划允许再次执行，重复执行幂等返回已有订单 | P1 | 已实现 |

**状态**：`draft`（草稿）→ `approved`（已审批）→ `executed`（已转订单）；驳回 `rejected`。审批通过即拆单并置 `executed`，因此页面“转订单”按钮仅对历史 `approved` 计划可达。

**拆单规则**：订单来源 `order_source='plan'`、采购类型 `purchase_type='regular'`、状态直接为 `approved`、预计到货默认 +7 天、记录 `source_plan_id`；同一计划生成的订单共享来源计划号，便于追溯。

##### （4）采购订单

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-30 | 订单录入 | 支持来源为计划、需求或手工；明细含商品、数量、单位、预估单价 | P0 | 已实现 |
| FR-SC-31 | 提交审批 | `draft → pending_approval`；审批节点 `order-approval` | P0 | 已实现 |
| FR-SC-32 | 审批 | 通过 `approved`；驳回 `rejected` | P0 | 已实现 |
| FR-SC-33 | 发送供应商 | `approved → sent`，记录发送时间；MCP 场景由同步任务上传订单数据，订单状态仍由本动作推进 | P0 | 已实现 |
| FR-SC-34 | 关闭 | 需 `已收货数量 ≥ 采购数量` 且填写关闭原因；`→ closed` | P0 | 已实现 |
| FR-SC-35 | 作废 | 仅 `draft/pending_approval/approved` 且填写原因；`→ voided` | P0 | 已实现 |
| FR-SC-36 | 跟踪与附件 | 订单跟踪记录、备注、附件上传与下载 | P1 | 已实现 |
| FR-SC-37 | 履约进度 | 按明细展示采购量、已收量、剩余量、履约百分比 | P0 | 已实现 |
| FR-SC-38 | 数量倍数校验 | 采购需求/订单数量必须为商品最小采购量的正整数倍；转订单时再次校验 | P0 | 已实现 |

**状态（逐字）**：`draft`（草稿）、`pending_approval`（待审批）、`approved`（已审批）、`sent`（已发送）、`closed`（已关闭）、`voided`（已作废）、`rejected`（已驳回）。

**动作前置条件**

| 动作 | 允许状态 | 额外校验 |
| --- | --- | --- |
| `submit` | draft | 至少一条明细，数量 > 0 |
| `approve/reject` | pending_approval | 审批流权限与数据范围 |
| `send` | approved | 仅状态校验；供应商/商品启用状态在建单时已校验 |
| `close` | approved / sent | 已收货量 ≥ 采购量，原因必填 |
| `void` | draft / pending_approval / approved | 原因必填；已产生收货的订单不可作废 |

**接口**：`GET/POST /purchase-orders`、`GET /purchase-orders/{orderNo}`、`PUT /purchase-orders/{orderNo}/action`、`POST /purchase-orders/{orderNo}/remarks`、`GET/POST /purchase-orders/{orderNo}/attachments`、`GET/POST /purchase-orders/demands`、`PUT /purchase-orders/demands/{demandNo}/action`、`GET /purchase-orders/plans`、`POST /purchase-orders/plans/from-demands`、`GET /purchase-orders/plans/{planNo}`、`PUT /purchase-orders/plans/{planNo}/items/{itemId}/supplier`、`PUT /purchase-orders/plans/{planNo}/action`、`GET /purchase-orders/{orderNo}/tracking`。

##### （5）订单跟踪

以时间线展示订单创建、提交、审批、发送、关闭/作废等事件；每条记录含事件类型、事件状态、备注、时间。收货当前不写订单跟踪记录；跟踪只追加，不修改历史。

**验收要点（采购）**：混合计划审批后按配送商生成多张订单且金额合计等于计划；重复审批不重复拆单；超量收货被拒；已收货订单不可作废；关闭必须填原因。

#### 4.4.2 收货验收

**目标**：对供应商到货做实物、批次、效期、证照与 UDI 的核对，只有合格数量进入可用库存。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-40 | 待收货/已验收列表 | 按收货单号、采购单号、供应商、库房、状态、时间筛选；`statusGroup=pending/completed` | P0 | 已实现 |
| FR-SC-41 | 采购收货 | 选择已审批/已发送采购订单，带入明细与剩余可收量 | P0 | 已实现 |
| FR-SC-42 | 临时收货 | 无采购订单时选择供应商与商品，直接收货；不纳入 MCP 履约对接 | P1 | 已实现 |
| FR-SC-43 | MCP 供货草稿 | 供应商在 MCP 申报供货后，SPD 生成 `draft` 收货单，带 MCP 来源标识、原申报单号与明细 | P0 | 已实现 |
| FR-SC-44 | 批次与效期 | 录入生产批号、生产日期、有效期、灭菌批号；生产日期 ≤ 今天，生产日期 ≤ 有效期 | P0 | 已实现 |
| FR-SC-45 | 合格/不合格 | 每行填收货量、合格量、不合格量、不合格原因；`合格 + 不合格 = 收货量` | P0 | 已实现 |
| FR-SC-46 | UDI/唯一码 | 高值行录入 UDI（唯一码由系统按件生成）；有 UDI 时数量必须为 1，UDI 全局唯一 | P0 | 已实现 |
| FR-SC-47 | 审核入库 | `draft → approved`，逐行写批次、余额、库存事件，并回写采购已收量 | P0 | 已实现 |
| FR-SC-48 | 拒收 | `draft → rejected`；全部不合格时审核自动转拒收 | P0 | 已实现 |
| FR-SC-49 | 最小采购量倍数 | 收货数量（实收）与验收合格数量必须为商品最小采购量的正整数倍；不满足时拒绝保存或审核 | P0 | 已实现 |

**状态**：`draft`（待验收）、`approved`（已入库）、`rejected`（已拒收）。仅 `draft` 可审核/拒收，无取消/作废。

**审核入库的写入内容**

1. 校验库房 `receiving_enabled=1`、采购订单状态 `approved|sent`、供应商一致、商品启用。
2. 以 `FOR UPDATE` 再次计算剩余可收量，超出则整单失败（不做部分入库）。
3. 每行生成 `inventory_batch`：系统批号 `PC+yyyyMMdd+5位`、生产批号、生产/有效期、`batch_unit_price = 验收时医院目录采购价`、`ownership_type='hospital_owned'`、`settlement_mode`（按商品属性：普通低值 `purchase_in`、定数包 `department_consumption`、高值 `actual_sale`）。
4. 仅 `qualified_quantity > 0` 建批次与余额（`receiveAvailable`，事件 `purchase_receive_in`）；不合格数量只保留在收货明细。
5. 回写 `purchase_order_item.received_quantity`，并生成采购入库结算（见 4.6.1）。
6. 高值合格行按件生成唯一码与 `center_inbound` 追溯事件，写入 `inventory_batch_trace_code`。

**关键规则**

- **过期拦截**：有效期早于今天的批次不得进入可用库存；FEFO 扣减默认排除过期批次。
- **剩余可收量**：`quantity − received_quantity`，同时做“按商品汇总”和“指定明细”两级校验；MCP 草稿创建时还会把其他草稿的占用计入。
- **MCP 差异**：MCP 明细必须落在原申报采购行与申报数量内，不得换采购单；SPD 自建收货在审核时才校验剩余量。
- **幂等**：收货审核以 `receiving_status='draft'` 条件更新；MCP 提交使用 `messageId + payload_hash + supply_no` 幂等。
- **最小采购量倍数**：收货数量与验收合格数量必须为商品最小采购量的正整数倍；保存与审核均校验，不满足整单失败。

**接口**：`GET/POST /receiving-orders`、`PUT /receiving-orders/{no}`、`PUT /receiving-orders/{no}/action`、`PUT /receiving-orders/{no}/approve`、`PUT /receiving-orders/{no}/reject`、`GET /receiving-orders/purchase-order/{orderNo}/items`。

**验收要点**：合格量进入可用库存、不合格量不进入；超收整单失败且库存不变；重复审核只入库一次；过期批次不可入库；高值 UDI 数量不为 1 时拒绝。

#### 4.4.3 库存管理

**目标**：回答“现在某个库房、某个商品、某个批次还有多少可用”，不承担流水查询职责。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-50 | 库存余额查询 | 按库房、科室、商品编码/名称、厂家、供应商筛选；分页 | P0 | 已实现 |
| FR-SC-51 | 数量口径 | 展示可用、锁定、隔离三量，以及定数包内数量与合计（在途字段当前无展示与写入） | P0 | 已实现 |
| FR-SC-52 | 金额 | 按批次单价计算库存金额，汇总到列表 summary | P1 | 已实现 |
| FR-SC-53 | 定数包库存视图 | 以包为单位展示待打印/可用/已签收包的编号、数量、来源批次 | P1 | 已实现 |
| FR-SC-54 | 唯一码库存视图 | 按唯一码/UDI 展示在库单件、批次、库房、科室 | P1 | 已实现 |
| FR-SC-55 | 批次查询 | 盘点、调价按系统批号查询批次与库存分布 | P1 | 已实现 |

> **产品边界**：库存管理只做余额查询。库存变动过程统一在「库存交易流水」中查询，两者不混排（见 `AGENTS.md` 产品边界）。

**接口**：`GET /inventory/balances`、`GET /inventory/loose-stock`、`GET /inventory/quota-package-stock`、`GET /inventory/unique-code-stock`、`GET /inventory/batches`。

#### 4.4.4 库存交易流水

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-60 | 流水查询 | 按事件号、业务单号、业务类型、交易类型、库房、科室、商品、批次、时间筛选 | P0 | 已实现 |
| FR-SC-61 | 交易类型 | 入库、打包、解包、二级/三级出入库、供应商退货、批次调价（价值变动） | P0 | 已实现 |
| FR-SC-62 | 事件详情 | 展示变动前后数量、单价、金额、来源单据、操作人、快照字段、追溯关联数 | P0 | 已实现 |
| FR-SC-63 | 汇总 | 入库量、出库量、净变动、变动金额、调价价值变化 | P1 | 已实现 |
| FR-SC-64 | 快照来源 | 区分 `captured`（发生时采集）与 `legacy_backfill`（历史回填） | P1 | 已实现 |

**交易类型（逐字）**

| code | 中文 | 类别 |
| --- | --- | --- |
| `receiving_in` | 验收入库 | quantity |
| `quota_pack_in` | 打包入库 | quantity |
| `quota_unpack` | 解包 | quantity |
| `secondary_in` / `secondary_out` | 二级库入库/出库 | quantity |
| `tertiary_in` / `tertiary_out` | 三级库入库/出库 | quantity |
| `supplier_return_out` | 供应商退货出库 | quantity |
| `batch_price_adjustment` | 批次调价 | valuation |

**规则**：事件不可修改、不可删除（数据库触发器强制）；金额 = 变动数量 × 当时批次单价；调价事件记录旧价、新价、影响数量与价值变化。

**接口**：`GET /inventory/events`、`GET /inventory/events/{eventNo}`、`GET /inventory/events/options/transaction-types`。

#### 4.4.5 补货任务与缺货提醒

**目标**：把“科室库存低于下限”转化为可执行的补货动作。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-70 | 缺货任务列表 | 按科室、商品、状态、时间筛选；展示下限、当前量、建议补货量 | P1 | 已实现 |
| FR-SC-71 | 生成缺货任务 | 手工选择科室/商品/下限/当前量/补货天数，按公式生成 | P1 | 已实现 |
| FR-SC-72 | 智能补货分析 | 按 5/7/15/30 天窗口统计科室消耗，生成分析结果与建议 | P1 | 已实现 |
| FR-SC-73 | 分析转申领 | 勾选分析结果生成科室申领单，分析置 `generated` | P1 | 已实现 |
| FR-SC-74 | 缺货概览 | 首页与列表统计待补货任务数 | P2 | 已实现 |

**计算口径**：`周期出库量 = 指定天数内该科室该商品的消耗数量（排除已 reversed 的消耗单）`；`建议补货量 = max(周期出库量 − 当前库存, 0)`，允许人工调整。智能分析另有一套基于库存事件的口径，二者**尚未统一**（见 10.3 Q-08）。

**状态**：`shortage_replenishment_task.status = 'pending_replenish'`（待补货）。当前**没有关闭/完成接口**，概览却按 `status <> 'closed'` 统计，因此 `closed` 永远不会出现（见 10.3 Q-09）。

**接口**：`GET /operational-closure/lists/shortage`、`POST /operational-closure/shortage/generate`、`POST /operational-closure/shortage/smart-analysis`。

#### 4.4.6 拣配配送

**目标**：按申领单把散货、定数包、高值唯一码从一级库配送到科室，并在签收时完成账务转移。

页面含三个页签：**拣配管理、科室退货确认、召回确认**。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-80 | 待拣申领 | 列出 `approved/partial_picked` 申领单及明细，计算已拣与剩余数量 | P0 | 已实现 |
| FR-SC-81 | 散货拣配 | 选择批次可用散货，按数量扣减，生成配送单（`delivery_type='loose'`） | P0 | 已实现 |
| FR-SC-82 | 定数包拣配 | 扫描/选择可用标签，标签 `available → delivered`，生成配送单（`package`） | P0 | 已实现 |
| FR-SC-83 | 高值唯一码拣配 | 扫描唯一码占用，不扣库存，`picked_quantity` 累加（`unique_code`） | P0 | 已实现 |
| FR-SC-84 | 拣配记录 | 查询历史配送单及明细、签收时间、来源申领 | P1 | 已实现 |
| FR-SC-85 | 科室签收 | 科室确认收货，来源库出库 + 目标库入库，配送单 `picked → signed` | P0 | 已实现 |
| FR-SC-86 | 签收幂等 | 已签收再次请求直接返回成功，不重复入库 | P0 | 已实现 |
| FR-SC-87 | 部分拣配 | 多次拣配累计，申领单在全部满足前为 `partial_picked` | P0 | 已实现 |
| FR-SC-88 | 科室退货确认 | 处理科室发起的退库单，确认后库房间转移 | P1 | 已实现 |
| FR-SC-89 | 召回确认 | 处理召回单的到库确认 | P1 | 已实现 |
| FR-SC-99 | 配送路线与目的库校验 | 拣配、签收、移动端任务统一按申领保存的来源库/收货库校验；配送单写入目的库，目的库与申领收货库不一致时拒绝签收 | P0 | 已实现 |
| FR-SC-108 | 预占与部分签收 | 散货、高值拣配先 `available→locked` 预占，定数包按标签占用；签收按数量/标签/唯一码部分确认，未签部分释放回一级库。退回定数包保留原绑定历史，允许原申领补拣或匹配的新申领再次拣配，同时至多一个有效占用 | P0 | 已实现 |

**配送单状态**：`picked`（已拣配/在途）→ `signed`（已签收）；异常 `cancelled`（仅零数量场景）。

**签收的账务处理**

| 配送类型 | 来源库 | 目标库 | 事件 |
| --- | --- | --- | --- |
| 散货 | 按 `spd_delivery_batch` 原批次扣减 | 同批次入库到科室库 | `delivery_sign_in` |
| 定数包 | 标签 `delivered → signed`，包数量入科室库 | 科室库 | `quota_package_delivery_sign_in` |
| 高值 | 按唯一码对应批次 `transferSpecificBatch` | 科室库，唯一码 `signed` | `warehouse_transfer_out/in` |

**规则**：一张配送单对应一条申领明细；高值拣配只占用不扣减，签收才转移；配送单签收以 `status='picked'` 条件更新收口；召回中的标签不得签收（见 4.5.4）。

- 拣配与签收必须使用申领保存的来源库；来源库停用、院区不符或授权失效时任务不可拣配或签收。配送单 `destination_warehouse_id` 固化目的库，签收时与申领收货库比对。
- 预占与部分签收：散货、高值拣配写 `spd_delivery_reservation` 并 `available→locked`；签收按预占消耗入库，未签数量释放回一级库可用。定数包按标签 `delivered` 占用，未签标签退回 `available`；高值按唯一码选择签收，未签唯一码恢复 `in_stock` 并释放预占。
- 移动端拣配与签收任务只展示路线有效的记录；授权撤销或到期后未完成任务被拦截（历史可见性见 Q-43）。
- 来源库目前按名称与保存路线比对，同名库房存在误判风险（见 Q-42）。

**接口**：`GET /operational-closure/picking/requisitions`、`GET /operational-closure/picking/package-labels`、`GET /operational-closure/picking/unique-codes`、`GET /operational-closure/picking/loose-stock`、`POST /operational-closure/picking/confirm-loose`、`POST /operational-closure/picking/confirm`、`POST /operational-closure/picking/confirm-high-value`、`PUT /operational-closure/deliveries/{deliveryNo}/sign`、`GET /operational-closure/lists/delivery`、`GET /operational-closure/picking/recall-receipts`。

**验收要点**：三种拣配都生成 `PS` 配送单；签收后来源库减少、科室库增加；重复签收不重复入库；高值拣配不扣库存、签收才转移；部分拣配后剩余量正确。

#### 4.4.7 科室申领

**目标**：科室只申领“本科室目录”内的商品，经审批后进入拣配。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-90 | 历史申领优先 | 进入页面先展示历史申领单汇总与明细；点击“新建申领”才加载目录 | P0 | 已实现 |
| FR-SC-91 | 本科室目录 | 目录仅取 `department_warehouse_catalog`，按目标库房过滤；不展示全院目录 | P0 | 已实现 |
| FR-SC-92 | 申领类型 | 类型来自字段字典 `requisition_type`，缺省 `regular_requisition`（常规申领） | P1 | 已实现 |
| FR-SC-93 | 三种明细 | 高值（`high_value`）、定数包（`quota_package`）、散货（`loose`）可混单 | P0 | 已实现 |
| FR-SC-94 | 提交 | 生成 `SL` 单号，状态 `pending_approval` | P0 | 已实现 |
| FR-SC-95 | 审批 | 通过可调整审批数量；驳回置 `rejected`；已开始拣配的明细不可改量 | P0 | 已实现 |
| FR-SC-96 | 智能申领 | 按科室消耗与库存生成建议申领，确认后批量生成申领单 | P1 | 已实现 |
| FR-SC-97 | 履约进度 | 展示申请量、审批量、已拣量、剩余量、履约百分比 | P1 | 已实现 |
| FR-SC-98 | 跨院区与可用性校验 | 申领逐条检查商品启用、库房与科室商品组合、目录可用性；跨院区须命中有效期内 `campus_supply_grant` | P0 | 已实现 |
| FR-SC-107 | 申领数量整数校验 | 申领数量与审批调整数量必须为正整数，不支持小数；定数包包数同样必须为正整数 | P0 | 已实现 |

**状态**：`pending_approval`（待审批）→ `approved`（已通过）→ `partial_picked`（部分拣配）→ `picked`（已拣配）；驳回 `rejected`。`draft/signed/cancelled` 为历史/预留状态，当前流程不写入。

**业务流转**

```mermaid
flowchart LR
  A[进入申领页] --> B[历史申领单]
  B --> C[新建申领]
  C --> D[加载本科室目录]
  D --> E[选择商品/数量/类型]
  E --> F[提交 SL 单 pending_approval]
  F --> G{审批}
  G -->|通过| H[approved 进入待拣列表]
  G -->|驳回| I[rejected]
  H --> J[拣配]
  J --> K[partial_picked/picked]
```

**关键规则**

- 创建时逐条再次校验商品在本科室目录内，防止前端绕过。
- 目录行显示启用不代表可申领：创建与审批时复查目录可用性、商品状态与跨院区授权，阻断时返回具体原因。
- 审批通过**不自动生成补货任务或拣配单**，申领单只进入待拣列表，由拣配人员手工拣配（见 10.3 Q-10）。
- 科室数据范围：非全部数据权限用户只能查看本科室申领；写操作校验目标库房归属与同院区。
- 来源库解析统一为：同院区启用供货库，或命中有效跨院区授权；存在多个候选时必须显式选择；审批时锁定路线，后续改配置不影响在途单。
- 收货库房必须与科室同院区且启用；跨院区授权不改变目录可用性（见 Q-44）。
- 申领数量必须为正整数：散货、高值、定数包（折算后的基础数量）均不支持小数；审批调整数量与智能申领数量同口径。

**接口**：`GET /operational-closure/requisitions/options`、`GET /operational-closure/requisitions/departments/{deptCode}/warehouses`、`POST /operational-closure/requisitions`、`PUT /operational-closure/requisitions/{no}/action`、`GET /operational-closure/requisitions/{no}/items`、`GET /operational-closure/lists/requisition`、`POST /operational-closure/requisitions/smart-analysis`、`POST /operational-closure/requisitions/from-smart-analysis`。

#### 4.4.8 科室消耗与反消耗

**目标**：记录科室真实使用，按批次扣减科室库存，并生成对应结算。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-100 | 扫码解析 | 输入商品码/唯一码/标签码，解析出商品、批次、可用数量 | P0 | 已实现 |
| FR-SC-101 | 散货消耗 | 按科室库房 + 商品 FIFO 扣减，写 `department_consumption_out` | P0 | 已实现 |
| FR-SC-102 | 定数包消耗 | 扫描定数包标签，整包按来源批次扣减，标签 `signed → consumed` | P0 | 已实现 |
| FR-SC-103 | 高值消耗 | 必须扫描唯一码，且唯一码为 `signed`；写 `manual_high_value` 消耗 | P0 | 已实现 |
| FR-SC-104 | 消耗单 | 生成 `XH` 单号，状态 `confirmed`，明细含商品、批次、数量、单价、金额、追溯码 | P0 | 已实现 |
| FR-SC-105 | 反消耗 | 生成 `FXH` 红冲单，回补库存，消耗单置 `reversed` | P0 | 已实现 |
| FR-SC-106 | 消耗查询 | 按单据、科室、商品、时间、状态查询，展示金额与结算关联 | P1 | 已实现 |
| FR-SC-109 | 三级库转移与高值领用 | 扫码出二级库时，散货/解包后定数包同步转入该科室三级库并写 `tertiary_in`；高值未绑患者只登记领用、转三级库且不结算，绑患者才消耗结算 | P0 | 已实现 |
| FR-SC-116 | 消耗幂等 | 科室消耗支持 `operationId`；重复提交返回原消耗单，不重复出库与结算 | P0 | 已实现 |

**消耗来源（`related_biz_type`）**：`inventory`（普通散货）、`manual_high_value`（手工高值）、`quota_package_label`（定数包扫码）、`high_value_tertiary_transfer`（高值未绑患者领用转三级库）。

**反消耗的前置条件（全部满足才允许）**

1. 消耗单存在且状态为 `confirmed`；
2. 关联结算单尚未确认（`pending_confirm` 可回退，`confirmed` 拒绝）；
3. 未关联已核验发票；
4. 未开始审批流程。

反消耗执行：锁消耗单 → 锁结算单 → 写红冲单（`flush_type='reverse_consumption'`、`status='approved'`）→ 按原明细回补库存（`department_consumption_reverse_in`）→ 删除待确认结算明细并重算金额，空单删除 → 消耗单 `reversed`。

**规则**：消耗金额 = 数量 × 批次单价（定数包按包结算单价折算）；反消耗不修改历史库存事件，而是追加正向事件；同一消耗重复反消耗只成功一次。

- **三级库**：科室存在三级库时，二级库扫码消耗产生的散货按批次转入三级库（`tertiary_in`），定数包解包为散货转入；消耗明细记录 `tertiary_warehouse_id` 与 `tertiary_in_event_id`。科室存在多个三级库时拒绝并要求指定。
- **高值患者绑定**：手工高值消耗必须带 `patientNo`；未绑定患者只允许“领用转入三级库”，不生成结算（`related_biz_type='high_value_tertiary_transfer'`）。
- **消耗幂等**：客户端可传 `operationId`，唯一键兜底；重复提交返回原消耗单与金额，不重复写库存事件或结算明细。

**接口**：`POST /operational-closure/consumptions`、`GET /operational-closure/consumptions/resolve`、`PUT /operational-closure/consumptions/{consumptionNo}/reverse`、`POST /udi-traceability/quota-packages/consume`。

#### 4.4.9 盘点管理

**目标**：以实盘数量校正账面，差异通过审批后写库存调整事件。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-110 | 动态盘 | 选择库房与商品，带入账面数量，录入实盘数量 | P1 | 已实现 |
| FR-SC-111 | 范围盘点 | 按高值/收费/非收费/定数包范围生成盘点单与明细 | P1 | 已实现 |
| FR-SC-112 | 差异计算 | `diff_qty = actual_qty − system_qty`；正数盘盈、负数盘亏 | P1 | 已实现 |
| FR-SC-113 | 盘点审批 | 按 `stocktaking-management / stocktaking-approval` 审批 | P0 | 已实现 |
| FR-SC-114 | 差异调账 | 审批通过后按差异写 `stocktaking_profit` / `stocktaking_loss` 事件并更新余额 | P0 | 已实现 |
| FR-SC-115 | 并发保护 | 存在锁定库存（打包预占）时禁止盘点；调账前校验快照事件未变化 | P0 | 已实现 |

**状态**：`draft`（草稿/待审批）→ `approved`（已审批并调账）。

**规则**：盘点不改变批次单价；范围盘盈要求本库房该商品只有一个来源批次，否则拒绝并提示「盘盈无法唯一确定本库房来源批次，请按批次盘点或先登记合法收货来源」；盘亏按 FIFO 扣减；盘点单审批后不可再改明细。**注意**：盘点预览当前按 `账面−实盘` 展示，与后端方向相反（Q-31）。

**接口**：`POST /inventory/stocktaking`、`POST /inventory/stocktaking/sheets`、`POST /inventory/stocktaking/sheets/preview`、`GET/PUT /inventory/stocktaking/{no}/items`、`PUT /inventory/stocktaking/{no}/approve`、`GET /inventory/stocktaking`。

#### 4.4.10 退货管理

**目标**：处理科室退回中心库、以及退回供应商两类场景，保证库存与结算口径清晰。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SC-120 | 科室退库 | 二级库 → 同院区中心库；先预占 `available → locked`，中心库确认后转移 | P1 | 已实现 |
| FR-SC-121 | 供应商退货 | 从库存批次直接退供应商，事件 `supplier_return_out` | P1 | 已实现 |
| FR-SC-122 | 三种选择 | 按批次、唯一码、定数包选择退货对象 | P1 | 已实现 |
| FR-SC-123 | 幂等 | 请求携带 `requestKey`（32 位），重复提交返回原单 | P0 | 已实现 |
| FR-SC-124 | 取消 | 待确认退库可取消，逐条释放预占 | P1 | 已实现 |
| FR-SC-125 | 退货队列 | 拣配页“科室退货确认”页签处理待确认退库 | P1 | 已实现 |

**状态**：`pending_confirm`（待确认）→ `confirmed`（已确认）/ `cancelled`（已取消）；供应商退货创建即 `confirmed`。

**规则**：退货不生成结算单，也不冲减已生成结算；已结算批次退供应商的账务影响需财务线下处理（见 10.3 Q-11）。

**接口**：`GET/POST /stock-returns`、`PUT /stock-returns/{no}/warehouse-confirm`、`PUT /stock-returns/{no}/cancel`、`GET /stock-returns/picking-queue`。

**验收要点（供应链）**：申领目录不含非本科室商品；拣配数量不超过申领剩余量；签收幂等；消耗后库存减少且结算明细生成；反消耗后库存回补、结算明细回退；盘点差异方向与调账事件一致；退货幂等且释放预占。

### 4.5 专项与合规（域代码 QC）

#### 4.5.1 UDI / 唯一码追溯

**目标**：以稳定追溯主键串联高值单件与低值定数包的全生命周期，支持正向追踪与反向溯源。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-QC-01 | 追溯主档 | `udi_trace_code` 以 `trace_code_id` 为稳定主键；`udi_code`、`unique_code` 全局唯一 | P0 | 已实现 |
| FR-QC-02 | 双追溯范围 | `trace_scope='high_value'`（收费耗材单件）、`'low_value_quota_pack'`（低值定数包） | P0 | 已实现 |
| FR-QC-03 | 生命周期状态 | 在库、已申领、已拣配、患者绑定、已配送、已签收、已消耗、已结算、已隔离、召回在途、已作废 | P0 | 已实现 |
| FR-QC-04 | 事件时间线 | 按 `udi_trace_event` 展示供应商发货、中心入库、申领、拣配、签收、计费、结算、召回等事件 | P0 | 已实现 |
| FR-QC-05 | 多维查询 | 关键词（UDI/唯一码/标签号/模板码/模板名/商品编码/名称/批号）、范围、状态、科室、批次、事件类型 | P0 | 已实现 |
| FR-QC-06 | 汇总指标 | 在库、已申领、已签收、已消耗、已结算、异常数量 | P1 | 已实现 |
| FR-QC-07 | 扫码入口 | 标签号、`unique_code`、`udi_code` 三路匹配；高值与定数包统一入口 | P0 | 已实现 |
| FR-QC-08 | 导出 | 前端 CSV 导出，无服务端导出与导出审计 | P2 | 部分实现 |

**状态（逐字）**：`in_stock`、`requisitioned`、`delivery_picked`、`patient_bound`、`delivered`、`signed`、`consumed`、`settled`、`isolated`、`recall_in_transit`、`cancelled`、`void`。

**追溯链**

```mermaid
flowchart LR
  S[供应商发货<br/>supplier_ship] --> C[中心库入库<br/>center_inbound]
  C --> R[科室申领<br/>requisitioned]
  R --> P[拣配占用<br/>delivery_picked]
  P --> G[科室签收<br/>signed]
  G --> T[高值计费/整包消耗<br/>consumed]
  T --> J[结算<br/>settled]
  R -.-> B[患者绑定<br/>patient_bound]
  G -.-> B
  C -.-> I[召回隔离<br/>isolated]
```

**关键规则**

- 业务表一律持久化 `trace_code_id`；UDI/唯一码文本仅用于展示与接口传输，不能作为关联主键。
- 低值定数包的追溯码由标签生成：`udi_code='QP-'+labelNo`、`unique_code=labelNo`，与真实 GS1 UDI 无关。
- 时间线按业务发生顺序展示，不按事件号排序（历史实现曾按 event_no 排序导致倒序，需以 `event_time` 为准）。

**接口**：`GET /udi-traceability/summary`、`GET /udi-traceability/records`、`GET /udi-traceability/records/{code}`、`GET /udi-traceability/options`、`POST /udi-traceability/quota-packages/sign`、`POST /udi-traceability/quota-packages/consume`。

#### 4.5.2 收费耗材明细查询与高值计费

**目标**：回答“哪一件高值耗材、用在哪个患者、由哪个科室计费、金额多少”，并以此作为扣减库存的唯一依据。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-QC-10 | 收费明细查询 | 按患者、商品、日期、住院号、UDI/唯一码、供应商、厂家、注册证、目录字段查询 | P0 | 已实现 |
| FR-QC-11 | 明细字段 | 收费单号、来源系统、外部收费号、手术号、UDI、唯一码、追溯主键、科室、患者号、商品、数量、金额、状态、计费时间 | P0 | 已实现 |
| FR-QC-12 | 患者绑定 | 将追溯单元绑定患者号、脱敏姓名、科室、位置；写绑定记录 | P0 | 已实现 |
| FR-QC-13 | 计费回传 | 接收 HIS/麻醉/手术系统的计费回调，按 `(source_system, external_charge_no)` 幂等，扣减唯一码对应批次 | P0 | 已实现 |
| FR-QC-14 | 回传校验 | 必须提供唯一码且数量 = 1；商品编码与追溯记录一致；金额不得为负；科室/患者必填 | P0 | 已实现 |
| FR-QC-15 | 计费后动作 | 唯一码置 `consumed`、写追溯事件、生成实销结算明细、写审计 | P0 | 已实现 |
| FR-QC-16 | 手工建单 | 旧接口 `POST /high-value/charges` 仅创建 `charge_ready` 记录，不扣库存 | P2 | 部分实现（待收敛） |

**高值边界（必须遵守）**

1. 科室领出/签收只是批次从中心库转移到科室库，**不代表已使用**，不扣减。
2. 只有收到计费回传（或手工高值消耗且唯一码已签收）才扣减库存并记录使用。
3. 同一唯一码只能计费一次；重复回传按幂等返回原结果，内容不一致则报错。
4. 当前**没有退费/红冲接口**，`high_value_charge` 无 `refunded` 状态；计费扣减不可反冲（见 10.3 Q-12）。

**收费明细数据来源**：`high_value_charge` + `udi_trace_code` + `inventory_batch`；患者姓名取脱敏字段；`inpatientNo` 与 `patientNo` 当前都过滤 `patient_no`，手术信息只有 `operation_no`，无独立住院号字段（见 10.3 Q-13）。

**接口**：`GET /operational-closure/lists/high-value`、`POST /operational-closure/high-value/patient-bindings`、`POST /operational-closure/high-value/billing-callback`、`POST /operational-closure/high-value/charges`。

#### 4.5.3 冷链监控

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-QC-20 | 冷链接口 | 记录库房、商品、温度、严重程度、发生时间、处理状态 | P1 | 已实现 |
| FR-QC-21 | 异常登记 | 手工登记温度异常，落 `pending_dispose` | P1 | 已实现 |
| FR-QC-22 | 异常查询 | 按时间、库房、商品、状态查询 | P1 | 部分实现 |
| FR-QC-23 | 处置闭环 | 记录处置人、处置措施、结论、关闭时间 | P1 | 待建 |
| FR-QC-24 | 设备接入 | 对接温湿度监测设备，自动采集与阈值告警 | P2 | 待建 |

**当前能力边界**：只有“库房 + 商品 + 单一温度点 + 严重程度”的手工登记，没有监测点、设备号、温度上下限、处置结论字段；没有处置/关闭接口，`pending_dispose` 会永久停留；列表筛选未生效，商品选项未按 `is_cold_chain` 过滤。上述为明确的建设缺口（见 10.3 Q-14）。

**接口**：`GET /operational-closure/cold-chain/options`、`POST /operational-closure/cold-chain/exceptions`、`GET /operational-closure/lists/cold-chain`。

#### 4.5.4 召回与隔离

**目标**：对问题批次做“退回中心库（召回）”或“原地冻结（隔离）”，并阻断后续拣配、签收、消耗。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-QC-30 | 召回发起 | 按商品 + 批号（系统批号或生产批号）+ 库房范围检索候选库存 | P0 | 已实现 |
| FR-QC-31 | 召回退库 | `business_type='recall'`：从各库房退回指定中心库，状态 `pending_receipt → received` | P0 | 已实现 |
| FR-QC-32 | 原地隔离 | `business_type='isolate'`：`available → isolated`，写 `recall_isolate` 事件，状态 `isolated` | P0 | 已实现 |
| FR-QC-33 | 定数包处理 | 自动解包 `pending_print/available/delivered/signed` 标签为 `void`，写 `recall_unpack_to_loose` | P0 | 已实现 |
| FR-QC-34 | 预占释放 | 释放该批次打包预占，任务置 `need_recalculate` | P0 | 已实现 |
| FR-QC-35 | 高值同步 | 唯一码置 `recall_in_transit/isolated`，`risk_level='exception'`，配送绑定标记召回 | P0 | 已实现 |
| FR-QC-36 | 召回确认 | 拣配页“召回确认”页签确认到库，唯一码恢复 `in_stock` | P1 | 已实现 |
| FR-QC-37 | 消耗拦截 | 已解包标签不可扫码消耗；召回在途唯一码不可拣配/签收/计费 | P0 | 已实现 |
| FR-QC-38 | 解隔离 | 将 `isolated_qty` 恢复为可用 | P1 | 待建 |

**状态**：`pending_receipt`（待召回入库）、`received`（已召回入库）、`isolated`（已隔离）。

**规则**：召回候选按商品 + 批号 + 范围（全部/一级/二级/三级）检索；召回自动排除中心库并要求指定目的中心库；隔离留在原库房。**无解隔离接口**，隔离库存只能通过盘点/调整间接处理（见 10.3 Q-15）。

**接口**：`POST /operational-closure/recalls`、`GET /operational-closure/recalls/batches`、`GET /operational-closure/recalls/inventory`、`GET /operational-closure/picking/recall-receipts`、`PUT /operational-closure/picking/recall-receipts/{recallNo}`。

#### 4.5.5 PDA 离线记录

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-QC-40 | 离线上传 | 接收 PDA 设备编号、操作类型、原始载荷，落 `pda_offline_record` | P2 | 部分实现 |
| FR-QC-41 | 回放状态 | 记录 `replayed` 状态供审计查询 | P2 | 部分实现 |
| FR-QC-42 | 业务重放 | 按操作类型真正重放签收/拣配/消耗 | P2 | 待建 |

**当前边界**：上传只落一条记录，`payload` 为固定壳（`{"source":"offline","result":"replayed"}`），**不重放业务**；移动端只有 Android Keystore 加密的本地操作日志，没有完整离线队列（见 10.3 Q-16）。

**接口**：`POST /operational-closure/pda/offline-upload`、`GET /operational-closure/lists/pda`。

### 4.6 结算与财务（域代码 FN）

#### 4.6.1 结算对账

**目标**：按批次快照的结算点自动归集供应商应结金额，形成可确认的结算单。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-FN-01 | 自动生成 | 收货审核、消耗确认、高值计费后按结算点自动生成结算明细与结算单 | P0 | 已实现 |
| FR-FN-02 | 三种结算点 | `purchase_in`（入库结算）、`department_consumption`（消耗结算）、`actual_sale`（实销结算） | P0 | 已实现 |
| FR-FN-03 | 归集规则 | 每张结算单对应一个供应商 + 一个期间（`YYYY-MM`）；同一供应商同一期间可因多次触发产生多张结算单，系统不做唯一归集 | P0 | 已实现 |
| FR-FN-04 | 来源唯一 | `settlement_bill_item` 以 `(source_biz_type, source_biz_id)` 唯一，重复触发不重复计入 | P0 | 已实现 |
| FR-FN-05 | 结算确认 | `pending_confirm → confirmed`，走 `settlement-confirm` 审批；确认后标记追溯已结算 | P0 | 部分实现（API 已通，页面无按钮） |
| FR-FN-06 | 手工补结算 | 按结算模式 + 日期区间（≤31 天）+ 可选供应商，补齐缺失明细 | P1 | 部分实现（API 已通，页面无入口） |
| FR-FN-07 | 结算查询 | 按商品属性、科室、追溯码、商品、日期查询；汇总单数、供应商数、包数、数量、金额 | P1 | 已实现 |
| FR-FN-08 | 结算调整/取消 | 对已生成结算单调整金额或取消 | P2 | 待建 |

**结算单状态**：`pending_confirm`（待确认）→ `confirmed`（已确认）。DDL 默认 `draft` 未使用。

**生成触发与来源**

| 结算点 | 触发时机 | 来源业务 | 数量/单价口径 |
| --- | --- | --- | --- |
| `purchase_in` | 收货审核通过 | `receiving_order_item` | 合格量 × 批次单价 |
| `department_consumption` | 消耗单确认（含定数包扫码） | `department_consumption_item` | 消耗量 × 消耗单价 |
| `actual_sale` | 高值计费回传成功 | `high_value_charge` | 计费金额；单价 = 金额/数量 |

**金额精度**：单价与金额 `DECIMAL(18,4)`；结算金额按 `HALF_UP` 保留 4 位；数量必须为正整数。

**关键规则**

- 结算明细一旦生成即锁定价格快照，后续批次调价不影响已生成明细。
- 已确认结算不可被反消耗回退；反消耗只能回退 `pending_confirm` 的明细。
- 结算确认后回写追溯状态 `settled`；入库结算还需回查由该批次打包且已消耗的定数包。
- 当前页面**未接入“确认结算”和“手工补结算”按钮**，能力只在 API 层（见 10.3 Q-17）。

**接口**：`GET /operational-closure/lists/settlement`、`POST /operational-closure/settlements/generate`、`PUT /operational-closure/settlements/{settlementNo}/confirm`。

#### 4.6.2 红冲管理

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-FN-10 | 红冲单 | 记录被红冲消耗单、类型、状态、备注、时间 | P0 | 已实现 |
| FR-FN-11 | 红冲列表 | 按单号、科室、商品、时间查询 | P1 | 已实现 |
| FR-FN-12 | 红冲详情 | 展示原消耗、红冲事件、受影响的待确认结算明细 | P1 | 已实现 |
| FR-FN-13 | 红冲审批 | 红冲前走审批流 | P2 | 待建（当前直接 `approved`） |

**规则**：红冲由“反消耗”触发，见 4.4.8；红冲单不可编辑，只能追加；红冲后原消耗单状态 `reversed`，库存回补，待确认结算明细删除并重算。

**接口**：`GET /operational-closure/red-flush/options`、`GET /operational-closure/red-flush/{flushNo}`、`GET /operational-closure/lists/red-flush`。

#### 4.6.3 价格调整

**目标**：在不改变库存数量的前提下，修正已入库批次的采购价，并留下价值变动流水。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-FN-20 | 调价申请 | 选择批次（系统批号）、新单价、原因；生成 `TJ` 单号 | P1 | 已实现 |
| FR-FN-21 | 旧价校验 | 审批时校验批次当前价 = 申请时旧价，避免并发错改 | P0 | 已实现 |
| FR-FN-22 | 审批 | `draft → approved`，按 `price-adjustment-approval` 审批 | P0 | 已实现 |
| FR-FN-23 | 价值流水 | 按库房汇总四量，写 `batch_price_adjustment` 价值事件（旧价/新价/影响数量/价值变化） | P0 | 已实现 |
| FR-FN-24 | 定数包价格刷新 | 刷新未结算定数包的结算单价 | P1 | 已实现 |
| FR-FN-25 | 驳回 | 驳回调价申请 | P2 | 待建 |

**影响范围**：已入库但未生成结算的批次会按新价结算；已生成的结算明细价格快照不变；收货金额与库存数量不受影响。

**接口**：`GET/POST /inventory/batch-price-adjustments`、`PUT /inventory/batch-price-adjustments/{adjustmentNo}/approve`。

#### 4.6.4 发票管理

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-FN-30 | 发票登记 | 供应商、发票代码、发票号码、开票日期、金额、税额、备注 | P1 | 已实现 |
| FR-FN-31 | 唯一性 | `(supplier_id, invoice_code, invoice_number)` 唯一 | P0 | 已实现 |
| FR-FN-32 | 发票核验 | `pending_verification → verified` | P0 | 已实现 |
| FR-FN-33 | 关联结算 | 可关联同供应商结算单 | P1 | 部分实现（前端未传） |
| FR-FN-34 | 部分开票 | 按结算金额累计控制可开票额度、释放作废额度 | P2 | 待建 |

**状态**：`pending_verification`（待核验）→ `verified`（已核验）；无驳回/作废状态。

**规则**：发票金额 `DECIMAL(18,2)`；关联结算单时必须同供应商；当前无累计开票额校验，也无部分开票与尾差处理（见 10.3 Q-18）。

**接口**：`GET/POST /invoices`、`PUT /invoices/{invoiceNo}/verify`。

### 4.7 运营与决策（域代码 OD）

#### 4.7.1 运营驾驶舱

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-OD-01 | 月度指标 | 本月消耗额、上月、环比、科室数、重点监控预警数 | P1 | 已实现 |
| FR-OD-02 | 结构对比 | 高值 / 低值收费 / 低值不收费三类占比与环比 | P1 | 已实现 |
| FR-OD-03 | 趋势 | 近 12 个月消耗趋势 | P1 | 已实现 |
| FR-OD-04 | 排行 | 科室 TOP8、重点商品 TOP8（本月 vs 上月） | P1 | 已实现 |
| FR-OD-05 | 库存不足 | 6 条重点商品库存不足提示 | P2 | 已实现 |
| FR-OD-06 | 快照刷新 | 每日 00:05 重算当月与上月，启动回填近 12 个月 | P1 | 已实现 |

**口径**：驾驶舱读取 `operation_cockpit_snapshot` 月度快照，因此为 **T-1**；历史月不再刷新；API 读取快照时**未追加数据权限**，科室级用户可能看到全院数据（见 10.3 Q-19）。

**接口**：`GET /operation-cockpit`。

#### 4.7.2 报表中心

| 报表 | 指标口径 | 过滤 | 导出 | 状态 |
| --- | --- | --- | --- | --- |
| SPD-HIS 收费核对 | 按日期 + 科室 + 患者 + 商品聚合；SPD 消耗 = 低值消耗 + 高值计费；HIS = `his_charge_detail`；风险类型：疑似串换、漏计费、重复计费、一致 | 近 30 天默认；日期、科室、商品、患者、风险类型、仅异常 | Excel；PDF 走浏览器打印 | 已实现 |
| 供应商供货明细台账 | 合格量 × 单价；仅 `approved` 且合格量 > 0 | 收货日期、供应商、分类、科室、中选 | Excel/PDF | 已实现 |
| 集采执行进度 | 完成率 = 累计采购量 / 年度任务量；本期按区间，累计为年初至查询日，含未审核收货 | 收货日期、批次、分类、科室 | Excel/PDF | 已实现 |
| 全院物资进销存汇总 | 期初、入库、退货、领用、消耗、报废、期末及金额，取 `inventory_daily_summary` | 业务日期、库房、分类、物资属性 | Excel/PDF | 已实现 |
| 进销存商品明细 | 当前批次可用库存（实为库存余额明细） | 8 个字段关键词 | 无 | 已实现 |

**规则与边界**

- 「报表中心」已不是独立菜单，`/features/report-center` 重定向到 SPD-HIS 核对；各报表通过功能码单独授权。
- 进销存汇总依赖 T-1 日结，当日变动不入表；商品明细实际是“当前余额”，不是期间进销存，口径需在页面上明确标注（见 10.3 Q-20）。
- 导出统一 `export.xlsx`；PDF 为前端打印，不生成服务端文件。

**接口**：`GET /report-center/spd-his-reconciliation`、`/supplier-delivery-ledger`、`/centralized-procurement-progress`、`/inventory-movement-summary`、`/inventory-products`，以及对应 `export.xlsx`。

### 4.8 系统管理（域代码 SYS）

#### 4.8.1 用户管理

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SYS-01 | 用户列表 | 按用户名、姓名、科室、状态、角色筛选；分页 | P0 | 已实现 |
| FR-SYS-02 | 新增/编辑 | 用户名唯一、手机号唯一；科室可选（未选择时为空）；启用/禁用 | P0 | 已实现 |
| FR-SYS-03 | 分配角色 | 一个用户可多角色；多角色数据范围取 `MIN(data_scope)`（数值最小，不等价于“最严”，见 5.13） | P0 | 已实现 |
| FR-SYS-04 | 重置密码 | 管理员重置为临时密码；用户首次登录后自行修改 | P0 | 已实现 |
| FR-SYS-05 | 删除保护 | `admin` 不可删除；当前为软删除，未校验关联业务数据 | P0 | 部分实现 |

**接口**：`GET/POST /users`、`PUT /users/{userId}`、`PUT /users/reset-password`、`PUT /users/roles`（分配角色）、`PUT /users/delete`。

#### 4.8.2 角色权限

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SYS-10 | 角色管理 | 角色编码唯一、角色名称、描述、启停、排序 | P0 | 已实现 |
| FR-SYS-11 | 菜单权限 | 勾选功能码，决定页面可见与读接口 | P0 | 已实现 |
| FR-SYS-12 | 按钮权限 | 勾选 `:write` 与动作码，决定写操作 | P0 | 已实现 |
| FR-SYS-13 | 数据权限 | 全部/本部门/本部门及下级/仅本人/自定义部门 | P0 | 已实现 |
| FR-SYS-14 | 自定义部门 | 选择多个部门写入 `sys_role_dept` | P1 | 已实现 |

**接口**：`GET/POST /users/roles`、`PUT /users/roles/{roleId}`、`PUT /users/roles/delete`、`PUT /users/roles/permissions`、`PUT /users/roles/data-permission`、`GET /users/permissions`。

#### 4.8.3 审批流设置

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SYS-20 | 流程列表 | 按功能、节点、关键字、状态筛选；展示步骤与版本 | P0 | 已实现 |
| FR-SYS-21 | 流程维护 | 选择功能 + 节点（9 个预置节点），设置适用范围、数据范围、启停、备注 | P0 | 已实现 |
| FR-SYS-22 | 步骤维护 | 每步设置审批人类型（角色/指定用户/科室负责人）、最少通过人数、是否允许自审批、数据范围 | P0 | 已实现 |
| FR-SYS-23 | 版本 | 修改步骤后 `revision_no` 递增；旧版本归档保留历史引用 | P1 | 已实现 |
| FR-SYS-24 | 目录流唯一 | 同一范围只允许一条启用的目录顺序审批流 | P0 | 已实现 |

**预置节点**：待审批目录（`initial-review`）、采购需求审核（`demand-review`）、采购计划审批（`plan-approval`）、采购订单审批（`order-approval`）、收货验收审批（`receiving-approval`）、科室申领审批（`requisition-approval`）、盘点审批（`stocktaking-approval`）、调价审批（`price-adjustment-approval`）、结算确认（`settlement-confirm`）。

**接口**：`GET/POST /approval-flows`、`GET /approval-flows/options`、`PUT /approval-flows/{flowId}`、`PUT /approval-flows/{flowId}/status`。

#### 4.8.4 系统配置

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SYS-30 | 配置列表 | 按配置类型、关键字、状态筛选；展示范围、键、值、生效方式、有效期、风险等级 | P1 | 已实现 |
| FR-SYS-31 | 新增/编辑 | 类型、范围、对象、键、值（JSON）、生效方式、失效日期、风险等级 | P1 | 已实现 |
| FR-SYS-32 | 启停 | 启用时校验同范围同键无生效冲突 | P0 | 已实现 |
| FR-SYS-33 | 默认配置 | 空表时写入医院信息、审批、权限、预警、日志、备份、HIS 集成等 8 个默认键 | P2 | 已实现 |
| FR-SYS-34 | MCP 连接配置 | 必须 global/default/realtime，值为合法 JSON | P0 | 已实现 |

**配置类型**：`base`（基础配置）、`workflow`（业务流程）、`permission`（权限）、`parameter`（参数）、`audit`（日志审计）、`data`（数据管理）、`integration`（系统集成）。

**现状说明**：8 个默认键中只有 `warning.stock.threshold`（其 `expiryWarningDays` 被工作台读取）被业务实际读取，其余为展示态；`integration.mcp-ui.connection` 不是默认 8 键之一，由管理员按需新增并被 MCP 上传任务读取。配置页会明确提示“未接入业务执行”。`effective_mode` 仅存储，没有调度器解释，定时生效不可用（见 10.3 Q-21）。

**接口**：`GET/POST /system-config`、`PUT /system-config/{configId}`、`PUT /system-config/{configId}/status`。

#### 4.8.5 字段管理

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SYS-40 | 字段选项 | 维护 `field_key`、选项值、显示名、排序、启停 | P1 | 已实现 |
| FR-SYS-41 | 已接入字段 | `receiving_type`、`supplier_type`、`supplier_grade`、`requisition_type` | P1 | 已实现 |
| FR-SYS-42 | 动态下拉 | 业务页面按 `field_key` 拉取启用选项 | P1 | 已实现 |
| FR-SYS-43 | 停用保护 | 已被历史单据使用的选项不物理删除，只停用 | P1 | 已实现 |

**规则**：新增选项不需要改表；服务端只校验选项是否存在且启用；前端可能缓存旧选项，提交停用值时应给出明确错误（见 10.3 Q-22）。

**接口**：`GET /system/field-options?fieldKey=`、`GET /system/field-options/fields`、`POST /system/field-options`、`PUT /system/field-options/{optionId}`、`PUT /system/field-options/{optionId}/delete`。

#### 4.8.6 配置命中说明

**目标**：解释“同一个配置键在多层范围下，最终哪条生效、是否冲突、值是否真的被业务使用”。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SYS-50 | 命中查询 | 输入配置类型、配置键、业务上下文（用户/模块/库房/科室/院区/医院/租户） | P1 | 已实现 |
| FR-SYS-51 | 优先级判定 | 用户 > 模块 > 仓库 > 科室 > 院区 > 医院 > 租户 > 系统专用 > 默认 | P0 | 已实现 |
| FR-SYS-52 | 冲突提示 | 同一配置键在同一优先级存在多条有效候选时判定为冲突，不选择最终值 | P0 | 已实现 |
| FR-SYS-53 | 候选明细 | 逐条标记命中、被覆盖、冲突、匹配原因 | P1 | 已实现 |
| FR-SYS-54 | 执行说明 | 标注该配置是否真正被业务执行，避免“配了但没用” | P1 | 已实现 |

**约束**：只有启用、已到生效时间、未过期的记录参与匹配；不同配置键互不覆盖；只有更粗范围才构成继承，同级不是继承。

**接口**：`GET /config-hit-explanation`。

#### 4.8.7 打印模板

> 菜单位于「定数包管理 → 打印模板调整」，但模板能力属系统级配置，故在本节描述。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SYS-60 | 模板维护 | 模板编码、名称、类型、字段、纸张宽高、启停 | P1 | 已实现 |
| FR-SYS-61 | 多模板 | 同类型可配置多个模板，按类型取默认 | P1 | 已实现 |
| FR-SYS-62 | 字段白名单 | 标签号、商品名、模板名、库房、数量、批次、操作人 | P1 | 已实现 |
| FR-SYS-63 | 打印 | Zebra Browser Print 输出 ZPL，Code128 承载标签号；浏览器降级为纯文本 | P1 | 已实现 |
| FR-SYS-64 | 预览与打印选择 | 打印前预览、选择打印机、二维码 | P2 | 待建 |

**当前边界**：无预览、无打印机选择；自定义字段 code 会渲染为 `-`；标签只有一维码，没有二维码；打印成功后前端才回调计数（见 10.3 Q-23）。

**接口**：`GET/POST /print-templates`、`GET /print-templates/{templateType}`、`GET /print-templates/label-print`、`PUT /print-templates/by-id/{id}`、`PUT /print-templates/{templateType}`。

#### 4.8.8 系统操作记录

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SYS-70 | 审计查询 | 按操作人、操作类型、业务类型、业务单号、IP、关键字、时间查询 | P0 | 已实现 |
| FR-SYS-71 | 审计详情 | 展示操作前后数据、备注、时间 | P1 | 已实现 |
| FR-SYS-72 | 导出 | 当前页 9 列导出 JSON（前端） | P2 | 部分实现 |
| FR-SYS-73 | 覆盖范围 | 33 处业务服务显式调用（v1.0 基线，v1.1 增补补派与授权），无 AOP 自动覆盖 | P1 | 部分实现 |

**规则**：审计只追加；当前只写 `operator_name`，`operator_id` 与 `before_data` 恒空；无服务端导出、无保留清理任务（见 10.3 Q-24）。

**接口**：`GET /audit-logs`、`GET /audit-logs/{id}`。

#### 4.8.9 AI 助手

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-SYS-80 | 模型列表 | 获取可用的模型配置 | P2 | 已实现 |
| FR-SYS-81 | 问答 | 悬浮窗对话，回答业务口径与操作问题 | P2 | 已实现 |
| FR-SYS-82 | 只读边界 | 不执行业务写操作；回答仅供辅助，业务数据以页面与接口为准 | P0 | 已实现 |

**接口**：`GET /ai-assistant/models`、`POST /ai-assistant/chat`。

### 4.9 移动端与 PDA（域代码 MOB）

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-MOB-01 | 移动上下文 | 获取当前用户、科室、库房、能力集 | P0 | 已实现 |
| FR-MOB-02 | 待办任务 | 签收、拣选、消耗三类任务列表与详情 | P0 | 已实现 |
| FR-MOB-03 | 整单签收 | 扫包码/唯一码/散货确认三类互斥，需完整核对后签收 | P0 | 已实现 |
| FR-MOB-04 | 移动拣选 | 散货、实际定数包、高值唯一码三类拣选 | P1 | 已实现 |
| FR-MOB-05 | 整包消耗 | 低值定数包整包消耗；高值拒绝 | P1 | 已实现 |
| FR-MOB-06 | 幂等与恢复 | `operationId` 唯一回执；内容不一致返回 409；核对摘要 HMAC 5 分钟；`recover` 只重出摘要不写库存 | P0 | 已实现 |
| FR-MOB-07 | 离线队列 | 无网络时缓存操作，恢复后按序重放 | P1 | 待建 |
| FR-MOB-08 | 摄像头扫码 | 摄像头识别条码/二维码 | P2 | 待建 |

**开关**：`spd.mobile.enabled` 默认 false，启用时必须配置 server-id；能力集按权限动态下发。

**接口**：`GET /mobile/context`、`GET /mobile/tasks`、`GET /mobile/tasks/{kind}/{id}`、`POST /mobile/scans/resolve`、`POST /mobile/operations/validate`、`POST /mobile/operations/recover`、`POST /mobile/operations`、`GET /mobile/operations/{operationId}`、`/mobile/picking/**`、`/mobile/consumption/**`。

### 4.10 MCP 集成（域代码 MCP）

**目标**：与供应商协同平台交换目录、订单、供货、验收、库存与结算数据，减少双端重复录入。

| 编号 | 功能点 | 说明 | 优先级 | 状态 |
| --- | --- | --- | --- | --- |
| FR-MCP-01 | 商品与证照接收 | MCP 下发商品/证照进入待审批目录；`syncId` 幂等、来源版本比较、附件限额 | P0 | 已实现 |
| FR-MCP-02 | 主数据上传 | 上传厂家、供应商、采购订单；60 秒定时、摘要跳过、失败落 `mcp_upload_state` | P1 | 已实现 |
| FR-MCP-03 | 二期履约同步 | 收货验收、采购入库、批次库存全量快照（受 `phase2Enabled` 控制） | P1 | 已实现 |
| FR-MCP-04 | 三期计划与结算 | Outbox 事件、revision、租约、指数退避、分片、回填/重试/重新发布 | P1 | 已实现 |
| FR-MCP-05 | 供货回传 | MCP 供货申报生成 SPD 收货草稿并占用量，返回回执 | P0 | 已实现 |
| FR-MCP-06 | 结算反馈 | 接收供应商确认/异议/撤回，校验版本与撤回人 | P1 | 已实现 |
| FR-MCP-07 | 专用安全 | 共享密钥 + 服务账户过滤器 | P0 | 已实现 |
| FR-MCP-08 | 双端开户与绑定 | 医院机构、供应商身份、绑定回执 | P2 | 待建 |
| FR-MCP-09 | 目录反向上传 | SPD 自建目录上传 MCP | P2 | 待建 |
| FR-MCP-10 | 事务内触发 | 业务事务提交即发送，而非定时扫描 | P2 | 待建 |
| FR-MCP-11 | 告警与待办 | 失败重试上限、超时告警、失败待办 | P2 | 待建 |

**集成开关**：`SPD_MCP_ENABLED`、`SPD_MCP_UPLOAD_ENABLED`、`SPD_MCP_PHASE2_UPLOAD_ENABLED`、`SPD_MCP_PHASE3_UPLOAD_ENABLED`、`SPD_MCP_SUPPLY_ENABLED`；页面 `phase2Enabled/phase3Enabled` 优先于环境变量，默认全关。

**接口**：`POST /mcp/receive`、`POST /mcp/phase3/supplies`、`GET /mcp/phase3/supplies/{key}`、`POST /mcp-phase3/backfill`、`POST /mcp-phase3/retry/{id}`、`POST /mcp-phase3/republish/{kind}/{source}`、`GET /mcp-phase3/status`、`GET /mcp-phase3/feedback`。

> MCP 的完整业务契约（开户、目录、订单、供货、验收、结算、发票）见 `docs/plans/2026-11-25-spd-mcp-integration-prd.md`；本文只描述院内已实现边界。

### 4.11 典型端到端场景剧本

以下剧本用于评审、培训与验收，串联多个模块，说明“谁在什么时点做什么、系统产生什么数据”。

#### 场景 A：新品准入到首次采购

| 步骤 | 角色 | 操作 | 系统行为 |
| --- | --- | --- | --- |
| 1 | 供应商 / 采购员 | 在待审批目录新建“新品准入”，上传注册证、授权书 | 生成 `SP` 申请，状态 `routing → pending_step_1`，固化路由快照 |
| 2 | 质控 | 初审：核对证照、注册证有效期、厂家 | 记录审批动作；达到人数进入下一级 |
| 3 | 院领导 / 审批人 | 终审通过 | 写 `product`，状态启用；发布 MCP 台账；附件提升为正式证照 |
| 4 | 采购员 | 在采购需求中录入需求，提交审核 | 需求 `draft → pending_review` |
| 5 | 采购负责人 | 审核通过，勾选需求转计划 | 生成 `JH` 混合计划，需求置 `planned` |
| 6 | 采购负责人 | 指定各明细配送商，提交计划审批 | 计划 `draft → approved` |
| 7 | 审批人 | 计划审批通过 | 按配送商拆 `CG` 订单，计划 `executed`；订单 `approved` |

**关键点**：商品未审批通过前，采购选不到该商品；计划审批是拆单的唯一触发点。

#### 场景 B：低值耗材从采购到结算

| 步骤 | 角色 | 操作 | 系统行为 |
| --- | --- | --- | --- |
| 1 | 采购员 | 发送采购订单 | 订单 `approved → sent` |
| 2 | 库房验收员 | 收货验收：录批次、效期、合格量，审核 | 生成 `PC` 批次、`RK` 收货单 `approved`；可用库存 + 合格量；写 `purchase_receive_in` 事件；生成入库结算 |
| 3 | 库房管理员 | 创建打包任务：模板 10/包 × 10 包 | 预占散货 100，任务 `pending_confirm` |
| 4 | 库房管理员 | 确认打包、打印标签 | 散货 -100，生成 10 个标签 `pending_print → available`；写 `quota_pack_out` |
| 5 | 科室护士长 | 新建申领：选择本科室目录中的定数包 5 包 | 生成 `SL` 单 `pending_approval` |
| 6 | 科室负责人 | 审批通过（可改量） | 申领 `approved`，进入待拣列表 |
| 7 | 库房拣配员 | 扫 5 个标签确认拣配 | 标签 `available → delivered`；生成 `PS` 配送单 `picked`；申领 `partial_picked/picked` |
| 8 | 科室护士 | 签收 | 标签 `signed`，科室库库存 +5 包；配送单 `signed` |
| 9 | 科室护士 | 扫标签整包消耗 | 按来源批次扣减科室库存，标签 `consumed`；生成 `XH` 消耗单；生成消耗结算明细 |
| 10 | 财务 | 月末确认结算单（页面入口待补，当前经接口完成） | 结算 `pending_confirm → confirmed`；追溯 `settled` |

**关键点**：定数包从打包到消耗全程不重复计量；签收才把库存转到科室；消耗才触发消耗结算。

#### 场景 C：高值耗材计费与追溯

| 步骤 | 角色 | 操作 | 系统行为 |
| --- | --- | --- | --- |
| 1 | 库房验收员 | 高值收货，逐件扫 UDI/唯一码，数量 1 | 生成批次、唯一码、`center_inbound` 追溯事件；可用库存 +1/件 |
| 2 | 科室护士长 | 申领高值 2 件，指定目标科室库 | 申领 `pending_approval → approved`；唯一码 `requisitioned` |
| 3 | 库房拣配员 | 扫 2 个唯一码拣配 | 唯一码 `delivery_picked`；配送单 `picked`；**不扣库存** |
| 4 | 科室护士 | 签收 | 唯一码 `signed`；批次从中心库转移到科室库，库存总量不变 |
| 5 | 麻醉/手术系统 | 术中回传计费：唯一码、患者、金额 | SPD 校验唯一码、数量=1、患者/科室；扣减科室库存 1 件；唯一码 `consumed`；写 `high_value_billing_deduct` 与计费追溯事件；生成实销结算 |
| 6 | 财务 / 质控 | 查询收费耗材明细、UDI 追溯 | 按患者/唯一码看到科室、金额、时间线、结算状态 |

**关键点**：签收不等于计费；未收到计费回传不得扣减高值库存；同一唯一码只能计费一次。

#### 场景 D：缺货提醒到智能申领

| 步骤 | 角色 | 操作 | 系统行为 |
| --- | --- | --- | --- |
| 1 | 库房管理员 | 生成缺货提醒（选择科室、商品、下限、当前量） | 生成 `QH` 任务 `pending_replenish`；按周期消耗计算建议量 |
| 2 | 科室护士长 | 打开智能申领分析，选择 7/15/30 天窗口 | 按库存事件聚合消耗，给出建议申领量 |
| 3 | 科室护士长 | 勾选建议，确认生成申领 | 批量生成 `SL` 申领单；分析置 `generated` |

**关键点**：当前缺货任务无关闭动作；智能分析与缺货生成是两套口径，需在迭代中统一（Q-08、Q-09）。

#### 场景 E：盘点差异调账

| 步骤 | 角色 | 操作 | 系统行为 |
| --- | --- | --- | --- |
| 1 | 库房管理员 | 创建范围盘点，录入实盘数量 | 盘点单 `draft`；计算 `diff = 实盘 − 账面` |
| 2 | 库房负责人 | 提交盘点审批 | 走 `stocktaking-approval` 审批流 |
| 3 | 审批人 | 通过 | 盘盈写 `stocktaking_profit`，盘亏写 `stocktaking_loss`；更新余额；盘点单 `approved` |
| 4 | 财务 / 审计 | 查询库存流水 | 看到调整事件、操作人、原因、前后数量 |

**关键点**：盘点不改变批次单价；有打包预占时禁止盘点；调账前校验库存快照未被并发修改。

#### 场景 F：召回与隔离

| 步骤 | 角色 | 操作 | 系统行为 |
| --- | --- | --- | --- |
| 1 | 质控 | 按商品 + 生产批号检索批次库存，发起召回 | 生成 `ZH` 召回单 `pending_receipt`；自动解包相关定数包为 `void`；释放打包预占 |
| 2 | 质控 | 也可选择“原地隔离” | 可用转隔离，写 `recall_isolate`；唯一码 `isolated` |
| 3 | 库房拣配员 | 在“召回确认”页签确认到库 | 召回单 `received`；唯一码恢复 `in_stock` |
| 4 | 科室护士 | 尝试消耗同批次耗材 | 因库存已扣减/标签已作废/唯一码状态不符被拒绝 |

**关键点**：召回与隔离都会阻断后续消耗；当前无解隔离接口（Q-15）。

#### 场景 G：月末结算、发票与红冲

| 步骤 | 角色 | 操作 | 系统行为 |
| --- | --- | --- | --- |
| 1 | 财务 | 打开结算对账，按供应商/期间核对 | 看到自动生成的结算单与来源明细 |
| 2 | 财务 | 发现某笔消耗记错，通知科室反消耗 | 反消耗生成 `FXH`，回补库存，删除待确认结算明细并重算 |
| 3 | 财务 | 确认无误后确认结算（页面入口待补，当前经接口完成） | 结算 `confirmed`；追溯 `settled` |
| 4 | 财务 | 登记供应商发票并核验 | 发票 `pending_verification → verified` |
| 5 | 财务 | 若已确认结算后才发现错误 | 当前只能线下调整；系统无结算红冲与高值退费（Q-12） |

**关键点**：红冲必须在结算确认前；已确认结算、已关联发票、已开始审批的消耗不可反冲。

---

## 5 关键业务逻辑与交互原理

本章解释“为什么系统这样设计”，是研发实现、测试设计与问题定位的共同依据。所有规则均可在代码中定位，关键位置见附录 D。

### 5.1 库存模型与守恒

#### 5.1.1 余额结构

`inventory_balance` 以「库房 + 货位 + 商品 + 批次」为唯一维度，保存四个数量：

| 字段 | 含义 | 谁写入 |
| --- | --- | --- |
| `available_qty` | 可用数量，可被拣配、消耗、打包、调拨 | 收货、签收、退货、盘点、反消耗 |
| `locked_qty` | 锁定数量，被打包任务预占 | 打包创建预占、确认消耗、取消释放 |
| `in_transit_qty` | 在途数量，预留给跨库调拨 | **当前无写入路径**（字段与清理判断保留） |
| `isolated_qty` | 隔离数量，被召回冻结 | 召回隔离 |

唯一约束通过生成列 `location_key = COALESCE(location_id, 0)` 实现，保证“无货位”在数据库层只有一种身份。余额行在四量全部为 0 时会被删除，避免产生大量零行；未删除时把 `last_event_id` 回写到该行。

#### 5.1.2 不变量

1. **非负**：四个数量在数据库层有 `>= 0` 检查约束；应用层扣减使用 `WHERE available_qty >= ?` 条件更新，影响行数不等于 1 即抛「可用库存不足，不能扣减为负数」。
2. **有变动必有事件**：任何余额变化都在同一事务写一条 `inventory_event`，记录变动数量、变动后数量、来源业务、操作人与快照。
3. **先进先出 + 先效期**：扣减排序为 `expire_date IS NULL, expire_date, batch_id`，即“先效期、后批次”；过期批次默认排除（盘点亏损、召回退库等特殊场景除外）。
4. **定数包不重复计量**：已签收定数包对应的基础数量仍计入 `available_qty`，但在散货扣减时按 `quota_package_label_source` 扣除，避免“包和散货重复可用”。

#### 5.1.3 收货入库的原子语义

`receiveAvailable` 的执行顺序：

```sql
INSERT INTO inventory_balance (...) VALUES (...)
ON DUPLICATE KEY UPDATE available_qty = available_qty + VALUES(available_qty);
SELECT ... FROM inventory_balance WHERE ... FOR UPDATE;
INSERT INTO inventory_event (...);   -- 事件号 KC+日期+5位
UPDATE inventory_balance SET last_event_id = ? WHERE balance_id = ?;
```

先原子累加、再锁定读回、再写事件，保证并发收货不会丢量；同一事务内失败则全部回滚。

#### 5.1.4 扣减与预占

| 操作 | SQL 语义 | 用途 |
| --- | --- | --- |
| FIFO 扣减 | 锁定候选余额 → 逐条 `available_qty -= qty` → 写事件 | 拣配散货、科室消耗、调拨 |
| 指定批次扣减 | `WHERE warehouse/product/batch` + 非负守卫 | 定数包消耗、高值计费、召回退库 |
| 预占 | `available_qty -= q; locked_qty += q` | 打包任务 |
| 消耗锁定 | `locked_qty -= q`，写负向事件 | 打包确认 |
| 释放锁定 | `locked_qty -= q; available_qty += q` | 取消打包 |
| 隔离 | `available_qty -= q; isolated_qty += q` | 召回原地隔离 |

#### 5.1.5 核心库存链路与不变量（目标口径）

以下链路是库存核心逻辑的评审口径，剩余差距见 10.3。

1. **验收入库**：合格数量进入一级库，生成批次、余额与 `purchase_receive_in` 事件；高值同时生成唯一码与追溯。
2. **定数包打包**：一级库散货 `available → locked` 预占；打包确认后散货出库、生成定数包标签，定数包库存增加。
3. **科室申领与拣配**：审批通过后拣配。散货、高值按批次 `available → locked` 预占，定数包按标签占用；一级库只预扣、不正式出库。
4. **科室签收**：签收后预占库存正式出库并进入二级库；允许按数量（散货）、标签（定数包）、唯一码（高值）部分签收，未签部分释放回一级库可用。
5. **科室消耗**：二级库扫码出库生成结算明细。科室配置三级库时：散货与解包后的定数包库存转入三级库；高值绑定了 HIS 患者信息才消耗并结算，未绑定患者仅登记“领用”并转入三级库。
6. **高值计费**：HIS/麻醉/手术计费回传以外部收费号幂等，唯一码一件一扣，生成实销结算；手工消耗必须绑定患者，否则只能走三级库领用。

**不变量**

- 每笔物理库存变动必须有一条不可变 `inventory_event`；余额可由事件与预占状态重建。
- 拣配必须预占：`available → locked`；签收 `locked → 出库`；取消或部分签收 `locked → available`。
- 关联链固定为：配送单 ↔ 申领明细 ↔ 预占记录 ↔ 标签/唯一码 ↔ 出库事件 ↔ 结算明细。
- 签收、打包、高值计费以状态或唯一键幂等；拣配与消耗必须有请求键（`requestKey` / `operationId`）兜底。
- 三级库转移必须成对写 `tertiary_out` / `tertiary_in`，交易类型按源库房层级归类（一级/二级/三级）。
- 高值消耗必须有患者绑定与计费依据；未绑定患者不得生成消耗与结算。
- 预占（打包、配送）不是物理库存变动：通过 `locked_qty`、`spd_delivery_reservation` 与审计记录追踪，不写 `inventory_event`；签收/消耗才写物理事件。

### 5.2 库存事件与快照

`inventory_event` 是不可变账本：

- **事件号**：`KC + yyyyMMdd + 5 位`。
- **事件类型**：`event_type` 记录业务动作（如 `purchase_receive_in`、`delivery_sign_in`、`department_consumption_out`、`batch_price_adjustment`）。
- **交易类型**：`transaction_type_code` 是稳定分类（见 4.4.4），供报表与筛选使用，不随文案变化。
- **事件类别**：`quantity`（数量变动）或 `valuation`（仅价值变动，如调价）。
- **快照字段**：库房、科室、商品、规格、注册证、单位、厂家、供应商、系统批号、生产批号、单价、金额等，均在事件发生时固化；后续主数据改名不改历史。
- **快照来源**：`captured`（发生时采集）与 `legacy_backfill`（历史回填），报表需区分。
- **不可变**：数据库触发器禁止 `UPDATE/DELETE`；更正只能追加反向事件。
- **追溯关联**：`inventory_event_trace_code` 把事件与 `trace_code_id` 关联，`trace_type` 为 `high_value_unit` 或 `quota_package`，`linked_quantity` 表示该追溯身份代表的数量。

**价值事件**：批次调价不改数量，写一条 `valuation` 事件，记录旧价、新价、影响数量、价值变化，金额 =（新价 − 旧价）× 影响数量。

### 5.3 数量、金额与时间精度

| 对象 | 规则 | 原因 |
| --- | --- | --- |
| 业务数量 | 必须为**整数**，最多 14 位；禁止小数 | 耗材以最小单位计数，小数会破坏账实；`QuantityRules.whole/positive/nonNegative` 统一校验 |
| 单价/金额 | `DECIMAL(18,4)` | 保留采购价 4 位，避免分摊误差累积 |
| 结算金额 | `setScale(4, HALF_UP)` | 与明细金额口径一致 |
| 发票金额 | `DECIMAL(18,2)` | 发票法定精度 |
| 定数包单价 | 目录价 × 包内数量，必要时 `divide(quantity, 6)` | 混批分摊需要更高精度 |
| 日期时间 | 数据库 `DATETIME`，接口格式 `yyyy-MM-dd HH:mm:ss` | 前端统一格式化 |
| 业务日期 | 结算期间取 `YYYY-MM`；报表按 `business_date` | 与财务期间对齐 |

### 5.4 单据编号与并发

**算法**：

1. `seqKey = prefix + yyyyMMdd`；
2. 查询业务表当前最大序号，作为下限 `floor`（兼容历史导入）；
3. `INSERT INTO sys_sequence ... ON DUPLICATE KEY UPDATE seq_value = GREATEST(seq_value, floor) + 1`；
4. 读回 `seq_value`，格式化为定宽字符串；
5. 返回 `seqKey + 序号`。

该算法把“分配”收敛为一次数据库原子写，天然支持多实例并发；每次分配都按单号前缀回查业务表最大值，保证不会与已存在单号冲突。代价是每次分配都要扫一次业务表前缀索引，需保证单号列有索引。

**使用约定**：

- 业务单号是**对外标识**，不可复用、不可修改；作废单号保留。
- 内部主键（自增 ID）只用于关联，不展示给用户。
- 追溯码、标签号有独立规则（`udi_trace_code.unique_code` 为 6 位序列，定数包标签 `D+日期+6 位`）。

### 5.5 状态机与条件更新

所有业务单据遵循同一套写法：

```sql
UPDATE business_table
   SET status = '目标状态', ...
 WHERE business_no = ?
   AND status = '前置状态';
```

- 影响行数 ≠ 1 → 抛「单据已被处理，请刷新后重试」；
- 更新前用 `SELECT ... FOR UPDATE` 锁单并校验状态；
- 状态枚举只允许向前流转，撤销通过反向单据完成；
- 前端按钮的可用性只做体验优化，**最终以服务端状态校验为准**。

典型状态机见 3.7 与各功能小节；跨单据状态联动规则：

| 上游动作 | 下游变化 |
| --- | --- |
| 采购计划审批通过 | 计划 `executed`，按供应商生成订单 `approved` |
| 收货审核通过 | 采购明细 `received_quantity` 累加；生成结算明细；批次/余额/事件写入 |
| 拣配确认 | 申领单 `partial_picked` 或 `picked`；配送单 `picked` |
| 签收 | 配送单 `signed`；来源库减、科室库增；高值唯一码 `signed` |
| 消耗确认 | 库存减少；追溯 `consumed`；结算明细生成 |
| 反消耗 | 消耗 `reversed`；库存回补；待确认结算明细回退 |
| 结算确认 | 结算 `confirmed`；追溯 `settled` |
| 召回 | 标签 `void`、唯一码 `isolated/recall_in_transit`、库存隔离或退回 |

### 5.6 审批引擎

审批分两套实现，职责不同：

| 引擎 | 适用 | 数据表 | 特点 |
| --- | --- | --- | --- |
| 目录审批 | 待审批目录 | `pending_product_application` + `pending_product_approval_action` + `pending_product_approval_route_step` | 提交即固化路由快照，多轮重提，动作不可变 |
| 通用业务审批 | 采购需求/计划/订单、收货、申领、盘点、调价、结算 | `approval_flow` + `approval_flow_step` + `business_approval_run/step/vote` | 运行时建审批实例，支持多人会签与逐级推进 |

**通用审批的推进逻辑**

1. 首次审批时按 `document_key = feature:node:documentNo` 创建审批实例，固化步骤（审批人类型、角色/用户/科室、最少通过人数、是否允许自审批、数据范围）。
2. 当前步骤未达 `min_approvals`：记录投票，返回“审批已记录但未完成”，业务状态不变。
3. 达到阈值：进入下一步骤；已是最后一步则整单通过，业务动作在同一事务内执行。
4. 任一审批人驳回：实例 `rejected`，业务单据置驳回/拒绝。
5. 同一人同步骤重复投票：唯一键拦截，提示“本人已审批当前步骤，请勿重复提交”。
6. 审批人资格：角色匹配 + 数据范围匹配 + 自审批规则；`ROLE_ADMIN` 视为全局审批管理员。

**目录审批的差异**

- 路由快照在**提交时**写入 `pending_product_approval_route_step`，包含步骤名、审批人类型、最少通过人数、数据范围、节点状态（`waiting/pending/completed`）。
- 退回后重提 `approval_round+1`，旧轮次保留；驳回为终态。
- 通过后在同一事务内写医院目录并发布 MCP 台账，避免“审批通过但目录未生效”。

**负责人补派（存量修复）**

- 负责人为空的历史节点不重建审批路线：补派只更新「本轮未办理 + 原负责人为空 + `dept_manager`」的节点，其余跳过并返回跳过数。
- 补派先预览（返回待办数、等待数、跳过数、版本摘要），确认时校验版本摘要；预览后匹配结果变化须重新预览。
- 每个更新节点单独写审计日志；不得通过允许自审或直接修改审批结果消除跳过项。
- 未指定负责人时，新申请在生成审批路线前即被拒绝。

**管理员与自审**：节点级自审判定已取消 admin/system 账号与角色特例（2026-12-14 提交 `b9291cc`），管理员如需紧急代办应走单独授权并留存原因与复核记录；RBAC 全局管理权限不变。

### 5.7 幂等体系

| 场景 | 幂等键/机制 | 冲突表现 |
| --- | --- | --- |
| 结算明细 | `(source_biz_type, source_biz_id)` 唯一 | 重复触发不重复计入 |
| 高值计费回传 | `(source_system, external_charge_no)` 唯一 + 内容比对 | 返回原结果；内容不一致报错 |
| 移动端操作 | `(user_id, operation_id)` 回执 + payload SHA-256 | 重复返回原回执；内容不一致 409 |
| 退货 | 客户端 `requestKey`（32 位） | 重复返回原单 |
| 审批投票 | `(document_key, step_order, operator_id)` 唯一 | 提示已审批 |
| 目录审批动作 | `(application_id, approval_round, step_order, actor_id)` 唯一 | 提示已处理 |
| 收货审核 | `receiving_status='draft'` 条件更新 | 第二次影响 0 行，返回已处理 |
| 签收 | `status='picked'` 条件更新；已签收直接返回成功 | 不重复入库 |
| 打包确认 | `status='pending_confirm'` + 预占状态 | 不重复生成标签 |
| MCP 接收 | `messageId + payload_hash + supply_no` | 重复忽略，返回回执 |

**交互原则**：用户重复点击按钮时，前端应禁用按钮并提示“处理中”；后端无论前端是否拦截都必须保证幂等，不能依赖前端。

### 5.8 并发与锁顺序

固定的加锁顺序用于避免死锁：

1. **定数包优先于余额**：扣减前先锁 `quota_package_label` 与其来源，再锁 `inventory_balance`；打包/签收/消耗统一遵循。
2. **商品优先于追溯**：计费回传先解析商品并加锁，再锁唯一码与批次，避免两笔回传交叉。
3. **商品集合排序**：结算生成先发现涉及商品，按 `product_id` 升序加锁，再锁来源行。
4. **单据后余额**：业务单据先 `FOR UPDATE` 锁单，再操作余额；同一单据不会并发执行两次。
5. **余额按 FEFO 查询顺序加锁**：FIFO 扣减按查询顺序（效期、批次）加锁，同一商品只允许一个加锁顺序。

**并发冲突的用户提示**：

- 「可用库存不足，不能扣减为负数」
- 「单据已被处理，请刷新后重试」
- 「配送单已被处理，请刷新后重试」
- 「申领明细已变化，请重新打开审批弹窗」
- 「同一操作编号的内容不一致，请先查询原操作结果」
- 「证照已被其他用户修改」

### 5.9 UDI 追溯链原理

**稳定身份**：`udi_trace_code.trace_code_id` 是唯一关联键；`udi_code`、`unique_code` 只是业务文本，允许参与搜索和接口传输，但**不得**作为外键。

**关联表**：

| 表 | 关联对象 | 用途 |
| --- | --- | --- |
| `inventory_batch_trace_code` | 批次 + 收货明细 + 当前库房 + 生命周期 | 高值单件入库与位置 |
| `department_requisition_trace_code` | 申领明细 | 申领占用 |
| `spd_delivery_trace_code` | 配送单 | 拣配在途 |
| `inventory_event_trace_code` | 库存事件 | 每次数量变动的追溯依据 |
| `department_consumption_item.trace_code_id` | 消耗明细 | 使用记录 |
| `high_value_charge.trace_code_id` | 计费记录 | 患者与金额 |
| `settlement_bill_item.trace_code_id` | 结算明细 | 结算归属 |
| `quota_package_label.trace_code_id` | 定数包标签 | 低值包追溯 |

**生命周期**：高值单件为 `in_stock`（在库）→ `requisitioned`（申领占用）→ `delivery_picked`（拣配在途）→ `signed`（科室签收）→ `consumed`（使用/计费）→ `settled`（结算）；低值定数包为 `in_stock` → `delivered` → `signed` → `consumed` → `settled`，不经申领占用/拣配在途两态。异常分支 `isolated`、`recall_in_transit`、`void`。

**追溯查询的交互**：输入任意码 → 三路匹配（标签号、唯一码、UDI）→ 定位 `trace_code_id` → 汇总主档、事件时间线、关联单据、库存位置、患者绑定、结算状态。

### 5.10 高值计费边界原理

**为什么科室领出不能扣库存**：高值耗材从中心库到科室只是“位置转移”，尚未使用；若领出即扣，患者未用、退库、术中未开封都会造成账实不符。因此：

1. 中心库 → 科室库：`transferSpecificBatch`，唯一码 `signed`，库存总量不变。
2. 收到 HIS/麻醉/手术计费回传：唯一码必须处于 `signed/patient_bound/in_stock/requisitioned` 之一（业务上应已签收），数量必须为 1，按批次扣减 1 件，唯一码 `consumed`，写 `high_value_billing_deduct` 事件与追溯事件。
3. 生成 `actual_sale` 结算明细，进入供应商结算。
4. 重复回传按外部收费号幂等；同一唯一码二次计费被拒。

**手工高值消耗**是兜底路径：必须扫唯一码且状态 `signed`，生成 `manual_high_value` 消耗单，结算按 `actual_sale` 处理。

### 5.11 结算生成原理

**结算点前移到批次**，而不是按单据类型硬编码：

- 收货时根据商品属性把 `settlement_mode` 写入批次：普通低值 `purchase_in`、定数包 `department_consumption`、高值 `actual_sale`。
- 后续无论经过多少次申领、配送、签收，结算只认批次上的结算点。
- 生成时按「供应商 + 期间」聚合，来源行唯一，金额 4 位精度。
- 结算确认走审批；确认后追溯置 `settled`。
- 反消耗只回退未确认结算；已确认结算必须走财务线下调整（当前无结算红冲）。

**为什么按供应商 + 期间**：供应商对账以月为单位，按供应商拆单可直接生成对账单；每张结算单只归属一个供应商一个期间。注意：同一供应商同一期间多次触发会生成多张结算单，系统没有“同供应商同期间唯一”约束，财务需按单核对。

### 5.12 配置解析与命中

**优先级**（从细到粗）：用户 > 模块 > 仓库 > 科室 > 院区 > 医院 > 租户 > 系统专用 > 默认。

**匹配条件**：启用 + 已到生效时间 + 未过期 + 范围命中。

**冲突语义**：

- 同一配置键在同一优先级出现多条有效候选 → 判定冲突，不选择最终值，提示人工核对；
- 不同配置键互不覆盖；
- 只有更粗范围才构成“继承”，同级不是继承；
- 命中结果给出最终值、来源层级、被覆盖候选、执行说明。

**边界**：当前只有 `warning.stock.threshold` 与 `integration.mcp-ui.connection` 真正被业务读取，其余配置为展示态；配置页必须明确标注“未接入业务执行”，避免误以为改了配置就改了行为。

### 5.13 权限与数据隔离

**三层拦截**：

1. **路由层**：前端守卫检查 `menuCodes`，无权限跳 `/forbidden`。
2. **接口层**：`SecurityConfig` 过滤器按 `method + path` 映射权限码；读 = 功能码，写 = `功能码:write`；特殊动作使用专用码；无权限返回 403。
3. **数据层**：`DataScopeService` 追加 `dept_id` / `owner` 谓词；无法判定时 `AND 1=0`，保证 fail-closed。

**多角色**：数据范围按角色 × 功能码生效，多角色取并集（任一角色可见即可见），任一角色为 `1 全部` 时不做过滤；原 `MIN(data_scope)` 口径已移除（提交 `1467327`）。该口径比“最严”宽松，若业务要求取交集需另行确认。

**已知边界**：科室树「本部门及下级」已改为递归 CTE 展开全部下级；仍无院区、供应商维度的数据隔离；部分写接口（消耗、签收、缺货生成、PDA、高值计费）只有数据范围与审批守卫，没有独立 `requirePermission`；角色授权与页签权限见 Q-38（10.3）。

**院区供货授权**：查询、新增与撤销统一要求 `warehouse-location-management:authorize`；库房维护仍使用 `warehouse-location-management:write`。

### 5.14 审计与留痕

**记录范围**：证照增删改续、目录提交/审批/重提、采购关键动作、收货审核、申领审批、拣配、签收、消耗、反消耗、盘点、调价、结算确认、高值计费、召回等业务服务显式调用（v1.0 基线 33 处，v1.1 增补审批补派、院区供货授权与目录批量状态变更）。

**字段**：操作人、操作类型、业务类型、业务 ID、业务单号、操作前后数据、IP、时间、备注。

**原则**：

- 审计只追加，不提供修改/删除接口；
- 审计写入与业务写入同一事务，业务失败不产生“假审计”；
- 敏感字段（患者姓名）脱敏后记录；
- 审批节点补派、跨院区供货授权创建/撤销、目录状态批量变更均逐条写审计。
- 当前 `operator_id` 与 `before_data` 为空，导出仅前端 JSON，保留清理任务未实现（见 10.3 Q-24）。

### 5.15 扫码与打印交互

**扫码解析顺序**（以消耗为例）：

1. 输入码 → `GET /consumptions/resolve` 或移动端 `scans/resolve`；
2. 依次匹配定数包标签号、唯一码、UDI、商品码；
3. 返回商品、批次、可用数量、所属科室/库房、状态；
4. 不匹配时提示“未找到对应商品或追溯码”，不暴露其他科室数据。

**拣配扫码**：高值唯一码扫码即占用（`requisitioned/delivery_picked`），同一码不能被第二张单据拣选；定数包扫码即 `available → delivered`；散货按批次选择。

**打印交互**：选择模板 → 生成 ZPL → Zebra Browser Print 发送 → 成功后回调计数；浏览器不支持时降级为纯文本打印。打印失败不应改变标签状态（当前实现为先打印后计数，存在计数丢失风险）。

### 5.16 列表、分页与错误提示规范

| 项 | 规范 |
| --- | --- |
| 分页 | 服务端分页，返回 `rows/total/page/size`，可选 `summary`；`page` 默认 1，`size` 默认 20、上限 200 |
| 筛选 | 筛选条件提交才查询；重置恢复默认；日期区间开始不得晚于结束 |
| 空态 | 显示「暂无数据」及下一步操作指引，不显示空白表格 |
| 加载 | 表格骨架/加载遮罩；切换页签取消上一次请求（版本号防串页） |
| 错误 | 统一从 `ApiResponse.message` 取中文提示；网络异常提示「服务暂不可用，请稍后重试」 |
| 危险操作 | 删除/作废/红冲/召回必须二次确认，展示影响范围与不可逆说明 |
| 权限 | 无写权限时按钮不渲染；无数据权限时列表为空而非报错 |
| 导出 | 导出当前筛选结果，文件名含业务名与日期；大数据量分页拉取 |

---

## 6 数据模型

### 6.1 核心实体关系

```mermaid
erDiagram
  PRODUCT ||--o{ PENDING_PRODUCT_APPLICATION : 申请
  PRODUCT ||--o{ INVENTORY_BATCH : 形成批次
  PRODUCT ||--o{ QUOTA_PACKAGE_TEMPLATE : 定数包模板
  SUPPLIER ||--o{ INVENTORY_BATCH : 供货
  WAREHOUSE ||--o{ INVENTORY_BALANCE : 存放
  WAREHOUSE ||--o{ WAREHOUSE_LOCATION : 货位
  INVENTORY_BATCH ||--o{ INVENTORY_BALANCE : 余额
  INVENTORY_BALANCE ||--o{ INVENTORY_EVENT : 变动
  INVENTORY_EVENT ||--o{ INVENTORY_EVENT_TRACE_CODE : 追溯
  UDI_TRACE_CODE ||--o{ UDI_TRACE_EVENT : 事件
  UDI_TRACE_CODE ||--o{ INVENTORY_EVENT_TRACE_CODE : 关联
  PURCHASE_ORDER ||--o{ PURCHASE_ORDER_ITEM : 明细
  PURCHASE_ORDER ||--o{ RECEIVING_ORDER : 收货
  RECEIVING_ORDER ||--o{ RECEIVING_ORDER_ITEM : 明细
  RECEIVING_ORDER_ITEM ||--|| INVENTORY_BATCH : 生成
  DEPARTMENT_REQUISITION ||--o{ DEPARTMENT_REQUISITION_ITEM : 明细
  DEPARTMENT_REQUISITION ||--o{ SPD_DELIVERY_ORDER : 拣配
  SPD_DELIVERY_ORDER ||--o{ SPD_DELIVERY_BATCH : 批次
  SPD_DELIVERY_ORDER ||--o{ SPD_DELIVERY_TRACE_CODE : 唯一码
  DEPARTMENT_CONSUMPTION ||--o{ DEPARTMENT_CONSUMPTION_ITEM : 明细
  DEPARTMENT_CONSUMPTION ||--o{ SETTLEMENT_BILL_ITEM : 结算
  SETTLEMENT_BILL ||--o{ SETTLEMENT_BILL_ITEM : 明细
  QUOTA_PACKAGE_TEMPLATE ||--o{ QUOTA_PACKAGE_LABEL : 打包
  QUOTA_PACKAGE_LABEL ||--o{ QUOTA_PACKAGE_LABEL_SOURCE : 来源
  QUOTA_PACKAGE_LABEL ||--o{ QUOTA_PACKAGE_EVENT : 事件
```

### 6.2 核心表清单

| 域 | 表 | 用途 | 关键约束 |
| --- | --- | --- | --- |
| 组织权限 | `sys_dept` | 科室树、院区、负责人 | `dept_code` 唯一；`parent_id` 自关联 |
| 组织权限 | `sys_user` / `sys_role` / `sys_permission` | 用户、角色、权限 | 用户名唯一；角色编码唯一 |
| 组织权限 | `sys_user_role` / `sys_role_perm` / `sys_role_dept` | 用户角色、角色权限、自定义部门 | 联合主键/唯一键 |
| 主数据 | `product` | 医院目录 | `product_code` 唯一；`status` 启停；三项采购数量 > 0 |
| 主数据 | `supplier` / `manufacturer` | 供应商/厂家 | 编码唯一；供应商信用代码唯一 |
| 主数据 | `campus` / `warehouse` / `warehouse_location` | 院区、库房、货位 | 库房编码唯一；货位同库房编码唯一 |
| 主数据 | `warehouse_product_binding` | 库房可管理商品 | `(warehouse_id, product_id)` 唯一 |
| 主数据 | `department_warehouse_catalog` | 科室可申领目录 | `(dept_id, warehouse_id, product_id, deleted)` 唯一 |
| 主数据 | `pending_product_application` | 目录申请 | `application_no` 唯一；状态机；三项采购数量 > 0 |
| 主数据 | `pending_product_approval_action` / `pending_product_approval_route_step` | 审批动作、路由快照 | 动作唯一键；轮次 + 步骤唯一 |
| 主数据 | `license_document` / `license_revision` | 证照与不可变版本 | 证照+版本号唯一 |
| 主数据 | `campus_supply_grant` | 跨院区供货授权 | 源库 + 目标院区/科室/库房；`valid_from <= valid_until`；`scope_type` 与目标字段组合约束 |
| 采购 | `purchase_demand` | 采购需求 | `demand_no` 唯一 |
| 采购 | `purchase_plan` / `purchase_plan_item` | 混合采购计划与明细 | `plan_no` 唯一；明细带配送商 |
| 采购 | `purchase_order` / `purchase_order_item` | 采购订单与明细 | `order_no` 唯一；`source_plan_id` 追溯 |
| 采购 | `purchase_order_tracking` | 订单事件跟踪 | 只追加 |
| 收货库存 | `receiving_order` / `receiving_order_item` | 收货单与明细 | `receiving_no` 唯一；MCP 来源单号唯一 |
| 收货库存 | `inventory_batch` | 库存批次 | `system_batch_no` 唯一；`receiving_item_id` 关联 |
| 收货库存 | `inventory_balance` | 四量余额 | `(warehouse_id, location_key, product_id, batch_id)` 唯一；四量 ≥ 0 |
| 收货库存 | `inventory_event` | 不可变流水 | `event_no` 唯一；触发器禁改删 |
| 收货库存 | `inventory_event_trace_code` | 事件与追溯关联 | `(event_id, trace_code_id)` |
| 收货库存 | `inventory_stocktaking` / `_item` | 盘点单与明细 | `stocktaking_no` 唯一 |
| 收货库存 | `batch_price_adjustment` | 批次调价 | `adjustment_no` 唯一 |
| 收货库存 | `stock_return_order` / `stock_return_item` | 退货单 | `return_no` 唯一；`request_key` 唯一 |
| 定数包 | `quota_package_template` / `_item` | 模板与单明细 | 模板编码+版本唯一 |
| 定数包 | `quota_safety_stock` | 定数安全量 | `(dept_id, product_id)` 唯一 |
| 定数包 | `quota_packing_task` / `_reservation` | 打包任务与预占 | `task_no` 唯一 |
| 定数包 | `quota_package_label` / `_source` | 标签与来源批次 | `label_no` 唯一；`trace_code_id` 关联 |
| 定数包 | `quota_package_event` | 定数包事件 | `event_no` 唯一 |
| 科室 | `department_requisition` / `_item` | 申领单与明细 | `requisition_no` 唯一 |
| 科室 | `spd_delivery_order` / `spd_delivery_batch` / `spd_delivery_trace_code` | 配送、批次、唯一码 | `delivery_no` 唯一；新单写入 `destination_warehouse_id` |
| 科室 | `department_consumption` / `_item` | 消耗单与明细 | `consumption_no` 唯一 |
| 科室 | `shortage_replenishment_task` | 缺货补货任务 | `task_no` 唯一 |
| 科室 | `replenishment_smart_analysis` / `_item` | 智能补货分析 | `analysis_no` 唯一 |
| 追溯 | `udi_trace_code` | 追溯主档 | `udi_code` 唯一、`unique_code` 唯一 |
| 追溯 | `udi_trace_event` | 追溯事件 | `event_no` 唯一 |
| 追溯 | `udi_trace_patient_binding` | 患者绑定 | `(trace_code_id, patient_no)` |
| 追溯 | `inventory_batch_trace_code` | 批次-追溯单元 | `trace_code_id` 主键 |
| 结算 | `settlement_bill` / `_item` | 结算单与明细 | `settlement_no` 唯一；来源业务唯一 |
| 结算 | `supplier_invoice` | 供应商发票 | `(supplier_id, invoice_code, invoice_number)` 唯一 |
| 结算 | `consumption_red_flush` | 消耗红冲 | `flush_no` 唯一 |
| 系统 | `approval_flow` / `approval_flow_step` | 审批流配置 | 功能+节点+范围唯一（目录流专用） |
| 系统 | `business_approval_run/step/vote` | 运行时审批实例 | `document_key` 唯一；投票唯一 |
| 系统 | `system_config` | 配置 | 类型+范围+对象+键 生效唯一 |
| 系统 | `sys_field_option` / `sys_validation_rule` | 字段选项、校验规则 | 字段+选项值唯一 |
| 系统 | `audit_log` | 审计日志 | 只追加 |
| 系统 | `print_template` | 打印模板 | `(template_type, template_code)` 唯一 |
| 系统 | `system_notice` | 通知 | 生效时间、范围 |
| 移动 | `mobile_operation_receipt` | 移动端幂等回执 | `(user_id, operation_id)` 唯一 |
| 移动 | `pda_offline_record` | PDA 离线记录 | `record_no` 唯一 |

> 完整 92 张表、1156 个字段的说明见 `docs/database-dictionary.md`；数据库变更必须通过 Flyway 迁移，不允许手工改库。

### 6.3 关键关系与派生口径

| 口径 | 定义 | 注意 |
| --- | --- | --- |
| 可用库存 | `inventory_balance.available_qty` 之和（无货位） | 定数包已签收数量仍计入，散货扣减时需扣除 |
| 定数包库存 | `pending_print + available + signed` 标签的 `package_quantity` | 已签收包不重复计入散货 |
| 在途 | `in_transit_qty` | 当前无写入路径 |
| 已拣未签 | `spd_delivery_order.status='picked'` 的配送数量 | 影响申领履约进度 |
| 已耗 | `department_consumption_item.quantity`（`status='confirmed'`） | 反消耗后不计 |
| 已结算 | `settlement_bill_item.quantity`（结算单任意状态） | 已确认后不可反冲 |
| 批次可收 | `purchase_order_item.quantity − received_quantity` | 收货审核时二次校验 |
| 申领剩余 | `item.quantity − 已拣（包数/唯一码数/散货数）` | 三种拣配方式合并计算 |
| 目录可用性 | 目录启用 + 商品启用 + 科室/库房启用 + 库房归属 + 院区有效 | 显示可用 ≠ 可申领，需逐条校验 |
| 跨院区可申领 | 命中 `campus_supply_grant` 且在有效期内 | 历史配送记录不构成授权依据 |
| 配送目的库 | `spd_delivery_order.destination_warehouse_id` | 新配送单写入；签收时与申领 `warehouse_id` 比对 |

---

## 7 接口规范

### 7.1 基础约定

| 项 | 约定 |
| --- | --- |
| 基础路径 | `/api`（前端 `VITE_API_BASE`/同源代理） |
| 方法 | GET 查询、POST 创建、PUT 更新/动作、DELETE 删除（极少） |
| 认证 | `Authorization: Bearer <JWT>`；JWT HMAC-SHA256，默认 24 小时 |
| 内容类型 | `application/json; charset=UTF-8`；文件上传 `multipart/form-data` |
| 时间 | `yyyy-MM-dd HH:mm:ss`；日期 `yyyy-MM-dd`；月份 `yyyy-MM` |
| 字符集 | UTF-8；中文错误消息直接返回 |

### 7.2 统一响应

```json
{
  "code": 0,
  "message": "success",
  "data": { },
  "timestamp": "2026-12-03T16:30:00+08:00"
}
```

- `code = 0` 表示成功；非 0 表示业务/系统错误，`message` 为可直接展示的中文。
- 分页数据放在 `data` 内：`{ "rows": [], "total": 0, "page": 1, "size": 20, "summary": {} }`。
- HTTP 状态：多数业务错误仍返回 HTTP 200，以 body 的 `code` 区分；`AccessDeniedException` 返回 HTTP 403。

### 7.3 错误码

| code | 含义 | 典型场景 |
| --- | --- | --- |
| 0 | 成功 | — |
| 400 | 参数/业务校验失败 | 必填缺失、状态不允许、库存不足、证照过期 |
| 401 | 未认证 | 令牌缺失/过期、账号密码错误 |
| 403 | 无权限 | 菜单/按钮权限不足、数据范围不允许、账号禁用 |
| 404 | 资源不存在 | 单据号不存在、文件不存在 |
| 405 | 方法不支持 | 用错 HTTP 方法 |
| 409 | 并发/幂等冲突 | 移动端同一操作编号内容不一致（部分接口） |
| 500 | 服务内部错误 | 数据库异常、未捕获异常 |

### 7.4 权限映射

后端按路径前缀映射功能码，顺序从具体到一般（避免 `/inventory` 覆盖 `/inventory/batch-price-adjustments`）。核心映射：

| 路径前缀 | 读权限 | 写权限 |
| --- | --- | --- |
| `/master-data/hospital-products` | `hospital-product-catalog` | `hospital-product-catalog:write` |
| `/master-data/suppliers` | `supplier-management` | `supplier-management:write` |
| `/master-data/departments` | `department-management` | `department-management:write` |
| `/master-data/warehouses` | `warehouse-location-management` | `warehouse-location-management:write` |
| `/master-data/warehouses/supply-grants` | `warehouse-location-management:authorize` | `warehouse-location-management:authorize` |
| `/master-data/department-warehouse-catalogs` | `department-warehouse-catalog` | `department-warehouse-catalog:write` |
| `/pending-product-applications` | `pending-product-catalog` | `pending-product-catalog:write` |
| `/purchase-orders` | `purchase-management` | 动作码（见 3.4） |
| `/receiving-orders` | `receiving-acceptance` | `receiving-order:create/update/approve/reject` |
| `/inventory` | `inventory-management` | `inventory-management:write` |
| `/inventory/events` | `inventory-events` | — |
| `/inventory/stocktaking` | `stocktaking-management` | `stocktaking-management:write` |
| `/quota-packages/**` | 对应定数包子功能码 | `:write` 或专用动作码 |
| `/udi-traceability` | `udi-traceability` | `udi-traceability:write` |
| `/licenses` | `license-management` | `license-management:write` |
| `/invoices` | `invoice-management` | `invoice-management:write` |
| `/operational-closure` | 按子路径映射（申领/配送/消耗/结算/冷链/召回/高值等） | `:write` 或专用动作码 |
| `/report-center/**` | 对应报表功能码 | — |
| `/system-config` / `/config-hit-explanation` | `system-config` / `config-hit-explanation` | `:write` |
| `/audit-logs` | `audit-log` | — |
| `/mobile/**` | 按能力映射 `department-requisition:pick`、`picking-delivery:write`、`department-consumption:write` | 同左 |
| `/mcp/**` | 专用服务密钥 | — |

### 7.5 模块接口规模

| 模块 | Controller | 端点数（约） |
| --- | --- | --- |
| 主数据 | `MasterDataController` / `PendingProductApplicationController` / `LicenseController` / `CampusSupplyGrantController` | 90 |
| 供应链闭环 | `OperationalClosureController` | 41 |
| 定数包 | `QuotaPackageController` / `QuotaPackageTraceController` | 25 |
| 采购 | `PurchaseOrderController` | 20 |
| 收货 | `ReceivingOrderController` | 14 |
| 库存 | `InventoryController` / `InventoryEventController` | 18 |
| 结算财务 | `InvoiceController` / `StockReturnController` | 12 |
| 追溯 | `UdiTraceabilityController` | 4 |
| 报表 | `ReportCenterController` / `InventoryProductReportController` | 12 |
| 系统 | `FoundationController` / `ApprovalFlowController` / `SystemConfigController` / `FieldOptionController` / `AuditLogController` / `SystemNoticeController` / `AiAssistantController` | 39 |
| 集成 | `McpReceiveController` / `McpSupplyController` / `McpPhase3Controller` | 10 |
| 移动 | `MobileController` / `MobilePickingController` / `MobileConsumptionController` | 21 |

> 完整端点清单可在后端启动后通过 Controller 注解或 `/api/features` 元数据获取；本文只列关键契约。

### 7.6 集成接口

| 方向 | 接口 | 协议 | 幂等/安全 |
| --- | --- | --- | --- |
| MCP → SPD 商品证照 | `POST /mcp/receive` | HTTPS + 共享密钥 | `syncId`、来源版本、附件限额 |
| MCP → SPD 供货 | `POST /mcp/phase3/supplies` | HTTPS + 共享密钥 | `messageId + payload_hash + supply_no` |
| SPD → MCP 上传 | 定时任务 | HTTPS | SHA-256 摘要、失败落 `mcp_upload_state` |
| SPD → MCP 三期 | Outbox | HTTPS | revision、租约、退避、分片 |
| HIS → SPD 计费 | `POST /operational-closure/high-value/billing-callback` | HTTPS | `(source_system, external_charge_no)` |
| 移动端 → SPD | `/mobile/**` | HTTPS + JWT | `operationId` + 载荷哈希 |

### 7.7 兼容与版本

- 接口以路径与字段向后兼容为原则，新增字段不破坏旧客户端；删除/改名字段需升版本并保留过渡期。
- 前端与后端同仓发布，版本号固定为 `1.10.0`（VL1.10），不随构建时间变化。
- 数据库迁移只增不改：已执行迁移不得修改校验和；结构变更新增 `Vxxx__*.sql`。

---

## 8 非功能需求

### 8.1 性能

| 项 | 目标 | 依据/约束 |
| --- | --- | --- |
| 并发用户 | 约 200 日活，交接班短时峰值 | `CONTEXT.md` 产品规模 |
| 列表接口 | P95 ≤ 1s（10 万级单据） | 服务端分页 + 索引 |
| 写入接口 | P95 ≤ 2s（含审批、库存、事件） | 单事务、行锁范围最小化 |
| 首页 | 首屏 ≤ 3s | 指标查询可并行；大屏轮播 |
| 报表 | 单报表 ≤ 5s（近 30 天） | 日结/快照优先，避免全表扫描 |
| 导出 | 1 万行 ≤ 10s | 分页拉取/流式输出 |

### 8.2 可用性与可靠性

- 单实例可运行；生产建议前后端分离部署，MySQL 主从/每日备份。
- 关键写操作全部事务化；库存、结算、审批失败必须整单回滚。
- 定时任务（日结、驾驶舱快照、MCP 上传）失败可重试，且不阻塞业务请求。
- 字典/配置/审批流变更不要求重启。

### 8.3 安全

- 密码 BCrypt 存储；兼容历史明文仅用于迁移，新增/改密一律 BCrypt。
- JWT 密钥、MCP 共享密钥、数据库口令通过环境变量注入，不写死仓库。
- 上传文件校验类型、签名与大小；下载鉴权，禁止路径穿越。
- 患者姓名脱敏展示；日志不打印完整令牌、密码、患者敏感信息。
- 审计覆盖关键写操作；越权访问返回 403（当前记录应用日志，未写审计表）。
- 生产环境禁止默认口令与调试接口。

### 8.4 数据与合规

- 单据、库存事件、审批动作、证照版本、追溯事件保留不少于 3 年（可按院方制度调整）。
- 库存事件与追溯事件不可修改；更正走反向单据。
- 数据导出需记录操作人、时间、范围（当前部分导出未审计，见 Q-24）。
- 数据库字符集 `utf8mb4`，排序规则统一；源码/迁移/文档 UTF-8。

### 8.5 部署与运维

- JDK 17 + MySQL 8；前端静态资源由 Nginx 托管，`/api` 反代到后端。
- 提供 Docker Compose 与离线包；健康检查 `/api/health`。
- 日志按天切割，保留 30 天；关键错误记录请求上下文与业务单号，便于定位。
- 备份：每日全量 + binlog；恢复演练每季度一次。

### 8.6 兼容性

- 浏览器：Chrome/Edge 最近两个大版本；分辨率 1366×768 起。
- PDA：Android 8+，Zebra Browser Print；摄像头扫码暂未实现。
- 打印：ZPL 标签 40×60 / 60×40 / 100×70 / 100×100 / A4。

### 8.7 可维护性

- 后端分层：Controller 绑定参数，Service 承担业务校验/状态流转/库存/审计/单号。
- 前端遵循现有页面、路由、API 客户端与样式模式；不新增重复抽象。
- 新增功能必须同步：功能目录、路由、权限码、迁移、测试、文档。

---

## 9 验收与测试

### 9.1 验收环境

- 前端 `http://localhost:1820`，后端 `http://localhost:1818/api`，MySQL `ISPD`。
- 数据准备：至少 2 个院区、3 个科室、1 个中心库 + 2 个科室库、5 个商品（高值/定数包/冷链/普通低值）、2 个供应商。
- 账号：管理员、采购员、库房管理员、科室用户、财务、质控各一个。

### 9.2 关键验收场景

| 编号 | 场景 | Given | When | Then |
| --- | --- | --- | --- | --- |
| AC-01 | 目录准入 | 采购员提交新品申请（供应商资料可由 MCP 下发） | 两级审批通过 | 商品出现在医院目录，状态启用，附件可查 |
| AC-02 | 目录退回 | 申请在初审 | 初审退回 → 修改 → 重提 | 轮次 +1，旧动作保留，新路由快照生成 |
| AC-03 | 混合计划拆单 | 一张计划含 2 个配送商 | 计划审批通过 | 生成 2 张订单，金额合计等于计划，计划 `executed` |
| AC-04 | 超量收货 | 订单剩余 10 | 收货 12 并提交审核 | 整单失败，库存不变，提示可收量 |
| AC-05 | 不合格收货 | 收货 10，合格 8 | 审核通过 | 可用库存 +8，不合格 2 只在收货明细 |
| AC-06 | 高值 UDI | 高值行数量 2、UDI 1 个 | 提交审核 | 拒绝，提示 UDI 与数量不匹配 |
| AC-07 | 定数包打包 | 散货 100，模板 10/包 | 创建 10 包并确认 | 散货 -100，生成 10 个 `pending_print` 标签 |
| AC-08 | 定数包解包 | 可用标签 1 个 | 解包 | 标签 `void`，散货回补，事件记录 |
| AC-09 | 申领目录隔离 | 科室 A 用户 | 新建申领 | 只能看到科室 A 目录商品 |
| AC-10 | 申领审批改量 | 申领 10，未拣配 | 审批改为 8 | 审批量 8，剩余量按 8 计算 |
| AC-11 | 部分拣配 | 申领 10 | 先拣 4，再拣 6 | 第一次后 `partial_picked`，第二次后 `picked` |
| AC-12 | 签收幂等 | 配送单 `picked` | 连续两次签收 | 只入库一次，第二次返回成功 |
| AC-13 | 高值计费 | 唯一码 `signed` | 计费回传数量 1 | 库存 -1，唯一码 `consumed`，生成实销结算 |
| AC-14 | 计费重复 | 已计费唯一码 | 再次回传同外部收费号 | 返回原结果，库存不再扣减 |
| AC-15 | 反消耗 | 消耗已确认、结算待确认 | 反消耗 | 库存回补，消耗 `reversed`，结算明细删除并重算 |
| AC-16 | 已结算反消耗 | 结算已确认 | 反消耗 | 拒绝，提示已结算 |
| AC-17 | 盘点差异 | 账面 10，实盘 8 | 审批通过 | 写 `stocktaking_loss` 2，余额 8 |
| AC-18 | 批次调价 | 批次价 10，库存 100 | 调价 12 审批通过 | 数量不变，写价值事件 +200，未结算按 12 |
| AC-19 | 召回隔离 | 批次可用 100，含定数包 | 发起召回 | 标签解包作废，可用转隔离/退回，消耗被阻断 |
| AC-20 | 权限隔离 | 科室用户仅有本科室数据范围 | 访问其他科室申领 | 返回空/403，不泄露数据 |
| AC-21 | 并发审批 | 两个审批人同时审批同一节点 | 同时提交 | 不会重复推进或重复记账；后提交者按当前步骤规则处理或收到“已处理”提示 |
| AC-22 | 移动签收 | 配送单待签收 | PDA 整单核对签收 | 库存转移，回执可重放，不重复入库 |
| AC-23 | 空负责人阻断 | 审批流节点为科室负责人且未指定人员 | 提交新申请 | 生成路由前拒绝，提示指定负责人 |
| AC-24 | 负责人补派 | 存在本轮未办理且负责人为空的节点 | 预览并确认补派 | 仅命中节点更新为指定人，逐节点审计；预览后变化需重新预览 |
| AC-25 | 节点自审 | 管理员提交申请且本人是禁止自审节点的负责人 | 管理员审批 | 被拒绝，提示不允许自审（节点级特例已取消） |
| AC-26 | 主体缺失 | 新品申请供应商或厂家为空或已停用 | 提交申请 | 拒绝并提示补齐启用档案，不按名称自动匹配 |
| AC-27 | 证照复用 | 停用商品注册证已过期 | 重新启用 | 拒绝，与新品准入同一校验 |
| AC-28 | 跨院区授权 | 目标科室无供货授权或授权已过期 | 创建申领/配送 | 拒绝并提示缺少有效授权 |
| AC-29 | 跨院区授权生效 | 目标科室无授权 | 新增院区/科室/库房授权后新建申领 | 授权后跨院区来源库可选，未授权时被拒绝 |
| AC-30 | 授权撤销拦截 | 存在依赖授权的未完成申领 | 撤销授权后拣配/签收 | 任务被拦截；历史记录可从后台查询（Q-43） |
| AC-31 | 目的库篡改 | 配送单目的库与申领收货库不同 | 签收 | 拒绝并提示配送目的库不一致 |
| AC-32 | 待办计数一致 | 操作人仅有部分节点可见 | 打开待审批目录 | 侧边计数与待办列表条数一致 |
| AC-33 | 收货库房无路线 | 科室无同院区供货库且无授权 | 创建科室收货库房 | 拒绝并提示先建立供货库或取得授权 |
| AC-34 | 采购数量正数 | 提交最小采购量/中包装数量/采购包装数量为 0、负数或小数 | 提交申请或保存目录 | 拒绝并提示必须为正整数；空值保存为 1 |
| AC-35 | 最小采购量倍数 | 商品最小采购量 10，采购或收货数量填 15 | 保存需求或收货单 | 拒绝，提示必须为最小采购量 10 的正整数倍 |
| AC-36 | 申领整数数量 | 申领数量填 1.5（或审批数量填 1.5） | 提交申领/确认审批 | 拒绝，提示申领数量或审批数量必须为整数 |
| AC-37 | 部分签收 | 配送数量 10，实际签收 6 | 按 6 签收 | 二级库 +6；一级库释放 4 回可用；配送单记录签收数量 6 |
| AC-38 | 三级库转移 | 科室配置三级库，二级库扫码消耗散货 10 | 提交消耗 | 二级库 -10 并生成结算；三级库 +10，写 `tertiary_in` 事件与关联 |
| AC-39 | 高值未绑患者 | 高值唯一码已签收但未绑定患者 | 登记消耗 | 仅生成领用记录并转入三级库，不生成结算；绑定患者后才消耗结算 |
| AC-40 | 消耗幂等 | 同一 `operationId` 连续提交两次消耗 | 第二次提交 | 返回原消耗单，库存与结算不重复 |

### 9.3 回归命令

```powershell
mvn -f backend/pom.xml test
npm --prefix frontend run build
npm run test:smoke:business-ui
```

真实 MySQL 并发用例需显式开启：

```powershell
$env:SPD_MYSQL_INTEGRATION_TESTS='true'
mvn -f backend/pom.xml "-Dtest=OperationalHighValueMysqlConcurrencyTest" test
```

### 9.4 验收判定

- P0 场景全部通过，P1 场景通过率 ≥ 95%，无阻塞级缺陷。
- 库存、结算、追溯三类数据在验收前后做对账，差异为 0。
- 前端构建无 TypeScript 错误，`frontend/src` 下无生成的 `*.js`/`*.vue.js`。

---

## 10 版本范围、已知限制与后续规划

### 10.1 本期已实现范围

- 主数据：目录准入（多级审批）、医院目录、供应商/厂家、院区/科室/库房/货位、科室库房目录、证照台账与版本。
- 采购：智能补货分析、需求、混合计划、按配送商拆单、订单全状态、跟踪、附件、备注。
- 收货：自建/临时/MCP 草稿、批次效期、合格/不合格、UDI、审核入库、拒收。
- 库存：余额、流水、定数包/唯一码/批次视图、盘点、调价、退货。
- 科室：申领（本科室目录）、智能申领、补货/缺货、拣配（散货/定数包/高值）、签收、消耗、反消耗、红冲。
- 合规：UDI 追溯、高值计费回传、收费明细、冷链登记、召回隔离、PDA 记录、审计。
- 财务：三种结算点、结算单、发票、红冲。
- 运营：驾驶舱、5 张报表、首页工作台、大屏。
- 系统：用户/角色/权限、审批流、配置、字段、配置命中、打印模板、通知、AI 助手。
- 主数据准入整改：负责人补派、主体与证照统一校验、目录可用性口径、跨院区供货授权（v1.1）。
- 院区供货授权与配送路线校验：默认同院区、跨院区显式授权、目的库固化与移动端资格过滤（v1.2）。
- 集成：MCP 一期/二期/三期已实现部分、HIS 收费明细、移动端在线作业。

### 10.2 明确的非目标

- 不在院内端实现供应商商品维护、发货、对账操作（在 MCP）。
- 不恢复「库存事件快照」业务模块，不在补货/消耗/收费/冷链/召回页面展示快照数据。
- 库存管理不承担流水查询；流水不承担余额查询。
- 不做医保结算、银行付款、税务开票。
- 不做多医院 SaaS 计费与开通。

### 10.3 待确认与差距清单

> 编号 Q-xx 与正文引用一致；“建议”列为产品侧建议，需业务方确认后进入迭代。

| 编号 | 问题 | 影响 | 建议 | 优先级 |
| --- | --- | --- | --- | --- |
| Q-01 | 医院目录列表状态筛选未生效（后端未拼 `status` 条件） | 用户以为筛选了，实际返回全部 | 补查询条件并加测试 | P1 |
| Q-02 | 待审批目录“初审中/复审中”既做本地匹配又当 `approvalStep` 传后端 | 选中后列表大概率为空 | 统一用后端状态/步骤筛选 | P1 |
| Q-03 | 目录申请无撤回、无草稿 | 提交后只能等审批人退回 | 增加撤回与草稿能力 | P2 |
| Q-04 | `routing` 为查询盲区，事务外残留无法审批/检索 | 极少数异常单卡死 | 增加补偿任务/管理入口 | P2 |
| Q-05 | 院区删除无引用校验 | 被引用的院区可被软删 | 补引用校验 | P2 |
| Q-06 | 证照无主动到期通知/待办、无续证审批流（仅工作台预警与准入拦截） | 到期处理依赖人工巡检 | 增加到期提醒、待办与续证审批 | P1 |
| Q-07 | 定数包模板只能单商品，无 BOM、无打包价、无科室专属模板 | 组合包/定价场景不支持 | 单独立项设计 BOM 与定价 | P1 |
| Q-08 | 补货两套口径（消耗单 vs 库存事件），且请求体可传当前库存 | 建议量可能不一致/被绕过 | 统一口径，服务端取真实库存 | P0 |
| Q-09 | 缺货任务无法关闭，概览却按 `closed` 统计 | 任务永远“待补货” | 增加完成/关闭动作 | P1 |
| Q-10 | 申领审批通过不自动生成拣配/补货任务 | 依赖人工拣配，易漏单 | 明确是否自动生成待拣任务 | P1 |
| Q-11 | 供应商退货不冲减结算、不校验是否已结算 | 已结算批次退货账务不清 | 增加结算校验/冲减规则 | P0 |
| Q-12 | 高值计费无退费/红冲 | 退费只能线下处理 | 设计高值红冲与库存回补 | P0 |
| Q-13 | 高值无独立住院号/手术/麻醉字段，`inpatientNo` 复用 `patient_no` | 查询与监管口径不足 | 增加住院号/手术号字段 | P1 |
| Q-14 | 冷链只有手工单点温度，无设备/阈值/处置闭环 | 不满足冷链监管 | 补设备接入与处置流程 | P0 |
| Q-15 | 无解隔离接口 | 隔离库存成为死库存 | 增加解隔离与审批 | P1 |
| Q-16 | PDA 离线上传只落记录，不重放业务 | 离线场景不可用 | 实现回放或明确下线 | P1 |
| Q-17 | 结算确认、手工补结算无前端入口 | 财务只能调 API | 补页面按钮与权限 | P0 |
| Q-18 | 发票无法关联结算单、无部分开票控制 | 开票超额/对账困难 | 补关联与额度校验 | P1 |
| Q-19 | 驾驶舱读快照未追加数据权限 | 科室用户可见全院 | 按查看人裁剪或明确开放 | P1 |
| Q-20 | 报表口径未书面确认（集采含未审核收货、商品明细实为余额） | 报表被误读 | 页面标注口径 + 口径文档 | P1 |
| Q-21 | 系统配置 8 个默认键中 7 个未接线，`effective_mode` 不生效 | 配置“改了没用” | 收敛为真实配置或标注只读 | P1 |
| Q-22 | 字段选项停用后前端可能仍提交 | 脏数据 | 服务端校验 + 前端刷新 | P2 |
| Q-23 | 打印无预览/打印机选择/二维码，自定义字段渲染 `-` | 标签能力受限 | 补预览与二维码 | P2 |
| Q-24 | 审计 `operator_id`/`before_data` 恒空，无服务端导出/清理 | 追责与合规不足 | 补字段与导出、保留策略 | P1 |
| Q-25 | 首页待办只弹窗不跳转单据 | 处理效率低 | 待办直接跳详情 | P2 |
| Q-26 | 移动端无完整离线队列、无摄像头扫码 | 现场体验受限 | 纳入移动端迭代 | P2 |
| Q-27 | MCP 开户绑定、目录反向上传、事务触发、告警未落地 | 双端协同不完整 | 按 MCP PRD 分期实施 | P1 |
| Q-28 | `in_transit_qty` 无写入路径 | 在途口径不可用 | 明确调拨场景或移除字段 | P2 |
| Q-29 | 多处历史/预留状态未使用（申领 `draft/signed/cancelled`、结算 `draft`、发票无作废） | 状态机冗余 | 收敛枚举与文档 | P2 |
| Q-30 | 权限与数据隔离不完整：消耗/签收/缺货/PDA/高值计费缺少独立动作权限码；无院区、供应商维度隔离；部分历史角色授权不完整（科室树与多角色口径已修正，见 5.13） | 存在越权或扩权风险 | 补动作码与院区/供应商隔离，按职责重配角色 | P0 |
| Q-31 | 盘点预览的差异展示为 `账面−实盘`，与后端 `diff_qty = 实盘−账面` 及保存后明细方向相反 | 预览阶段可能把盘盈/盘亏看反 | 统一预览与保存后的符号和文案 | P0 |
| Q-32 | 存量审批节点缺负责人：152 张待审申请的当前待办节点负责人为空（另有 403 个等待节点、53 个已完成空负责人节点），普通用户无法匹配 | 审批停滞，未补派时新申请提交被拒 | 逐单确认指定人后补派，保留原值与原因；统一待办、详情、单批审批判定 | P0 |
| Q-33 | 管理员与自审：节点级 admin/system 特例已移除，但 RBAC 仍对 `ROLE_ADMIN` 全局放行；紧急代办缺少独立权限与复核流程 | 经办审批分离的紧急场景无标准做法 | 需要时单设代办权限、原因与复核记录 | P1 |
| Q-34 | 主体关联仍以名称为输入：新品申请/变更须命中唯一启用档案，但历史数据中 143 张待审新品有 140 张缺供应商 ID、141 张缺厂家 ID；83 个启用商品中 18/14 个关联停用供应商/厂家 | 同名易关联错误档案，历史断链 | 逐步改用主体 ID/稳定编码并生成待匹配清单，人工确认 | P1 |
| Q-35 | 证照口径未覆盖长期有效与豁免：当前固定要求注册证号与有效期，长期有效或豁免品类可能被误拦；历史启用商品中 39 个未填有效期 | 合规拦截可能过严或过松 | 明确必备证照、长期有效与豁免清单，统一校验 | P1 |
| Q-36 | 历史目录行可用性：列表、批量启用与申领已统一返回阻断原因，但历史 261 条启用目录中 3 条指向停用商品、55/43 条涉及停用供应商/厂家；采购与报表口径需核对 | 目录显示与可申领不一致 | 统一报表口径，历史行保留授权并标注阻断原因 | P1 |
| Q-37 | 组织匹配仍依赖名称：科室、库房、院区多处按名称解析（重名已报错）；库房类型 V122 已归一化，但院区仍按名称关联 | 同名或缺失院区档案时误判 | 统一以 ID 关联院区，迁移前生成重名与歧义清单 | P1 |
| Q-38 | 角色授权缺口：组织维护、目录经办、资质审核与院区供货授权未覆盖普通角色；合并入口（供应商厂家管理）按页签合并，仅授权单一页签时可能先发无权请求 | 页面可用性不一致、请求失败 | 按职责拆分配置角色与页签权限，直接访问查询参数同样校验 | P1 |
| Q-39 | 同商品编码历史存在 2 张在审信息变更；新提交已加互斥检查与行锁 | 并发或重复申请 | 核对历史来源与轮次；如需严格互斥补充并发提交测试 | P2 |
| Q-40 | 跨院区供货授权未配置：V125 已建 `campus_supply_grant`，当前无有效授权；存在 5 个 TEST 特征中心库与 1 张跨院区历史配送 | 共享范围与测试数据归属待定 | 院方确认供货库、收货库、科室、范围与有效期后配置；TEST 库先核实再隔离 | P1 |
| Q-41 | 跨院区授权仅覆盖一级/中心库向科室库供货，跨院区目录与反向共享未支持 | 部分跨院区业务场景无法配置 | 若需扩展，单独立项并先明确目录授权口径 | P1 |
| Q-42 | 拣配来源库按名称比对申领保存路线 | 同名库房可能误判来源库 | 改为按 warehouseId 比对 | P1 |
| Q-43 | 授权撤销或到期后，移动端与拣配列表不再显示相关任务 | 历史追溯需走后台查询 | 确认是否保留只读历史入口 | P2 |
| Q-44 | 目录可用性要求科室与库房同院区，跨院区授权不使目录行可用 | 跨院区申领的目录口径待确认 | 明确目录是否随授权扩展 | P1 |

### 10.4 建议的迭代顺序

1. **P0 账实与资金安全**：Q-08、Q-11、Q-12、Q-14、Q-17、Q-30、Q-31、Q-32。
2. **P1 业务闭环**：Q-01、Q-02、Q-06、Q-07、Q-09、Q-10、Q-13、Q-15、Q-16、Q-18、Q-19、Q-20、Q-21、Q-24、Q-27、Q-33、Q-34、Q-35、Q-36、Q-37、Q-38、Q-40、Q-41、Q-42、Q-44。
3. **P2 体验与增强**：Q-03、Q-04、Q-05、Q-22、Q-23、Q-25、Q-26、Q-28、Q-29、Q-39、Q-43。

---

## 附录 A 菜单-路由-权限码映射

| 功能码 | 菜单 | 路由 | 权限码 | 视图 |
| --- | --- | --- | --- | --- |
| `dashboard` | 首页/工作台 | `/` | `dashboard` | `DashboardRealtimeView` |
| `pending-product-catalog` | 待审批目录 | `/features/pending-product-catalog` | `pending-product-catalog` | `PendingProductCatalogView` |
| `hospital-product-catalog` | 医院目录 | `/features/hospital-product-catalog` | `hospital-product-catalog` | `MasterDataListView` |
| `supplier-manufacturer-management` | 供应商厂家管理 | `/features/supplier-manufacturer-management` | `supplier-management` / `manufacturer-management` | `MasterDataListView` |
| `campus-management` | 院区管理 | `/features/campus-management` | `campus-management` | `MasterDataListView` |
| `department-management` | 科室管理 | `/features/department-management` | `department-management` | `MasterDataListView` |
| `department-warehouse-catalog` | 科室库房目录 | `/features/department-warehouse-catalog` | `department-warehouse-catalog` | `MasterDataListView` |
| `warehouse-location-management` | 库房/货位管理 | `/features/warehouse-location-management` | `warehouse-location-management` | `MasterDataListView` |
| `license-management` | 证照管理 | `/features/license-management` | `license-management` | `LicenseManagementView` |
| `quota-template-maintenance` | 定数包模板维护 | `/features/quota-template-maintenance` | `quota-template-maintenance` | `QuotaPackageView` |
| `quota-safety-stock` | 定数安全量 | `/features/quota-safety-stock` | `quota-safety-stock` | `QuotaPackageView` |
| `packing-task-confirmation` | 打包任务确认 | `/features/packing-task-confirmation` | `packing-task-confirmation` | `QuotaPackageView` |
| `quota-label-unpack` | 定数包标签与解包 | `/features/quota-label-unpack` | `quota-label-unpack` | `QuotaPackageView` |
| `quota-package-events` | 定数包事件 | `/features/quota-package-events` | `quota-package-events` | `QuotaPackageView` |
| `packable-loose-snapshot` | 可打包散货快照 | `/features/packable-loose-snapshot` | `packable-loose-snapshot` | `QuotaPackageView` |
| `print-template-settings` | 打印模板调整 | `/features/print-template-settings` | `print-template-settings` | `PrintTemplateSettingsView` |
| `purchase-management` | 采购管理 | `/features/purchase-management` | `purchase-management` | `PurchaseManagementView` |
| `receiving-acceptance` | 收货验收 | `/features/receiving-acceptance` | `receiving-acceptance` | `ReceivingAcceptanceView` |
| `inventory-management` | 库存管理 | `/features/inventory-management` | `inventory-management` | `InventoryWorkbenchView` |
| `inventory-events` | 库存交易流水 | `/features/inventory-events` | `inventory-events` | `InventoryWorkbenchView` |
| `replenishment-task` | 补货任务 | `/features/replenishment-task` | `replenishment-task` | `OperationalClosureView` |
| `shortage-reminder` | 缺货提醒 | `/features/shortage-reminder` | `shortage-reminder` | `OperationalClosureView` |
| `picking-delivery` | 拣配配送 | `/features/picking-delivery` | `picking-delivery` | `OperationalClosureView` |
| `picking-records` | 拣配记录 | `/features/picking-records` | `picking-records` | `PickingRecordsView` |
| `stock-return` | 退货管理 | `/features/stock-return` | `stock-return` | `StockReturnView` |
| `department-requisition` | 科室申领 | `/features/department-requisition` | `department-requisition` | `DepartmentRequisitionView` |
| `department-consumption` | 科室消耗 | `/features/department-consumption` | `department-consumption` | `OperationalClosureView` |
| `stocktaking-management` | 盘点管理 | `/features/stocktaking-management` | `stocktaking-management` | `InventoryWorkbenchView` |
| `udi-traceability` | UDI/唯一码追溯 | `/features/udi-traceability` | `udi-traceability` | `UdiTraceabilityView` |
| `high-value-consumables` | 收费耗材明细查询 | `/features/high-value-consumables` | `high-value-consumables` | `HighValueChargeDetailView` |
| `cold-chain-monitoring` | 冷链监控 | `/features/cold-chain-monitoring` | `cold-chain-monitoring` | `ColdChainMonitoringView` |
| `recall-isolation` | 召回与隔离 | `/features/recall-isolation` | `recall-isolation` | `OperationalClosureView` |
| `pda-offline-record` | PDA 离线记录 | `/features/pda-offline-record` | `pda-offline-record` | `OperationalClosureView` |
| `audit-log` | 系统操作记录 | `/features/audit-log` | `audit-log` | `AuditLogView` |
| `settlement-reconciliation` | 结算对账 | `/features/settlement-reconciliation` | `settlement-reconciliation` | `OperationalClosureView` |
| `red-flush-management` | 红冲管理 | `/features/red-flush-management` | `red-flush-management` | `OperationalClosureView` |
| `batch-price-adjustment` | 价格调整 | `/features/batch-price-adjustment` | `batch-price-adjustment` | `InventoryWorkbenchView` |
| `invoice-management` | 发票管理 | `/features/invoice-management` | `invoice-management` | `InvoiceManagementView` |
| `operation-cockpit` | 运营驾驶舱 | `/features/operation-cockpit` | `operation-cockpit` | `OperationCockpitView` |
| `spd-his-reconciliation-report` | SPD-HIS 收费核对 | `/features/spd-his-reconciliation-report` | `spd-his-reconciliation-report` | `SpdHisReconciliationReportView` |
| `supplier-delivery-ledger-report` | 供应商供货明细台账 | `/features/supplier-delivery-ledger-report` | `supplier-delivery-ledger-report` | `RegulatoryReportView` |
| `centralized-procurement-progress-report` | 集采执行进度 | `/features/centralized-procurement-progress-report` | `centralized-procurement-progress-report` | `RegulatoryReportView` |
| `inventory-movement-summary-report` | 全院物资进销存汇总 | `/features/inventory-movement-summary-report` | `inventory-movement-summary-report` | `RegulatoryReportView` |
| `inventory-product-detail-report` | 进销存商品明细 | `/features/inventory-product-detail-report` | `inventory-product-detail-report` | `InventoryProductDetailView` |
| `user-management` | 用户管理 | `/features/user-management` | `user-management` | `UserRoleManagementView` |
| `role-permission` | 角色权限 | `/features/role-permission` | `role-permission` | `UserRoleManagementView` |
| `approval-flow-settings` | 审批流设置 | `/features/approval-flow-settings` | `approval-flow-settings` | `ApprovalFlowSettingsView` |
| `system-config` | 系统配置 | `/features/system-config` | `system-config` | `SystemConfigView` |
| `field-option-management` | 字段管理 | `/features/field-option-management` | `field-option-management` | `FieldOptionManagementView` |
| `config-hit-explanation` | 配置命中说明 | `/features/config-hit-explanation` | `config-hit-explanation` | `ConfigHitExplanationView` |
| `screen/workbench` | 工作台大屏 | `/screen/workbench` | `dashboard` | `WorkbenchScreenView` |

## 附录 B 状态与枚举字典

### B.1 业务单据

| 对象 | 枚举 |
| --- | --- |
| 商品申请 | `pending_initial` 待审批、`pending_final` 流转中、`pending_step_N` 第 N 级待审批、`routing` 提交中、`returned` 退回修改、`rejected` 已驳回、`approved` 已通过 |
| 申请类型 | `新品准入`、`信息变更`、`资质更新`、`价格调整`、`停用申请` |
| 采购需求 | `draft` 草稿、`pending_review` 待审核、`approved` 已审核、`planned` 已转计划、`rejected` 已驳回 |
| 采购计划 | `draft` 草稿、`approved` 已审批、`executed` 已转订单、`rejected` 已驳回 |
| 采购订单 | `draft` 草稿、`pending_approval` 待审批、`approved` 已审批、`sent` 已发送、`closed` 已关闭、`voided` 已作废、`rejected` 已驳回 |
| 收货单 | `draft` 待验收、`approved` 已入库、`rejected` 已拒收 |
| 退货单 | `pending_confirm` 待确认、`confirmed` 已确认、`cancelled` 已取消 |
| 科室申领 | `pending_approval` 待审批、`approved` 已通过、`partial_picked` 部分拣配、`picked` 已拣配、`rejected` 已驳回 |
| 申领明细类型 | `high_value` 高值、`quota_package` 定数包、`loose` 散货 |
| 配送单 | `picked` 已拣配、`signed` 已签收、`cancelled` 已取消 |
| 配送类型 | `loose` 散货、`package` 定数包、`unique_code` 唯一码 |
| 科室消耗 | `confirmed` 已确认、`reversed` 已红冲 |
| 消耗来源 | `inventory` 库存消耗、`manual_high_value` 手工高值、`quota_package_label` 定数包扫码 |
| 盘点单 | `draft` 草稿、`approved` 已审批 |
| 打包任务 | `pending_confirm` 待确认、`need_recalculate` 待重算、`confirmed` 已确认、`cancelled` 已取消、`terminated` 已终止 |
| 定数包标签 | `pending_print` 待打印、`available` 可用、`picked` 历史状态（当前代码使用 `delivered`）、`delivered` 配送中、`signed` 已签收、`consumed` 已消耗、`settled` 已结算、`void` 已作废 |
| 高值收费 | `charge_ready` 待计费、`charged` 已计费 |
| 结算单 | `pending_confirm` 待确认、`confirmed` 已确认（`draft` 未使用） |
| 发票 | `pending_verification` 待核验、`verified` 已核验 |
| 批次调价 | `draft` 草稿、`approved` 已审批 |
| 召回/隔离 | `pending_receipt` 待入库、`received` 已入库、`isolated` 已隔离 |
| 冷链异常 | `pending_dispose` 待处置（无关闭状态写入） |
| PDA 离线 | `replayed` 已回放（记录态） |
| 移动回执 | `pending` 处理中、`succeeded` 已成功、`rejected` 已拒绝 |

### B.2 追溯状态

`in_stock` 在库、`requisitioned` 已申领、`delivery_picked` 已拣配、`patient_bound` 患者绑定、`delivered` 已配送、`signed` 已签收、`consumed` 已消耗、`settled` 已结算、`isolated` 已隔离、`recall_in_transit` 召回在途、`cancelled` 已取消、`void` 已作废。

### B.3 库存交易类型

见 4.4.4 表；价值类只有 `batch_price_adjustment`。

### B.4 数据范围

`1` 全部、`2` 本部门、`3` 本部门及下级、`4` 仅本人、`5` 自定义部门。

### B.5 配置类型

`base`、`workflow`、`permission`、`parameter`、`audit`、`data`、`integration`。

## 附录 C 代码索引

| 主题 | 代码位置 |
| --- | --- |
| 库存余额与事件 | `backend/src/main/java/com/hospital/spd/supplychain/service/InventoryMovementService.java`、`common/service/InventoryEventService.java` |
| 库存查询 | `supplychain/service/InventoryService.java`、`InventoryEventQueryService.java` |
| 采购 | `supplychain/service/PurchaseOrderService.java`、`MixedPurchasePlanService.java`、`PurchaseFlowCommandRunner.java` |
| 收货 | `supplychain/service/ReceivingOrderService.java` |
| 科室闭环 | `supplychain/service/OperationalClosureService.java`、`OperationalDeliveryModule.java`、`OperationalConsumptionModule.java`、`OperationalRequisitionModule.java`、`OperationalShortageModule.java` |
| 高值/计费 | `supplychain/service/OperationalHighValueModule.java`、`specialty/service/HighValueTraceFlowService.java` |
| 定数包 | `supplychain/service/QuotaTemplateService.java`、`PackingTaskService.java`、`QuotaPackagePricingService.java`、`specialty/service/QuotaPackageTraceFlowService.java` |
| 结算 | `supplychain/service/SettlementPointService.java`、`OperationalSettlementModule.java` |
| 风险 | `supplychain/service/OperationalRiskModule.java` |
| 审批 | `system/service/ApprovalFlowService.java`、`ApprovalFlowGuard.java`、`masterdata/service/ProductApprovalService.java` |
| 审批补派 | `masterdata/service/CatalogManagerAssignmentService.java`、`CatalogApprovalRouteService.java` |
| 权限 | `common/RbacAuthorizationService.java`、`DataScopeService.java`、`SecurityConfig.java` |
| 院区供货授权 | `masterdata/service/CampusSupplyGrantService.java`、`CampusSupplyPolicy.java`、`supplychain/service/RequisitionRoute.java` |
| 证照校验 | `licenses/LicenseEligibilityService.java` |
| 配置 | `system/service/SystemConfigService.java`、`FieldOptionService.java` |
| 报表 | `system/service/SpdHisReconciliationReportService.java`、`RegulatoryReportCenterService.java`、`OperationCockpitService.java` |
| 单号 | `common/service/DocumentNumberService.java`、`DocumentKind.java` |
| 迁移 | `backend/src/main/resources/db/migration/V*.sql` |
| 菜单/路由 | `frontend/src/config/featureCatalog.ts`、`frontend/src/router/index.ts` |

## 附录 D 参考资料

| 文档 | 用途 |
| --- | --- |
| `AGENTS.md` / `CLAUDE.md` | 项目指令、产品边界、验证要求 |
| `CONTEXT.md` | 领域术语与不变量 |
| `docs/ARCHITECTURE.md` | 分层与组织模型 |
| `docs/database-dictionary.md` | 92 张表、1156 个字段说明 |
| `docs/plans/2026-11-25-spd-mcp-integration-prd.md` | MCP 对接完整契约 |
| `docs/business/SPD-MCP业务操作思维导图.md` | 业务操作全景 |
| `docs/reviews/*.md` | 历史评审与缺陷记录 |
| `docs/reviews/2026-12-14-master-data-audit.md` | 主数据与商品准入审计（P0/P1/P2） |
| `docs/reviews/2026-12-14-catalog-remediation.md` | 目录审批与主数据整改记录 |
| `docs/reviews/2026-12-14-campus-warehouse-check.md` | 跨院区库房关系核查 |
| `docs/reviews/2026-12-14-uncommitted-code-audit.md` | 本地与 CODEX 未提交代码审计（跨院区供货路线） |
| `docs/runbooks/concurrency-flow.md` | 并发压测与门禁 |
| `_bmad-output/deferred-work.md` | 历史遗留与验证缺口 |

---

> **文档维护说明**
>
> 1. 本文与代码不一致时，以代码为准，并在下一次评审修正文档。
> 2. 新增/调整功能时，同步更新：功能清单、状态机、接口、数据表、验收场景、Q 清单。
> 3. 涉及库存、结算、审批、追溯的改动，必须在 PR 中附对应验收场景与测试证据。
