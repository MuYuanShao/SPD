# 41–76 项二次复核

仅静态查阅。部分验证表示测试源码或实现覆盖部分要求，本轮未运行。仍未定位仅指所列范围。J 为 `backend/src/main/java/com/hospital/spd`，S 为 J 下的 `supplychain/service`，T 为 `backend/src/test/java/com/hospital/spd/supplychain/service`，F 为 `backend/src/main/resources/db/migration`。第45项因原判冲突后已有相关改动，一并复核。

|编号|复核状态|新增代码或测试证据含行号|剩余验收点|
|---|---|---|---|
|41|仍未定位|检索 F 及 J 的“无单配送”“紧急配送”，T/ReceivingOrderServiceTest.java:794 仅复核采购订单状态|无订单发货前的医院审批记录和阻断。|
|42|部分验证|T/ReceivingOrderServiceTest.java:477、491、631、654、728 覆盖数量、并发超收和单件码约束|双端批次导入、近效设置和紧急补单防重。|
|43|部分验证|S/ReceivingOrderService.java:289–295 联查订单价、验收价和金额|部分拒收后追溯两份原单与三类金额。|
|44|仍未定位|F 检索 ocr_、OCR识别，T/ReceivingOrderServiceTest.java:437–477 为验收字段校验|本地异步多页识别、双端人工确认及原件映射。|
|45|部分验证|T/ReceivingOrderServiceTest.java:39–49、600、654 与 T/DeliveryMysqlAcceptanceTest.java:751、781 含寄售分类、逐件码和实签结算异常回滚|原入库结算冲突已有改动，仍需按仓两种模式验证分次拒收及补送。|
|46|仍未定位|T/InventoryMovementServiceTest.java:121 测无货位余额，F 检索“入库即上架”“延后上架”|三种仓库策略切换及待上架库存可用性。|
|47|部分验证|T/ReceivingOrderServiceTest.java:754、768 验拒收原因，T/OperationalRiskModuleTest.java:55 验原仓隔离|验证四类拒收处置及分区、移位、授权拣货。|
|48|部分验证|T/StocktakingScannerTest.java:23–42 对包内数和身份歧义设断言，T/InventoryServiceTest.java:152 保护实例库存|低值单件、包及批号各自全链路反查。|
|49|部分验证|T/UdiTraceabilityServiceTest.java:22 拒绝未知码，T/OperationalHighValueModuleTest.java:151 拒绝不一致双码|全院唯一性、纠错审批、低值组拆包的父子码历史。|
|50|发现差距|T/DeliveryMysqlAcceptanceTest.java:843 有排过期测试，S/InventoryMovementService.java:89、224 以批次编号排序|构造同效期逆序入库，验证可配置先进先出和指定扫码优先。|
|51|部分验证|T/OperationalRiskModuleTest.java:55、137 和 T/InventoryMovementServiceTest.java:309 验原仓隔离与余额转移|全院冻结叠加局部冻结，解除后数量守恒。|
|52|仍未定位|T/OperationalRiskModuleTest.java:55–137 仅见隔离和召回，F 检索“质量冻结”“管理冻结”|验证质量冻结不可绕过，管理冻结仅审批后可用。|
|53|发现差距|T/InventoryServiceTest.java:180、211 提供库存预览，F 检索“盲盘”无匹配|盲盘权限下逐一核对页面、响应、导出不含账面数。|
|54|部分验证|T/InventoryServiceTest.java:427、449 涵盖盘亏与负库存，T/DeliveryMysqlAcceptanceTest.java:406、433 涵盖实例损失|责任和原因配置及已结算散货的防重。|
|55|部分验证|T/InventoryServiceTest.java:45、138、165、405 含审批、过时快照和盘盈|未知来源隔离、分类纠错及三种锁下并发。|
|56|仍未定位|T/StockReturnServiceTest.java:185、249 涵盖退库与跨院校验，F 检索“借调”|同级科室借调和调拨分别留单。|
|57|仍未定位|T/StockReturnServiceTest.java:159、212 为退库，F 检索“借调归还”|同级未结算按使用方归属，已结算转库存且仅提示归还。|
|58|发现差距|T/InventoryMovementServiceTest.java:78、99 验包与余量隔离，S/InventoryMovementService.java:224、329 未按已结算优先排序|同批次混合余额先耗已触发结算，再按入库时间。|
|59|部分验证|T/InventoryMovementServiceTest.java:45 验过期禁耗，T/StockReturnServiceTest.java:135、147 覆盖退货限制|实测未结算过期批次可退且不增应付。|
|60|仍未定位|F 检索“滞销”，T/ReceivingOrderServiceTest.java:589 仅测停用产品拦截|按等级和范围验证需求池、直采两入口。|
|61|部分验证|T/DeliveryMysqlAcceptanceTest.java:406 为已结算高值报损，T/InventoryMovementServiceTest.java:45 为过期散货报损|补齐低值多次有效提醒、医院承担、原结算不变的组合。|
|62|仍未定位|F 检索“任务监控”“指定提醒”，J/system/service 下检索“报错时间”|失败原因、时间、分权与指定通知。|
|63|仍未定位|F 检索“健康监控”“恢复提醒”“任务补偿”|调度停摆时独立发现、升级、补偿、防重及恢复审计。|
|64|仍未定位|T/InventoryServiceTest.java:427、449 为盘亏数量校验，F 检索“提醒失败”“报损责任”|提醒故障仍可报损并转调查，禁止直接归责。|
|65|部分验证|T/SafetyStockServiceTest.java:101、168、218 与 T/OperationalShortageModuleTest.java:150、164 验模板、上下限与仓库归属|同科多仓按商品覆盖补货方式和确认方式。|
|66|仍未定位|T/OperationalShortageModuleTest.java:42、78、105 仅测缺货及建议，F 检索“入库即消耗”|验证仅人工或定期定量，重复签收无补货循环。|
|67|部分验证|T/DeliveryMysqlAcceptanceTest.java:189、205、555 涵盖需求优先级、签收补缺和申领来源|独立补货任务与申领同队列且逐行回溯。|
|68|部分验证|T/OperationalDeliveryModuleTest.java:88、251、431 及 T/DeliveryMysqlAcceptanceTest.java:474、801 验拣货绑定、签收和并发|扫码前零占用、取消未发出拣货后释放、签收转移。|
|69|仍未定位|T/InventoryMovementServiceTest.java:363、376 有释放数量保护，F 检索“拣货超时”|超时仅提醒两类人员，核实后人工解除占用。|
|70|部分验证|T/DepartmentRequisitionSmartServiceTest.java:45、77 和 T/OperationalDeliveryModuleTest.java:238 有建议选取与队列过滤|科室目录覆盖、波次并发、扣除未完成量和历史首页。|
|71|部分验证|J 的测试对应目录 mobile/MobileSigningServiceTest.java:26–51 验码集及复核复用|按配置验单方、双人和电子签名凭据。|
|72|部分验证|J 的测试对应目录 mobile/MobileSigningServiceTest.java:39、66 校验人员及权限，T/DeliveryMysqlAcceptanceTest.java:495 复核院区授权|超时保持待签、代签授权与实际签收人记录。|
|73|部分验证|T/DeliveryMysqlAcceptanceTest.java:671、914 验部分签收回收和重新拣货，T/OperationalDeliveryModuleTest.java:345、390 验选择性签收|路线箱码、按原因补送或关闭及收回核实。|
|74|部分验证|T/DeliveryMysqlAcceptanceTest.java:349、474、538 覆盖三级库绑定及保存的签收仓|四类科室不同并共用仓时逐项核对归属。|
|75|部分验证|T/DeliveryMysqlAcceptanceTest.java:695、723 验三级库转移及退库原价冲减|按场景切换归属，已结算调拨无重复成本。|
|76|部分验证|T/OperationalHighValueModuleTest.java:43、56、92、151 及 T/DeliveryMysqlAcceptanceTest.java:329、360 验计费重试、一致性及回滚|双向扫码、暂存及异常补采防重，接口方式留待现场。|
