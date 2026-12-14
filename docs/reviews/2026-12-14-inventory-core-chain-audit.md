# 库存核心链路审计（验收 → 签收 → 消耗 → 三级库）

2026-12-14 · 只读审计 · 未改动业务代码

## 一、链路映射

| 步骤 | 实现位置 | 库存/事件 | 单据与关联 |
| --- | --- | --- | --- |
| 验收入库 | `ReceivingOrderService.approveReceiving` | 收库 `available + 合格数`，`purchase_receive_in`；收货库≠目标库时补 `warehouse_transfer_out/in` | `receiving_order draft→approved`；生成 `inventory_batch`；高值生成唯一码与 `center_inbound` |
| 定数包打包 | `PackingTaskService` | 建单预占 `available→locked`（不写事件）；确认 `consumeLocked` 写 `quota_pack_out`，locked 减少 | 任务 `pending_confirm→confirmed`；标签 `pending_print`，打印后 `available` |
| 科室申领 | `OperationalRequisitionModule` | 不动库存 | `pending_approval→approved/rejected`；模板快照落明细 |
| 拣配·散货 | `OperationalDeliveryModule.confirmLoosePicking` | **一级库 available 直接扣减**，写 `delivery_loose_out` + `spd_delivery_batch` | 配送单 `picked`；申领进入 `partial_picked/picked` |
| 拣配·定数包 | `confirmPicking`（package 分支） | 不改余额 | 标签 `available→delivered`；写 `delivery_out` 事件与追溯 |
| 拣配·高值 | `confirmHighValuePicking` | 不改余额、不锁量 | `inventory_batch_trace_code=delivery_picked`；绑定配送单 |
| 签收 | `signDelivery` | 散货：二级库 `available↑`，`delivery_sign_in`；定数包：二级库 `available↑`，标签 `signed`；高值：`transferSpecificBatch` 源-1 目的+1 | 配送单 `picked→signed`；追溯 `department_sign` |
| 科室消耗 | `OperationalConsumptionModule.createConsumption` | 从所选库房 FIFO 扣减：`department_consumption_out`；定数包逐批 `quota_package_scan_out`；高值逐码扣减 | 生成 `department_consumption(_item)`；按批次结算点生成结算明细 |
| 高值计费回传 | `OperationalHighValueModule.receiveBillingCallback` | 唯一码 1 件 `high_value_billing_deduct` | 写 `high_value_charge`、患者绑定、追溯 `consumed`；幂等键 `external_charge_no` |

## 二、缺口与风险

### P0

1. **部分签收与回库缺失**：`signDelivery` 只能整单签收，无“按数量/按标签/按唯一码”的部分签收入口；已拣散货已在一级库实扣且无 `in_transit_qty` 写入，定数包/高值也只有状态占用，不存在退回一级库的路径。
2. **二级库 → 三级库转移完全缺失**：`tertiary_in/tertiary_out` 事件类型只有枚举与前端展示，无任何写入代码；科室消耗只能“扣减所选库房”，无法把定数包/散货转入三级库。
3. **高值未绑患者仍可消耗**：`createConsumption` 高值分支只要求唯一码，`patientNo` 传 null 也能成功，且不写 `high_value_charge`，收费明细查不到该笔。
4. **高值拣配不占账**：拣配只改追溯状态，`inventory_balance.available_qty` 仍包含已拣未签单位；召回、盘点、可用量查询可能重复计算。
5. **交易类型归类错误**：`InventoryTransactionType` 把所有 `department_consumption_out/high_value_billing_deduct/delivery_loose_out` 归为一级库出库，三级库消耗会被记成“一级库出库”。

### P1

6. **散货拣配无幂等键**：`confirmLoosePicking` 每次调用生成新配送单并在剩余量内再次扣减，双击可重复出库。
7. **科室消耗无幂等键**：`consumption_no` 每次新建，双击可生成两张消耗单与两笔结算（结算来源唯一键只能防同一明细重复）。
8. **定数包签收不校验数量**：签收时未校验配送数量与标签绑定合计一致（高值有校验）。
9. **打包预占不写事件**：`available→locked` 无 `inventory_event`，事件账无法完整重建余额。
10. **关联关系偏弱**：`spd_delivery_order.requisition_no` 为字符串弱关联、`requisition_item_id` 无索引；`spd_delivery_package_binding` 无外键；`spd_delivery_quota_package` 已无代码引用。
11. **高值拣配并发风险**：签收时才做 `transferSpecificBatch`，并发签收可能因可用不足失败。

### P2

12. `picked_quantity` 仅在部分路径累加；散货/定数包不更新，申领在拣配即置 `picked`，与签收完成无状态区分。
13. 高值 `bindPatient` 后状态为 `patient_bound`，而手工消耗只接受 `signed`，绑定后无法手工消耗。
14. 消耗选库未限制库房层级；多库时依赖前端默认顺序。

## 三、重复生成风险

| 动作 | 当前防护 | 风险 |
| --- | --- | --- |
| 签收 | `status='picked'` 条件更新 + 事务 | 基本安全，缺部分签收 |
| 打包确认 | 任务状态条件更新 + 预占校验 | 安全 |
| 高值计费 | `external_charge_no` 唯一键 + 内容比对 | 安全 |
| 结算明细 | `(source_biz_type, source_biz_id)` 唯一 | 同一明细不重复；但并发撞键未捕获，整单失败 |
| 散货拣配 | 仅剩余量校验 | **双击可重复出库** |
| 科室消耗 | 无 | **双击可重复消耗与结算** |

## 四、作为底层核心逻辑应满足的不变量

1. **一条库存变动 = 一条不可变事件**；余额只能由事件累加解释。
2. **拣配即预占**：一级库 `available → locked`（散货/高值按批次或唯一码、定数包按标签），签收时 `locked → 出库`，取消/部分签收时 `locked → available`。
3. **配送单是唯一关联单据**：配送单 ↔ 申领明细 ↔ 预占记录 ↔ 标签/唯一码 ↔ 出库事件，均有稳定 ID 关联。
4. **签收幂等**：以状态条件更新收口；部分签收仅允许一次，剩余回库后单据关闭。
5. **消耗幂等**：客户端操作号或请求键唯一；同一来源业务只生成一条结算明细。
6. **高值消耗以患者绑定为前提**：HIS 计费回传必须带患者与外部收费号；未绑定的高值只允许“领用转移”到三级库。
7. **三级库转移成对写事件**：二级库 `tertiary_out` + 三级库 `tertiary_in`，并保持批次/标签/唯一码身份不变。
8. **交易类型按源库房类型归类**：一级库出库记 primary_out，二级库出库记 secondary_out，三级库记 tertiary_out。

## 五、待确认的实现口径

1. 三级库场景的结算时点：扫码出二级库即生成结算，还是等三级库实际使用/计费再生成。
2. 部分签收回库粒度：散货按数量、定数包按标签、高值按唯一码，未签部分恢复一级库可用。
3. 拣配预占是否统一改为 `locked_qty`（当前散货为直接扣减，定数包/高值为状态占用）。

## PRD 同步项

| 优先级 | 章节 | 问题 | 影响 | 建议 |
| --- | --- | --- | --- | --- |
| P0 | 4.4.6 | 部分签收与预扣回库缺失：配送单只能整单签收，已拣散货、定数包、高值无按数量/标签/唯一码的部分签收与退回一级库路径 | 科室少收时一级库与二级库账实不符 | 拣配统一 locked 预占；签收按数量/标签/唯一码确认，未签部分释放回一级库可用 |
| P0 | 4.4.8 | 二级库到三级库转移缺失：`tertiary_in/tertiary_out` 无写入代码，二级库消耗被交易类型归为一级库出库 | 三级库账不存在，交易流水分类错误 | 扫码出二级库时把散货/解包后定数包转入三级库，并按源库房类型归类交易 |
| P0 | 4.4.8 | 高值未绑定患者仍可手工消耗，且不写 `high_value_charge` | 违反高值计费边界，收费明细缺失 | 高值消耗必须带患者绑定与外部计费依据；未绑定只允许登记并转三级库 |
| P1 | 4.4.6 | 散货拣配与科室消耗缺少幂等键（双击可重复生成配送单/消耗单与结算） | 重复出库、重复结算 | 拣配增加 requestKey、消耗增加 operationId，并以唯一键兜底 |
| P1 | 5.1 | 关联与事件缺口：配送单与申领为字符串弱关联、定数包/高值拣配无扣减事件、打包预占无事件、定数包签收不校验数量 | 追溯与事件重建余额困难 | 补配送-申领-预占-标签/唯一码稳定关联与事件，签收校验数量 |
