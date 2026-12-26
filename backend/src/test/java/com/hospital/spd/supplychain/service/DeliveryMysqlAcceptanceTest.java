package com.hospital.spd.supplychain.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.hospital.spd.masterdata.CampusSupplyGrantRequest;
import com.hospital.spd.supplychain.QuotaTemplateRequest;
import com.hospital.spd.supplychain.PackingTaskRequest;
import com.hospital.spd.supplychain.PackageActionRequest;
import com.hospital.spd.masterdata.service.CampusSupplyGrantService;
import java.time.LocalDate;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** Exercises real delivery transactions against an owned, disposable MySQL schema. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"server.address=127.0.0.1","SPD_REFUND_TEST_ENABLED=true"})
@EnabledIfEnvironmentVariable(named = "SPD_MYSQL_INTEGRATION_TESTS", matches = "true")
class DeliveryMysqlAcceptanceTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase(); database.register(registry);
    }
    @AfterAll static void cleanup() { if (database != null) database.close(); }
    @Autowired JdbcTemplate jdbc;
    @Autowired InventoryMovementService movements;

    @Test @org.springframework.transaction.annotation.Transactional
    void looseIssueStrategyAndMixedOwnership() {
        long second = batch(code+"B", 10);
        jdbc.update("UPDATE inventory_batch SET production_batch_no='LOT',expire_date=CURRENT_DATE+INTERVAL 8 DAY WHERE product_id=?", productId);
        jdbc.update("UPDATE inventory_batch SET ownership_type='consignment',settlement_mode='actual_sale' WHERE batch_id=?", batchId);
        assertThat(movements.reserveAvailableFifo(sourceId,productId,BigDecimal.ONE).get(0).batchId()).isEqualTo(second);
        jdbc.update("UPDATE inventory_batch SET expire_date=CURRENT_DATE+INTERVAL 2 DAY WHERE batch_id=?",batchId);
        assertThat(movements.reserveAvailableFifo(sourceId,productId,BigDecimal.ONE).get(0).batchId()).isEqualTo(batchId);
        jdbc.update("UPDATE inventory_batch SET expire_date=CURRENT_DATE+INTERVAL 1 DAY WHERE batch_id=?",second);
        jdbc.update("INSERT INTO system_config(config_type,scope_type,scope_id,config_key,config_value) VALUES ('parameter','global','default','inventory.issue_strategy',JSON_QUOTE('FIFO')) ON DUPLICATE KEY UPDATE config_value=JSON_QUOTE('FIFO')");
        assertThat(movements.reserveAvailableFifo(sourceId,productId,BigDecimal.ONE).get(0).batchId()).isEqualTo(batchId);
        assertThat(movements.reserveSpecificBatch(sourceId,productId,second,BigDecimal.ONE).batchId()).isEqualTo(second);
    }
    @Autowired OperationalDeliveryModule delivery;
    @Autowired PackingTaskService packing;
    @Autowired CampusSupplyGrantService grants;
    @Autowired OperationalConsumptionModule consumption;
    @Autowired OperationalClosureReadModel readModel;
    @Autowired com.hospital.spd.mobile.MobileDeliveryRepository mobileDeliveries;
    @Autowired com.hospital.spd.specialty.service.QuotaPackageTraceFlowService trace;
    @LocalServerPort int port;
    String code, sourceName, requisitionNo;
    long productId, sourceId, targetId, otherTargetId, deptId, batchId, itemId, requisitionId;

    @BeforeEach void fixture() {
        code = "DA-" + UUID.randomUUID().toString().replace("-", "");
        sourceName = code;
        jdbc.update("INSERT IGNORE INTO campus (campus_code, campus_name) VALUES ('DELIVERY-TEST', '验收院区')");
        jdbc.update("INSERT INTO sys_dept (dept_code, dept_name, campus_name) VALUES (?, '配送验收科室', '验收院区')", code);
        deptId = id("SELECT dept_id FROM sys_dept WHERE dept_code = ?", code);
        jdbc.update("INSERT INTO product_category (category_code, category_name, level) VALUES (?, '验收分类', 1)", code);
        long category = id("SELECT category_id FROM product_category WHERE category_code = ?", code);
        jdbc.update("INSERT INTO product (product_code, product_name, spec_model, category_id, unit) VALUES (?, '配送验收耗材', '验收规格', ?, '个')", code, category);
        productId = id("SELECT product_id FROM product WHERE product_code = ?", code);
        sourceId = warehouse(code, "中心库", null);
        otherTargetId = warehouse(code + "-A", "科室库", deptId);
        targetId = warehouse(code + "-B", "科室库", deptId);
        batchId = batch(code, 10);
        requisitionNo = code;
        jdbc.update("INSERT INTO department_requisition (requisition_no, dept_id, warehouse_id, source_warehouse_id, requisition_type, status, applicant_id) VALUES (?, ?, ?, ?, 'normal', 'approved', 1)", requisitionNo, deptId, targetId, sourceId);
        requisitionId = id("SELECT requisition_id FROM department_requisition WHERE requisition_no = ?", requisitionNo);
        jdbc.update("INSERT INTO department_requisition_item (requisition_id, product_id, quantity, unit, item_type) VALUES (?, ?, 4, '个', 'loose')", requisitionId, productId);
        itemId = id("SELECT item_id FROM department_requisition_item WHERE requisition_id = ?", requisitionId);
    }

    @Autowired OperationalRiskModule risks;

    @Test void managementFreezeNeedsSecondOperator() {
        financeOperator();
        var doc=risks.createRecall(Map.of("businessType","isolate","freezeKind","management","scope","primary",
                "warehouseName",sourceName,"productCode",code,"batchNo",code,"reason","核对"));
        String no=doc.get("recallNo").toString();
        assertThat(stock(sourceId)).isZero();
        risks.releaseFreeze(no,"request");
        assertThatThrownBy(()->risks.releaseFreeze(no,"approve")).hasMessageContaining("其他");
        org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes()
                .setAttribute("currentUserId",2L,0);
        risks.releaseFreeze(no,"approve");
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        assertThatThrownBy(()->risks.releaseFreeze(no,"approve")).isInstanceOf(IllegalArgumentException.class);
        var quality=risks.createRecall(Map.of("businessType","isolate","scope","primary",
                "warehouseName",sourceName,"productCode",code,"batchNo",code,"reason","质量"));
        assertThatThrownBy(()->risks.releaseFreeze(quality.get("recallNo").toString(),"request")).hasMessageContaining("质量");
        assertThat(stock(sourceId)).isZero();
    }

    @Autowired InventoryInstanceLossService losses;
    @Autowired StockReturnService returns;

    private void financeOperator() {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute("currentUserId",1L);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));
    }

    @org.junit.jupiter.api.AfterEach void clearOperator() {
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
    }

    @Autowired OperationalHighValueModule highValue;
    @Autowired TestRestTemplate http;

    private record Account(long id, String username, String password, String token) {
        @Override public String toString() { return "Test account " + id; }
    }

    private String api(String path) {
        return "http://127.0.0.1:" + port + "/api" + path;
    }

    private Account account(String suffix, String... roles) {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).matches("spd_test_[0-9a-f]{32}");
        String username = code + suffix;
        String password = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sys_user(username,password,real_name,dept_id) VALUES (?,?,?,?)",
                username, new BCryptPasswordEncoder().encode(password), username, deptId);
        long userId = id("SELECT user_id FROM sys_user WHERE username=?", username);
        for (String role : roles) {
            assertThat(jdbc.update("""
                    INSERT INTO sys_user_role(user_id,role_id)
                    SELECT ?,role_id FROM sys_role WHERE role_code=? AND status=1 AND deleted=0
                    """, userId, role)).isOne();
        }
        var response = http.postForEntity(api("/auth/login"), Map.of("username", username, "password", password), JsonNode.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        var login = response.getBody();
        assertThat(login).isNotNull();
        assertThat(login.path("code").asInt(-1)).isZero();
        String token = login.path("data").path("token").asText();
        assertThat(token).isNotBlank();
        return new Account(userId, username, password, token);
    }

    private JsonNode command(Account actor, HttpMethod method, String path, Map<String, ?> body, int expectedCode) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(actor.token());
        var response = http.exchange(api(path), method, new HttpEntity<>(body, headers), JsonNode.class);
        assertThat(response.getStatusCode().value()).as("%s %s", method, path).isEqualTo(200);
        var result = response.getBody();
        assertThat(result).isNotNull();
        assertThat(result.path("code").asInt(-1)).as("%s %s: %s", method, path, result.path("message")).isEqualTo(expectedCode);
        return result;
    }

    @Test void conflictingBillingReceiptSurvivesRollback() {
        jdbc.update("""
                INSERT INTO high_value_charge(charge_no,source_system,external_charge_no,dept_name,patient_no,
                    product_code,product_name,quantity,amount,status,charge_time)
                VALUES (?,'AIMS',?,'验收科室','fixture',?,'耗材',1,10,'charged',NOW())
                """,code,code,code);
        var replay = highValue.receiveBillingCallback(Map.of("externalChargeNo",code,"quantity",1));
        assertThat((BigDecimal)replay.get("amount")).isEqualByComparingTo("10");
        assertThatThrownBy(()->highValue.receiveBillingCallback(Map.of("externalChargeNo",code,"quantity",1,"amount",11)))
                .hasMessageContaining("不一致");
        assertThat(id("SELECT occurrences FROM billing_receipt_conflict WHERE charge_no=?",code)).isOne();
        assertThat(id("SELECT amount FROM high_value_charge WHERE charge_no=?",code)).isEqualTo(10);
    }

    @Test void frozenApprovalQuorum() {
        var maker = account("maker", "admin");
        var first = account("first", "approver");
        var second = account("second", "approver");
        settleOnDepartmentConsumption();
        jdbc.update("""
                UPDATE product SET supplier_id=(SELECT supplier_id FROM inventory_batch WHERE batch_id=?),
                    purchase_price=10, min_purchase_qty=1 WHERE product_id=?
                """, batchId, productId);
        var line = Map.of("productCode",code,"quantity",1,"unit","个","estimatedUnitPrice",10);
        var created = command(maker, HttpMethod.POST, "/purchase-orders", Map.of(
                "supplierName",code,"deptId",deptId,"orderSource","manual","purchaseType","regular",
                "expectedArrivalDate",LocalDate.now().plusDays(7).toString(),"items",List.of(line)),0);
        String no = created.path("data").path("orderNo").asText();
        assertThat(no).isNotBlank();
        String key = "purchase-management:order-approval:" + no;
        String path = "/purchase-orders/" + no + "/action";
        var approve = Map.of("action","approve","opinion","同意");
        long step = id("""
                SELECT s.step_id FROM approval_flow_step s JOIN approval_flow f USING(flow_id)
                 WHERE f.feature_code='purchase-management' AND f.node_code='order-approval' AND f.status=1
                   AND f.deleted=0 AND s.status=1 AND f.scope_type='global' ORDER BY f.flow_id,s.step_order LIMIT 1
                """);
        long original = id("SELECT min_approvals FROM approval_flow_step WHERE step_id=?",step);
        try {
            jdbc.update("UPDATE approval_flow_step SET min_approvals=2 WHERE step_id=?",step);
            command(maker, HttpMethod.PUT, path, Map.of("action","submit","opinion","提交"), 0);
            jdbc.update("UPDATE approval_flow_step SET min_approvals=1 WHERE step_id=?",step);
            assertThat(id("SELECT min_approvals FROM business_approval_step WHERE document_key=? ORDER BY step_order LIMIT 1",key)).isEqualTo(2);
            assertThat(command(maker, HttpMethod.PUT, path, approve, 400).path("message").asText()).contains("无权审批");
            assertThat(id("SELECT COUNT(*) FROM business_approval_vote WHERE document_key=?",key)).isZero();
            command(first, HttpMethod.PUT, path, approve, 0);
            assertThat(command(first, HttpMethod.PUT, path, approve, 400).path("message").asText()).contains("重复提交");
            assertThat(jdbc.queryForObject("SELECT order_status FROM purchase_order WHERE order_no=?",String.class,no)).isEqualTo("pending_approval");
            command(second, HttpMethod.PUT, path, approve, 0);
            assertThat(id("SELECT COUNT(*) FROM purchase_order WHERE order_no=? AND order_status='approved' AND create_by=? AND approve_by=?",
                    no, maker.id(), second.id())).isOne();
            assertThat(jdbc.queryForList("SELECT operator_id FROM business_approval_vote WHERE document_key=?",Long.class,key))
                    .containsExactlyInAnyOrder(first.id(),second.id());
        } finally {
            jdbc.update("UPDATE approval_flow_step SET min_approvals=? WHERE step_id=?",original,step);
        }
    }

    @Test void olderLooseDemandHasPriorityEvenThroughDirectPicking() {
        jdbc.update("UPDATE department_requisition SET approve_time=NOW() WHERE requisition_id=?",requisitionId);
        jdbc.update("""
                INSERT INTO department_requisition(requisition_no,dept_id,warehouse_id,source_warehouse_id,
                   requisition_type,status,applicant_id,approve_time)
                VALUES (?,?,?,?,'normal','approved',1,DATE_SUB(NOW(),INTERVAL 1 DAY))
                """,code+"-old",deptId,targetId,sourceId);
        long earlier = id("SELECT requisition_id FROM department_requisition WHERE requisition_no=?",code+"-old");
        jdbc.update("INSERT INTO department_requisition_item(requisition_id,product_id,quantity,unit,item_type) VALUES (?,?,8,'个','loose')",
                earlier,productId);
        assertThatThrownBy(()->pickLoose(3)).hasMessageContaining("优先");
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        pickLoose(2);
        assertThat(stock(sourceId)).isEqualByComparingTo("8");
    }

    @Test void signedStockFillsOldestShortageOnce() {
        jdbc.update("UPDATE sys_dept SET dept_name=? WHERE dept_id=?",code,deptId);
        for (int n=-1;n<2;n++) jdbc.update("""
                INSERT INTO shortage_replenishment_task(task_no,dept_name,product_code,product_name,min_qty,current_qty,
                    replenish_qty,status,target_warehouse_id,product_id)
                VALUES (?, ?, ?, '耗材',1,0,3,'pending_replenish',?,?)
                """,code+n,n<0?"其他科室":code,code,targetId,productId);
        String no = pickLoose(4);
        delivery.signDelivery(no);
        delivery.signDelivery(no);
        assertThat(id("SELECT fulfilled_qty FROM shortage_replenishment_task WHERE task_no=?",code+"-1")).isZero();
        assertThat(id("SELECT target_dept_id FROM shortage_replenishment_task WHERE task_no=?",code+1)).isEqualTo(deptId);
        assertThat(id("SELECT COUNT(*) FROM audit_log WHERE operation_type='allocate_signed' AND remark LIKE ?","%"+no+"%")).isEqualTo(2);
        assertThat(id("SELECT fulfilled_qty FROM shortage_replenishment_task WHERE task_no=? AND status='closed'",code+0)).isEqualTo(3);
        assertThat(id("SELECT fulfilled_qty FROM shortage_replenishment_task WHERE task_no=? AND status='pending_replenish'",code+1)).isOne();
    }

    @Test void conflictingSignatures() throws Exception {
        String no = pickLoose(4);
        var qty = new java.util.concurrent.atomic.AtomicInteger(1);
        var results = concurrent(() -> delivery.signDelivery(no, Map.of("signedQuantity",qty.incrementAndGet())));
        assertThat(results.stream().filter(Map.class::isInstance).count()).isOne();
        assertThat(events(no,"delivery_sign_in")).isOne();
        assertThat(stock(targetId).intValueExact()).isIn(2,3);
    }

    private long highValueAt(long warehouse) {
        settleOnDepartmentConsumption();
        jdbc.update("UPDATE inventory_batch SET settlement_mode='actual_sale' WHERE batch_id=?",batchId);
        jdbc.update("UPDATE inventory_balance SET warehouse_id=?,available_qty=2 WHERE batch_id=?",warehouse,batchId);
        jdbc.update("UPDATE product SET is_high_value=1,purchase_price=15 WHERE product_id=?",productId);
        jdbc.update("""
                INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,current_location,
                    current_status,risk_level,last_event_time)
                VALUES (?,?,'high_value',?,'验收耗材',?,'signed','normal',NOW())
                ""","U"+code,code,code,sourceName);
        long traceId = id("SELECT trace_code_id FROM udi_trace_code WHERE unique_code=?",code);
        jdbc.update("INSERT INTO inventory_batch_trace_code(batch_id,trace_code_id,receiving_item_id,current_warehouse_id,lifecycle_status) VALUES (?,?,0,?,'signed')",
                batchId,traceId,warehouse);
        return traceId;
    }

    private StockReturnService.ReturnRequest supplierReturn(String type,long instance) {
        long supplier = id("SELECT supplier_id FROM inventory_batch WHERE batch_id=?",batchId);
        return new StockReturnService.ReturnRequest("supplier",targetId,null,supplier,type,"隔离测试",
                List.of(new StockReturnService.Selection(instance,BigDecimal.ONE)),code.substring(3));
    }

    @Autowired com.hospital.spd.supplychain.SupplyChainSupport stockSupport;
    @Autowired SettlementPointService settlementPoint;
    @Autowired org.springframework.transaction.PlatformTransactionManager txManager;

    @Test void boundOrSettledCannotReturn() {
        long unit = highValueAt(targetId);
        jdbc.update("UPDATE warehouse SET warehouse_type='二级库' WHERE warehouse_id=?",targetId);
        financeOperator();
        var request = supplierReturn("trace",unit);
        assertThat(returns.candidates(targetId,"trace",request.supplierId(),"",code)).hasSize(1);
        highValue.bindPatient(Map.of("uniqueCode",code,"patientNo","fixture"));
        assertThat(returns.candidates(targetId,"trace",request.supplierId(),"",code)).isEmpty();
        assertThatThrownBy(()->returns.submit(request)).isInstanceOf(IllegalArgumentException.class);
        // Reproduce a pre-cutover binding that already posted its stock and payable.
        new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(tx -> {
            var event = stockSupport.consumeSpecificBatchEvent(targetId, productId, batchId, BigDecimal.ONE,
                    "high_value_binding_deduct", "high_value_binding", unit, "legacy fixture");
            stockSupport.linkInventoryEventTraceCodes(event.eventId(), List.of(
                    new com.hospital.spd.common.service.InventoryEventCommand.TraceLink(unit, "high_value_unit", BigDecimal.ONE)));
            jdbc.update("UPDATE inventory_batch_trace_code SET lifecycle_status='bound_deducted' WHERE trace_code_id=?",unit);
            jdbc.update("UPDATE udi_trace_code SET current_status='bound_deducted' WHERE trace_code_id=?",unit);
            assertThat(settlementPoint.generateForPatientBinding(unit,batchId,event.eventId())).hasSize(1);
        });
        String bill = jdbc.queryForObject("SELECT settlement_no FROM settlement_bill JOIN settlement_bill_item USING(settlement_id) WHERE trace_code_id=?",String.class,unit);
        var finance = account("finance","finance");
        var reviewer = account("review","finance","approver");
        String path = "/operational-closure/settlements/" + bill + "/confirm";
        assertThat(command(finance, HttpMethod.PUT, path, Map.of(), 400).path("message").asText()).contains("无权审批");
        assertThat(id("SELECT COUNT(*) FROM settlement_bill WHERE settlement_no=? AND status='pending_confirm'", bill)).isOne();
        assertThat(stock(targetId)).isEqualByComparingTo("1");
        command(reviewer, HttpMethod.PUT, path, Map.of(), 0);
        assertThat(id("SELECT COUNT(*) FROM settlement_bill WHERE settlement_no=? AND status='confirmed'", bill)).isOne();
        assertThat(jdbc.queryForList("SELECT operator_id FROM business_approval_vote WHERE document_key=?",Long.class,
                "settlement-reconciliation:settlement-confirm:" + bill)).containsExactly(reviewer.id());
        assertThat(id("SELECT COUNT(*) FROM inventory_batch_trace_code WHERE trace_code_id=? AND lifecycle_status='bound_settled'",unit)).isOne();
        highValue.receiveBillingCallback(Map.of("externalChargeNo",code,"uniqueCode",code,"patientNo","fixture","quantity",1));
        assertThat(stock(targetId)).isEqualByComparingTo("1");
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=?",unit)).isOne();
        // Simulate a stale lifecycle flag. The independent settlement guard must still block return.
        jdbc.update("UPDATE inventory_batch_trace_code SET lifecycle_status='signed' WHERE trace_code_id=?",unit);
        assertThat(returns.candidates(targetId,"trace",request.supplierId(),"",code)).isEmpty();
        assertThatThrownBy(()->returns.submit(request)).hasMessageContaining("结算");
        assertThatThrownBy(()->losses.confirm(new InventoryInstanceLossService.Request(targetId,code,"异常复盘",false,"hospital")))
                .hasMessageContaining("结算");
        assertThatThrownBy(()->highValue.receiveBillingCallback(Map.of("externalChargeNo",code+"-second",
                "uniqueCode",code,"patientNo","fixture","quantity",1))).hasMessageContaining("绑定扣库");
        assertThat(stock(targetId)).isEqualByComparingTo("1");
    }

    @Test void chargeUsesConfiguredDepartmentAndNeverReassignsOnReplay() {
        long unit=highValueAt(targetId);
        jdbc.update("UPDATE inventory_batch_trace_code SET lifecycle_status='patient_bound' WHERE trace_code_id=?",unit);
        jdbc.update("UPDATE udi_trace_code SET patient_no='fixture',current_status='patient_bound' WHERE trace_code_id=?",unit);
        var callback=new java.util.HashMap<String,Object>(Map.of("externalChargeNo",code,"uniqueCode",code,
                "patientNo","fixture","quantity",1,"deptName","科室","operationNo",code,
                "actualDept","实际","orderingDept","开单","patientDept","所属"));
        jdbc.update("UPDATE charge_cost_rule SET basis='executing' WHERE scenario='surgery'");
        try {
            assertThatThrownBy(()->highValue.receiveBillingCallback(callback)).hasMessageContaining("科室");
            assertThat(stock(targetId)).isEqualByComparingTo("2");
            callback.put("executingDept","执行");
            highValue.receiveBillingCallback(callback);
        } finally {
            jdbc.update("UPDATE charge_cost_rule SET basis='actual' WHERE scenario='surgery'");
        }
        assertThat(highValue.receiveBillingCallback(callback)).containsEntry("idempotent",true);
        callback.put("orderingDept","另一科室");
        assertThatThrownBy(()->highValue.receiveBillingCallback(callback)).hasMessageContaining("不一致");
        assertThat(id("SELECT COUNT(*) FROM high_value_charge WHERE trace_code_id=? AND deduction_warehouse_id=? AND cost_dept='执行' AND patient_dept='所属' AND actual_dept='实际' AND ordering_dept='开单'",unit,targetId)).isOne();
        assertThat(stock(targetId)).isEqualByComparingTo("1");
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=?",unit)).isOne();
    }

    @Test void legacyBindingDeductsOnReceipt() {
        long unit = highValueAt(targetId);
        jdbc.update("UPDATE inventory_batch_trace_code SET lifecycle_status='patient_bound' WHERE trace_code_id=?",unit);
        jdbc.update("UPDATE udi_trace_code SET patient_no='fixture',current_status='patient_bound' WHERE trace_code_id=?",unit);
        var callback = Map.<String,Object>of("externalChargeNo",code,"uniqueCode",code,"patientNo","fixture","quantity",1,"deptName","科室");
        highValue.receiveBillingCallback(callback);
        highValue.receiveBillingCallback(callback);
        assertThat(stock(targetId)).isEqualByComparingTo("1");
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=?",unit)).isOne();
    }

    @Test void bindingAndReturnExcludeEachOther() throws Exception {
        long unit = highValueAt(targetId);
        jdbc.update("UPDATE warehouse SET warehouse_type='二级库' WHERE warehouse_id=?",targetId);
        var request = supplierReturn("trace",unit);
        var first = new java.util.concurrent.atomic.AtomicBoolean(true);
        var outcomes = concurrent(()->{
            financeOperator();
            try {
                return first.getAndSet(false) ? highValue.bindPatient(Map.of("uniqueCode",code,"patientNo","fixture"))
                        : returns.handoff(returns.submit(request).get("returnNo").toString(),List.of(new StockReturnService.Scan(code,BigDecimal.ONE)));
            } finally { clearOperator(); }
        });
        assertThat(outcomes.stream().filter(Map.class::isInstance).count()).isOne();
        assertThat(outcomes.stream().filter(IllegalArgumentException.class::isInstance).count()).isOne();
        boolean patientBound = id("SELECT COUNT(*) FROM udi_trace_patient_binding WHERE trace_code_id=?",unit)==1;
        assertThat(stock(targetId)).isEqualByComparingTo(patientBound ? "2" : "1");
        assertThat(id("SELECT COUNT(*) FROM inventory_event_trace_code WHERE trace_code_id=?",unit))
                .isEqualTo(patientBound ? 0L : 1L);
    }

    @Test void captureExceptionCanBeCompletedWithoutDeduction() {
        long traceId=highValueAt(targetId);
        var user=account("capture","admin");
        String path="/operational-closure/high-value/captures";
        String key=code.substring(3);
        for(int version=0;version<3;version++) {
            var body=Map.of("requestKey",key,"version",version,"uniqueCode",version==1?"wrong":code,
                    "patientNo",version==0?"":"fixture","submit",version>0);
            var response=command(user,HttpMethod.POST,path,body,0).path("data");
            assertThat(response.path("state").asText()).isEqualTo(List.of("draft","exception","bound").get(version));
            assertThat(command(user,HttpMethod.GET,path,Map.of(),0).path("data").size()).isEqualTo(version==2?0:1);
        }
        assertThat(id("SELECT trace_code_id FROM charge_capture WHERE request_key=?",key)).isEqualTo(traceId);
        assertThat(stock(targetId)).isEqualByComparingTo("2");
    }

    @Test void lowValueBindingRestoresOriginalBatchOnlyOnce() {
        settleOnDepartmentConsumption();
        jdbc.update("UPDATE inventory_batch SET ownership_type='consignment',settlement_mode='department_receipt' WHERE batch_id=?",batchId);
        jdbc.update("UPDATE product SET is_chargeable=1,is_high_value=0 WHERE product_id=?",productId);
        delivery.signDelivery(pickLoose(4));
        var issue=consumption.createConsumption(Map.of("deptName","配送验收科室","warehouseName",code+"-B",
                "productCode",code,"quantity",BigDecimal.valueOf(2)));
        String no=issue.get("consumptionNo").toString();
        jdbc.update("UPDATE sys_dept SET dept_name=? WHERE dept_id=?",code,deptId);
        jdbc.update("""
                INSERT INTO his_charge_detail(external_charge_no,dept_name,patient_no,product_code,product_name,quantity,charge_time)
                VALUES (?,?,'fixture',?,'低值',2,NOW())
                """,code,code,code);
        var user=account("low","admin");
        var body=Map.of("externalChargeNo",code,"consumptionNo",no);
        String path="/operational-closure/high-value/low-value-refunds/";
        command(user,HttpMethod.POST,path+"refund",body,400);
        command(user,HttpMethod.POST,path+"check",body,0);
        command(user,HttpMethod.POST,path+"bind",body,0);
        assertThatThrownBy(()->consumption.reverseConsumption(no)).hasMessageContaining("绑定");
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        for(int i=0;i<2;i++) command(user,HttpMethod.POST,path+"refund",body,0);
        assertThat(stock(targetId)).isEqualByComparingTo("4");
        assertThat(id("SELECT SUM(quantity) FROM settlement_bill_item WHERE batch_id=?",batchId)).isEqualTo(4);
    }

    @Test void batchTestRefundRejectsDuplicatesRollsBackInvalidLineAndReplays() {
        highValueAt(targetId);
        String no=highValue.receiveBillingCallback(Map.of("sourceSystem","HIS","externalChargeNo",code,
                "uniqueCode",code,"deptName","配送验收科室","patientNo","fixture","quantity",1,"amount",17)).get("chargeNo").toString();
        String secondCode=code+"B";
        jdbc.update("""
                INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,current_location,
                    current_status,risk_level,last_event_time)
                VALUES (?,?,'high_value',?,'验收耗材',?,'signed','normal',NOW())
                ""","U"+secondCode,secondCode,code,sourceName);
        long secondTrace=id("SELECT trace_code_id FROM udi_trace_code WHERE unique_code=?",secondCode);
        jdbc.update("INSERT INTO inventory_batch_trace_code(batch_id,trace_code_id,receiving_item_id,current_warehouse_id,lifecycle_status) VALUES (?,?,0,?,'signed')",
                batchId,secondTrace,targetId);
        String second=highValue.receiveBillingCallback(Map.of("sourceSystem","HIS","externalChargeNo",secondCode,
                "uniqueCode",secondCode,"deptName","配送验收科室","patientNo","fixture","quantity",1,"amount",17)).get("chargeNo").toString();
        var user=account("batch","admin");
        String path="/operational-closure/high-value/refund-test/batch";
        command(user,HttpMethod.POST,path,Map.of("chargeNos",List.of(no,no)),400);
        command(user,HttpMethod.POST,path,Map.of("chargeNos",List.of(no,"zz-missing")),400);
        assertThat(stock(targetId)).isZero();
        for(int i=0;i<2;i++) {
            var result=command(user,HttpMethod.POST,path,Map.of("chargeNos",List.of(second,no)),0).path("data");
            assertThat(result.path("restored").asInt()).isEqualTo(2-2*i);
            assertThat(result.path("replayed").asInt()).isEqualTo(2*i);
            assertThat(stock(targetId)).isEqualByComparingTo("2");
        }
    }

    @Test void refundButtonRestoresExactStockOnce() {
        long unit = highValueAt(targetId);
        var charge = highValue.receiveBillingCallback(Map.of("sourceSystem","HIS","externalChargeNo",code,
                "uniqueCode",code,"deptName","配送验收科室","patientNo","fixture","quantity",1,"amount",17));
        var operator = account("refund","admin");
        String list = "/operational-closure/lists/high-value?productCode="+code;
        var first = command(operator,HttpMethod.GET,list,Map.of(),0).path("data").path("rows").get(0);
        assertThat(first.path("refundTestEnabled").asBoolean()).isTrue();
        assertThat(first.path("bizNo").asText()).isEqualTo(charge.get("chargeNo"));
        var request=Map.of("chargeNo",first.path("bizNo").asText());
        String path="/operational-closure/high-value/refund-test";
        assertThat(stock(targetId)).isEqualByComparingTo("1");
        for (boolean replay : List.of(false,true)) {
            var result = command(operator,HttpMethod.POST,path,request,0).path("data");
            assertThat(result.path("idempotent").asBoolean()).isEqualTo(replay);
            assertThat(stock(targetId)).isEqualByComparingTo("2");
        }
        assertThat(id("SELECT COUNT(*) FROM inventory_batch_trace_code WHERE trace_code_id=? AND lifecycle_status='signed'",unit)).isOne();
        var after=command(operator,HttpMethod.GET,list,Map.of(),0).path("data").path("rows").get(0);
        assertThat(after.path("refundTestEnabled").asBoolean()).isFalse();
        assertThat(after.path("status").asText()).isEqualTo("refunded");
    }

    @Test void hisRefundOnce() {
        highValueAt(targetId);
        highValue.receiveBillingCallback(Map.of("sourceSystem","HIS","externalChargeNo",code,"uniqueCode",code,"deptName","配送验收科室",
                "patientNo","fixture","quantity",1,"amount",17));
        assertThat(stock(targetId)).isEqualByComparingTo("1");
        highValue.refund(code,code);
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE batch_id=? AND source_biz_type='his_refund' AND amount<0",batchId)).isOne();
        assertThat(id("SELECT COALESCE(SUM(payable),0) FROM invoice_campus_payable WHERE settlement_id IN (SELECT settlement_id FROM settlement_bill_item WHERE batch_id=?)",batchId)).isZero();
        assertThat(highValue.refund(code,code)).containsEntry("idempotent",true);
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThatThrownBy(()->highValue.refund(code,code+"X")).isInstanceOf(IllegalArgumentException.class);
        assertThat(id("SELECT COUNT(*) FROM inventory_event WHERE batch_id=? AND event_type='his_refund_in'",batchId)).isOne();
    }

    @Test void bindAndBillOnce() throws Exception {
        long unit = highValueAt(targetId);
        var input = Map.<String,Object>of("uniqueCode",code,"patientNo","fixture");
        var results = concurrent(()->highValue.bindPatient(input));
        assertThat(results).allSatisfy(result -> assertThat(result).isInstanceOf(Map.class));
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(id("SELECT COUNT(*) FROM inventory_event_trace_code WHERE trace_code_id=?",unit)).isZero();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=?",unit)).isZero();
        assertThat(id("SELECT COUNT(*) FROM high_value_charge WHERE trace_code_id=?",unit)).isZero();
        assertThatThrownBy(()->highValue.receiveBillingCallback(Map.of("externalChargeNo",code,"uniqueCode",code,
                "patientNo","wrong","quantity",1))).hasMessageContaining("不一致");
        var callback = Map.<String,Object>of("externalChargeNo",code,"uniqueCode",code,"patientNo","fixture","quantity",1,"amount",17);
        highValue.receiveBillingCallback(callback);
        assertThat(highValue.receiveBillingCallback(callback)).containsEntry("idempotent",true);
        assertThat(stock(targetId)).isEqualByComparingTo("1");
        assertThat(id("SELECT SUM(amount) FROM settlement_bill_item WHERE trace_code_id=?",unit)).isEqualTo(10);
        assertThat(id("SELECT COUNT(*) FROM inventory_event_trace_code WHERE trace_code_id=?",unit)).isOne();
        assertThat(id("SELECT COUNT(*) FROM udi_trace_patient_binding WHERE trace_code_id=?",unit)).isOne();
    }

    @Test void bindTertiaryUdi() {
        long third = warehouse(code+"-3","三级库",deptId);
        long unit = highValueAt(third);
        highValue.bindPatient(Map.of("udiCode","U"+code,"patientNo","fixture"));
        assertThat(stock(third)).isEqualByComparingTo("2");
        assertThat(stock(targetId)).isZero();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=?",unit)).isZero();
        assertThatThrownBy(()->highValue.bindPatient(Map.of("uniqueCode",code,"patientNo","another")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void missingSupplierRollsBackBilling() {
        long unit = highValueAt(targetId);
        jdbc.update("UPDATE inventory_batch SET supplier_id=NULL WHERE batch_id=?",batchId);
        assertThat(highValue.bindPatient(Map.of("uniqueCode",code,"patientNo","fixture")))
                .containsEntry("status","patient_bound");
        assertThatThrownBy(()->highValue.receiveBillingCallback(Map.of("externalChargeNo",code,"uniqueCode",code,
                "patientNo","fixture","quantity",1))).hasMessageContaining("供应商");
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(id("SELECT COUNT(*) FROM udi_trace_patient_binding WHERE trace_code_id=?",unit)).isOne();
        assertThat(id("SELECT COUNT(*) FROM high_value_charge WHERE trace_code_id=?",unit)).isZero();
        assertThat(id("SELECT COUNT(*) FROM inventory_event_trace_code WHERE trace_code_id=?",unit)).isZero();
    }

    @org.springframework.beans.factory.annotation.Autowired InventoryService counts;

    @Test void consumeScannedPackageDuringCount() {
        settleOnDepartmentConsumption();
        var labels=packages();
        String deliveryNo=delivery.confirmPicking(Map.of("requisitionNo",requisitionNo,"itemId",itemId,
                "warehouseName",sourceName,"labelNos",labels)).get("deliveryNo").toString();
        delivery.signDelivery(deliveryNo);
        financeOperator();
        jdbc.update("UPDATE product SET is_quota_managed=1,is_high_value=0 WHERE product_id=?",productId);
        String sheet=counts.createStocktakingSheet(new com.hospital.spd.supplychain.StocktakingSheetRequest(
                targetId,null,List.of("quotaPackage"),false,code,false)).get("stocktakingNo").toString();
        for (var label:labels) counts.scanStocktaking(sheet,label,1);
        trace.consumeByLabelId(id("SELECT label_id FROM quota_package_label WHERE label_no=?",labels.get(0)));
        assertThat(id("""
                SELECT COUNT(*) FROM inventory_stocktaking s JOIN inventory_stocktaking_item i USING(stocktaking_id)
                JOIN stocktaking_consumption c USING(item_id) WHERE s.stocktaking_no=? AND i.system_qty=2
                  AND i.actual_qty=2 AND i.diff_qty=0 AND c.quantity=2
                """,sheet)).isOne();
        assertThat(stock(targetId)).isEqualByComparingTo("2");
    }

    @Test void partialUnpackedReturnPreservesPaidStockAndNeverReactivatesPackage() {
        settleOnDepartmentConsumption();
        jdbc.update("UPDATE inventory_batch SET ownership_type='consignment' WHERE batch_id=?",batchId);
        long third=warehouse(code+"-3","三级库",deptId);
        var labels=packages();
        var deliveryNo=delivery.confirmPicking(Map.of("requisitionNo",requisitionNo,"itemId",itemId,
                "warehouseName",sourceName,"labelNos",labels)).get("deliveryNo").toString();
        delivery.signDelivery(deliveryNo);
        long label=id("SELECT label_id FROM quota_package_label WHERE label_no=?",labels.get(0));
        jdbc.update("UPDATE warehouse SET warehouse_type='二级库' WHERE warehouse_id=?",targetId);
        financeOperator();
        String no=trace.consumeByLabelId(label).get("consumptionNo").toString();
        long line=id("SELECT item_id FROM department_consumption_item JOIN department_consumption USING(consumption_id) WHERE consumption_no=?",no);
        long original=id("SELECT item_id FROM settlement_bill_item WHERE source_biz_type='department_consumption_item' AND source_biz_id=?",line);
        jdbc.update("UPDATE settlement_bill SET status='confirmed' WHERE settlement_id=(SELECT settlement_id FROM settlement_bill_item WHERE item_id=?)",original);
        String key=code.substring(3);
        var operator=account("tertiary","admin");
        String path="/operational-closure/consumptions/"+no+"/reverse-tertiary-loose";
        var body=Map.of("itemId",line,"quantity",1,"requestKey",key);
        for(boolean replay:List.of(false,true)) {
            var response=command(operator,HttpMethod.PUT,path,body,0).path("data");
            assertThat(response.path("idempotent").booleanValue()).isEqualTo(replay);
        }
        command(operator,HttpMethod.PUT,path,Map.of("itemId",line,"quantity",2,"requestKey",key),400);
        assertThatThrownBy(()->consumption.reverseConsumption(no)).hasMessageContaining("退回");
        assertThatThrownBy(()->consumption.returnLoose(no,line,BigDecimal.TEN,returnKeyForTest())).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(third)).isEqualByComparingTo("1");
        assertThat(stock(targetId)).isEqualByComparingTo("3");
        assertThat(id("SELECT returnable_qty FROM tertiary_loose_return_status WHERE item_id=?",line)).isOne();
        assertThat(id("SELECT quantity FROM department_consumption_item_net WHERE item_id=?",line)).isOne();
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE label_id=? AND status='consumed'",label)).isOne();
        assertThat(id("SELECT COUNT(*) FROM inventory_event_trace_code et JOIN inventory_event e USING(event_id) WHERE e.source_biz_type='tertiary_loose_return' AND e.batch_id=?",batchId)).isEqualTo(2);
        consumption.returnLoose(no,line,BigDecimal.ONE,returnKeyForTest());
        assertThat(id("SELECT COUNT(*) FROM department_consumption_item_net WHERE item_id=?",line)).isZero();
        assertThat(stock(third)).isZero();
        assertThat(id("SELECT SUM(qty) FROM loose_settled_delta WHERE batch_id=? AND warehouse_id=?",batchId,targetId)).isEqualTo(2);
        assertThat(id("SELECT quantity FROM settlement_bill_item WHERE item_id=?",original)).isEqualTo(2);
        long balance=id("SELECT balance_id FROM inventory_balance WHERE warehouse_id=? AND batch_id=?",targetId,batchId);
        for (int count=1;count<=2;count++) {
            var order=returns.submit(new StockReturnService.ReturnRequest("department",targetId,sourceId,null,"batch",
                    "退回已拆包散货",List.of(new StockReturnService.Selection(balance,BigDecimal.ONE)),returnKeyForTest()));
            String ret=order.get("returnNo").toString();
            returns.confirmWarehouseReturn(ret);
            returns.confirmWarehouseReturn(ret);
            assertThat(id("SELECT SUM(quantity) FROM department_return_credit_line WHERE original_item_id=?",original)).isEqualTo(count);
            assertThat(id("SELECT SUM(qty) FROM loose_settled_delta WHERE batch_id=? AND warehouse_id=?",batchId,targetId)).isEqualTo(2-count);
        }
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(id("SELECT SUM(amount) FROM settlement_bill_item WHERE batch_id=?",batchId)).isZero();
    }

    private String returnKeyForTest() { return UUID.randomUUID().toString().replace("-",""); }

    @Test void packageToLooseOnce() throws Exception {
        settleOnDepartmentConsumption();
        long third = warehouse(code+"-3","三级库",deptId);
        var labels = packages();
        String no = delivery.confirmPicking(Map.of("requisitionNo",requisitionNo,"itemId",itemId,
                "warehouseName",sourceName,"labelNos",labels)).get("deliveryNo").toString();
        delivery.signDelivery(no);
        long label = id("SELECT label_id FROM quota_package_label WHERE label_no=?",labels.get(0));
        jdbc.update("UPDATE warehouse SET warehouse_type='二级库' WHERE warehouse_id=?",targetId);
        financeOperator();
        var request = supplierReturn("package",label);
        assertThat(returns.candidates(targetId,"package",request.supplierId(),"",labels.get(0))).hasSize(1);
        var consumed = trace.consumeByLabelId(label);
        assertThat(returns.candidates(targetId,"package",request.supplierId(),"",labels.get(0))).isEmpty();
        assertThatThrownBy(()->returns.submit(request)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->trace.consumeByLabelId(label)).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(stock(third)).isEqualByComparingTo("2");
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE label_id=? AND status IN ('available','signed')",label)).isZero();
        String consumptionNo = consumed.get("consumptionNo").toString();
        jdbc.update("UPDATE inventory_balance SET available_qty=1 WHERE warehouse_id=? AND batch_id=?",third,batchId);
        assertThatThrownBy(()->consumption.reverseConsumption(consumptionNo)).isInstanceOf(IllegalArgumentException.class);
        assertThat(id("SELECT COUNT(*) FROM consumption_red_flush WHERE source_consumption_no=?",consumptionNo)).isZero();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=?",productId)).isOne();
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        jdbc.update("UPDATE inventory_balance SET available_qty=2 WHERE warehouse_id=? AND batch_id=?",third,batchId);
        var reversals = concurrent(()->consumption.reverseConsumption(consumptionNo));
        assertThat(reversals.stream().filter(Map.class::isInstance).count()).isOne();
        assertThat(id("SELECT COUNT(*) FROM consumption_red_flush WHERE source_consumption_no=?",consumptionNo)).isOne();
        assertThat(stock(third)).isZero();
        assertThat(stock(targetId)).isEqualByComparingTo("4");
    }

    @Test void settledHighValueLoss() {
        settleOnDepartmentConsumption();
        financeOperator();
        jdbc.update("UPDATE product SET is_high_value=1 WHERE product_id=?",productId);
        jdbc.update("""
                INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,current_location,
                    current_status,risk_level,last_event_time)
                VALUES (?,?,'high_value',?,'验收耗材',?,'in_stock','normal',NOW())
                """,code,code,code,sourceName);
        long traceId = id("SELECT trace_code_id FROM udi_trace_code WHERE unique_code=?",code);
        jdbc.update("INSERT INTO inventory_batch_trace_code(batch_id,trace_code_id,receiving_item_id,current_warehouse_id,lifecycle_status) VALUES (?,?,0,?,'in_stock')",
                batchId,traceId,sourceId);
        jdbc.update("""
                INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status)
                SELECT ?,supplier_id,'2026-01','actual_sale',10,'confirmed' FROM inventory_batch WHERE batch_id=?
                """,code,batchId);
        long bill = id("SELECT settlement_id FROM settlement_bill WHERE settlement_no=?",code);
        jdbc.update("""
                INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,trace_code_id,quantity,unit_price,amount,goods_type)
                VALUES (?,'high_value_charge',?,?,?,?,1,10,10,'high_value')
                """,bill,traceId,productId,batchId,traceId);
        losses.confirm(new InventoryInstanceLossService.Request(sourceId,code,"已结算盘亏",false,"department"));
        assertThat(stock(sourceId)).isEqualByComparingTo("9");
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=?",traceId)).isOne();
        assertThat(id("SELECT COUNT(*) FROM inventory_event_trace_code WHERE trace_code_id=?",traceId)).isOne();
    }

    @Test void supplierLossDoesNotCreatePayable() {
        highValueAt(targetId);
        financeOperator();
        var result=losses.confirm(new InventoryInstanceLossService.Request(targetId,code,"供方责任",false,"supplier"));
        assertThat((List<?>)result.get("settlements")).isEmpty();
        assertThat(stock(targetId)).isEqualByComparingTo("1");
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=?",productId)).isZero();
    }

    @Test void signedPackageLoss() {
        settleOnDepartmentConsumption();
        var labels = packages();
        var no = delivery.confirmPicking(Map.of("requisitionNo",requisitionNo,"itemId",itemId,
                "warehouseName",sourceName,"labelNos",labels)).get("deliveryNo").toString();
        delivery.signDelivery(no);
        financeOperator();
        var request = new InventoryInstanceLossService.Request(targetId,labels.get(0),"盘亏验收",true,"hospital");
        losses.confirm(request);
        assertThatThrownBy(()->losses.confirm(request)).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=? AND source_biz_type='inventory_instance_loss'",productId)).isOne();
        losses.confirm(new InventoryInstanceLossService.Request(targetId,labels.get(1),"供方责任",true,"supplier"));
        assertThat(stock(targetId)).isZero();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=?",productId)).isOne();
    }

    @Test void expiredConsignmentReturnsOnceWithoutPayableOrCredit() {
        settleOnDepartmentConsumption();
        financeOperator();
        jdbc.update("UPDATE inventory_batch SET ownership_type='consignment',expire_date=CURRENT_DATE-INTERVAL 1 DAY WHERE batch_id=?",batchId);
        long supplier=id("SELECT supplier_id FROM inventory_batch WHERE batch_id=?",batchId);
        long balance=id("SELECT balance_id FROM inventory_balance WHERE batch_id=?",batchId);
        assertThat(returns.candidates(sourceId,"batch",supplier,"",code)).hasSize(1);
        var request=new StockReturnService.ReturnRequest("supplier",sourceId,null,supplier,"batch","过期退货",
                List.of(new StockReturnService.Selection(balance,BigDecimal.TEN)),code.substring(3));
        var result=returns.submit(request);
        assertThat(result).containsEntry("status","pending_handoff");
        scanSupplierReturn(result.get("returnNo").toString(),BigDecimal.TEN);
        assertThat(returns.submit(request)).containsEntry("returnNo",result.get("returnNo"));
        assertThat(stock(sourceId)).isZero();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE batch_id=?",batchId)).isZero();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill WHERE supplier_id=?",supplier)).isZero();
    }

    void scanSupplierReturn(String no,BigDecimal qty) {
        String batch=jdbc.queryForObject("SELECT system_batch_no FROM inventory_batch WHERE batch_id=?",String.class,batchId);
        assertThatThrownBy(()->returns.handoff(no,List.of(new StockReturnService.Scan("wrong",qty))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(id("SELECT SUM(available_qty+locked_qty) FROM inventory_balance WHERE warehouse_id=? AND batch_id=?",sourceId,batchId)).isEqualTo(10);
        var scans=List.of(new StockReturnService.Scan(batch,qty));
        assertThat(returns.handoff(no,scans)).containsEntry("status","confirmed");
        assertThat(returns.handoff(no,scans)).containsEntry("status","confirmed");
    }

    @Test void splitCreditPreservesCentAndRejectsCancellationAfterApproval() {
        settleOnDepartmentConsumption();
        financeOperator();
        long supplier=id("SELECT supplier_id FROM inventory_batch WHERE batch_id=?",batchId);
        long balance=id("SELECT balance_id FROM inventory_balance WHERE batch_id=?",batchId);
        String scan=jdbc.queryForObject("SELECT system_batch_no FROM inventory_batch WHERE batch_id=?",String.class,batchId);
        jdbc.update("INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status) VALUES (?,?,'2025-11','purchase_in',0.01,'confirmed')",code,supplier);
        long bill=id("SELECT settlement_id FROM settlement_bill WHERE settlement_no=?",code);
        jdbc.update("""
                INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,quantity,unit_price,amount,goods_type)
                VALUES (?,'receiving_order_item',?,?,?,2,0.005000,0.01,'loose')
                """,bill,batchId,productId,batchId);
        returns.setPeriod("2026-01",true);
        for(int i=0;i<2;i++) {
            String no=returns.submit(new StockReturnService.ReturnRequest("supplier",sourceId,null,supplier,"batch","分批退货",
                    List.of(new StockReturnService.Selection(balance,BigDecimal.ONE)),code.substring(4)+i)).get("returnNo").toString();
            returns.approveCredit(no,"2026-01",code+i);
            assertThatThrownBy(()->returns.cancelWarehouseReturn(no)).isInstanceOf(IllegalArgumentException.class);
            returns.handoff(no,List.of(new StockReturnService.Scan(scan,BigDecimal.ONE)));
        }
        assertThat(stock(sourceId)).isEqualByComparingTo("8");
        assertThat(jdbc.queryForObject("SELECT SUM(amount) FROM settlement_bill_item WHERE batch_id=?",BigDecimal.class,batchId)).isEqualByComparingTo("0");
    }

    @Test void cancelBeforeHandoffReleasesOriginalTrace() {
        financeOperator();
        long unit=highValueAt(targetId);
        jdbc.update("UPDATE warehouse SET warehouse_type='二级库' WHERE warehouse_id=?",targetId);
        String no=returns.submit(supplierReturn("trace",unit)).get("returnNo").toString();
        returns.cancelWarehouseReturn(no);
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(id("SELECT COUNT(*) FROM inventory_batch_trace_code WHERE trace_code_id=? AND lifecycle_status='signed'",unit)).isOne();
        assertThatThrownBy(()->returns.handoff(no,List.of(new StockReturnService.Scan(code,BigDecimal.ONE))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void financeCredit() {
        settleOnDepartmentConsumption();
        financeOperator();
        long supplier = id("SELECT supplier_id FROM inventory_batch WHERE batch_id=?",batchId);
        jdbc.update("INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status) VALUES (?,?,'2025-11','purchase_in',100,'confirmed')",code,supplier);
        long bill = id("SELECT settlement_id FROM settlement_bill WHERE settlement_no=?",code);
        jdbc.update("""
                INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,quantity,unit_price,amount,goods_type)
                VALUES (?,'receiving_order_item',?,?,?,10,10,100,'loose')
                """,bill,batchId,productId,batchId);
        long balance = id("SELECT balance_id FROM inventory_balance WHERE batch_id=?",batchId);
        var result = returns.submit(new StockReturnService.ReturnRequest("supplier",sourceId,null,supplier,"batch","测试",
                List.of(new StockReturnService.Selection(balance,BigDecimal.ONE)),code.substring(3)));
        assertThat(result.get("status")).isEqualTo("pending_finance");
        String no = result.get("returnNo").toString();
        returns.setPeriod("2026-01",false);
        assertThatThrownBy(()->returns.approveCredit(no,"2026-01",code)).hasMessageContaining("未开放");
        returns.setPeriod("2026-01",true);
        var credit = returns.approveCredit(no,"2026-01",code);
        assertThat(returns.approveCredit(no,"2026-01",code)).isEqualTo(credit);
        scanSupplierReturn(no,BigDecimal.ONE);
        assertThat(stock(sourceId)).isEqualByComparingTo("9");
        assertThat(id("SELECT SUM(total_amount) FROM settlement_bill WHERE supplier_id=?",supplier)).isEqualTo(90);
        assertThatThrownBy(() -> jdbc.update("UPDATE settlement_bill_item SET quantity=-1,amount=-10 WHERE settlement_id=?",bill))
                .hasStackTraceContaining("ck_settlement_item_values_v179");
        assertThatThrownBy(()->returns.approveCredit(no,"2026-01",code+"-changed")).hasMessageContaining("回执或期间不一致");
    }

    @Test void concurrentAndRepeatedSigningReceivesOnlyOnceIntoSavedWarehouse() throws Exception {
        String no = pickLoose(4);
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        List<Object> results = concurrent(() -> delivery.signDelivery(no));
        assertThat(results).allSatisfy(result -> assertThat(result).isInstanceOf(Map.class));
        delivery.signDelivery(no);
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        assertThat(stock(targetId)).isEqualByComparingTo("4");
        assertThat(stock(otherTargetId)).isZero();
        assertThat(events(no, "delivery_sign_in")).isEqualTo(1);
    }

    @Test void crossCampusSourceCannotDeductInventory() {
        jdbc.update("INSERT INTO campus (campus_code, campus_name) VALUES (?, ?)", requisitionNo, requisitionNo);
        jdbc.update("UPDATE warehouse SET campus_name=? WHERE warehouse_id=?", requisitionNo, sourceId);
        assertThatThrownBy(() -> pickLoose(4)).hasMessageContaining("同属启用院区");
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM spd_delivery_order WHERE requisition_no=?",
                Long.class, requisitionNo)).isZero();
    }

    @Test void crossCampusGrantPinsWarehouseAndIsRecheckedAtSigning() {
        jdbc.update("INSERT INTO campus (campus_code, campus_name) VALUES (?, ?)", code, code);
        jdbc.update("UPDATE warehouse SET campus_name=? WHERE warehouse_id=?", code, sourceId);
        long campus = id("SELECT campus_id FROM campus WHERE campus_code=?", code);
        long dest = id("SELECT campus_id FROM campus WHERE campus_name='验收院区'");
        LocalDate today = jdbc.queryForObject("SELECT CURRENT_DATE", LocalDate.class);
        var grant = new CampusSupplyGrantRequest(sourceId, campus, dest, "warehouse", deptId,
                targetId, today, today, code);
        long grantId = grants.create(grant);
        assertThatThrownBy(() -> grants.create(grant)).hasMessageContaining("已有授权");
        assertThatThrownBy(() -> RequisitionRoute.resolveSource(jdbc, otherTargetId, sourceId))
                .hasMessageContaining("授权");
        String no = pickLoose(4);
        grants.revoke(grantId);
        assertThatThrownBy(() -> delivery.signDelivery(no)).hasMessageContaining("授权");
        assertThat(status(no)).isEqualTo("picked");
        assertThat(stock(targetId)).isZero();
        grants.create(new CampusSupplyGrantRequest(sourceId, campus, dest, "department",
                deptId, null, today, today, code));
        delivery.signDelivery(no);
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        assertThat(stock(targetId)).isEqualByComparingTo("4");
        assertThat(stock(otherTargetId)).isZero();
    }

    @Test void campusGrantDoesNotApplyBeforeStartAfterExpiryOrAcrossSourceReassignment() {
        jdbc.update("INSERT INTO campus (campus_code, campus_name) VALUES (?, ?)", code, code);
        jdbc.update("UPDATE warehouse SET campus_name=? WHERE warehouse_id=?", code, sourceId);
        long campus = id("SELECT campus_id FROM campus WHERE campus_code=?", code);
        long dest = id("SELECT campus_id FROM campus WHERE campus_name='验收院区'");
        LocalDate today = jdbc.queryForObject("SELECT CURRENT_DATE", LocalDate.class);
        long grantId = grants.create(new CampusSupplyGrantRequest(sourceId, campus, dest, "campus",
                null, null, today.plusDays(1), today.plusDays(5), code));
        assertThatThrownBy(() -> RequisitionRoute.resolveSource(jdbc, targetId, sourceId)).hasMessageContaining("授权");
        jdbc.update("UPDATE campus_supply_grant SET valid_from=?, valid_until=? WHERE grant_id=?",
                today.minusDays(2), today.minusDays(1), grantId);
        assertThatThrownBy(() -> RequisitionRoute.resolveSource(jdbc, targetId, sourceId)).hasMessageContaining("授权");
        grants.create(new CampusSupplyGrantRequest(sourceId, campus, dest, "campus", null, null, today, today, code));
        assertThat(RequisitionRoute.resolveSource(jdbc, targetId, sourceId)).isEqualTo(sourceId);
        jdbc.update("UPDATE warehouse SET campus_name='主院区' WHERE warehouse_id=?", sourceId);
        assertThatThrownBy(() -> RequisitionRoute.resolveSource(jdbc, targetId, sourceId)).hasMessageContaining("授权");
    }

    @Test void changedDepartmentCampusStopsSigningAndKeepsDelivery() {
        String no = pickLoose(4);
        jdbc.update("UPDATE sys_dept SET campus_name=NULL WHERE dept_id=?", deptId);
        assertThatThrownBy(() -> delivery.signDelivery(no)).hasMessageContaining("同属启用院区");
        assertThat(stock(targetId)).isZero();
        assertThat(status(no)).isEqualTo("picked");
    }

    @Test void sourceDepletedByPickingCanStillBeSigned() {
        jdbc.update("UPDATE inventory_balance SET available_qty = 4 WHERE batch_id = ?", batchId);
        String no = pickLoose(4);
        assertThat(stock(sourceId)).isZero();
        delivery.signDelivery(no);
        assertThat(stock(sourceId)).isZero();
        assertThat(stock(targetId)).isEqualByComparingTo("4");
    }

    @Test void signedLooseDeliveryCarriesRequisitionTypeIntoConsumptionAndSettlement() {
        jdbc.update("UPDATE department_requisition SET requisition_type = 'urgent' WHERE requisition_id = ?", requisitionId);
        settleOnDepartmentConsumption();
        String no = pickLoose(4);
        long deliveryId = id("SELECT delivery_id FROM spd_delivery_order WHERE delivery_no = ?", no);
        assertThat(mobileDeliveries.detail(deliveryId, deptId, targetId, false).task().requisitionType()).isEqualTo("urgent");
        delivery.signDelivery(no);
        assertThat(jdbc.queryForObject("SELECT requisition_type FROM spd_delivery_order WHERE delivery_no = ?", String.class, no))
                .isEqualTo("urgent");
        var result = consumption.createConsumption(Map.of("deptName", "配送验收科室", "warehouseName", code + "-B",
                "productCode", code, "quantity", BigDecimal.ONE));
        String consumptionNo = String.valueOf(result.get("consumptionNo"));
        assertThat(jdbc.queryForObject("""
                SELECT i.requisition_type FROM department_consumption_item i
                JOIN department_consumption dc ON dc.consumption_id = i.consumption_id
                WHERE dc.consumption_no = ?
                """, String.class, consumptionNo)).isEqualTo("urgent");
        assertThat(jdbc.queryForObject("""
                SELECT si.requisition_type FROM settlement_bill_item si
                JOIN department_consumption_item i ON i.item_id = si.source_biz_id
                JOIN department_consumption dc ON dc.consumption_id = i.consumption_id
                WHERE si.source_biz_type = 'department_consumption_item' AND dc.consumption_no = ?
                """, String.class, consumptionNo)).isEqualTo("urgent");
        assertThat((List<?>) readModel.list("consumption", Map.of()).get("rows"))
                .anyMatch(row -> row instanceof Map<?, ?> map && consumptionNo.equals(map.get("bizNo"))
                        && "urgent".equals(map.get("requisitionType")));
        assertThat((List<?>) readModel.list("settlement", Map.of("productKeyword", code)).get("rows"))
                .anyMatch(row -> row instanceof Map<?, ?> map && "urgent".equals(map.get("requisitionType")));

        signAdditionalLooseReceipt(requisitionNo + "-MIXED");
        assertThat(consumeLooseAndReadType(1)).isNull();
        assertThat(consumeLooseAndReadType(3)).isNull();
        assertThat(stock(targetId)).isZero();
        signAdditionalLooseReceipt(requisitionNo + "-RESET");
        assertThat(consumeLooseAndReadType(1)).isEqualTo("regular_requisition");
        String latestConsumption = jdbc.queryForObject("""
                SELECT dc.consumption_no FROM department_consumption dc
                JOIN department_consumption_item i ON i.consumption_id = dc.consumption_id
                WHERE i.product_id = ? ORDER BY dc.consumption_id DESC LIMIT 1
                """, String.class, productId);
        consumption.reverseConsumption(latestConsumption);
        assertThat(consumeLooseAndReadType(1)).isEqualTo("regular_requisition");
    }

    @Test void mixedLocationsKeepOnlyTheSignedNoLocationOrigin() {
        settleOnDepartmentConsumption();
        delivery.signDelivery(pickLoose(4));
        jdbc.update("INSERT INTO warehouse_location (warehouse_id, location_code, location_type) VALUES (?, ?, '散货位')",
                targetId, code);
        long locationId = id("SELECT location_id FROM warehouse_location WHERE warehouse_id = ? AND location_code = ?", targetId, code);
        jdbc.update("""
                INSERT INTO inventory_balance (warehouse_id, location_id, product_id, batch_id, available_qty)
                VALUES (?, ?, ?, ?, 1)
                """, targetId, locationId, productId, batchId);
        var result = consumption.createConsumption(Map.of("deptName", "配送验收科室", "warehouseName", code + "-B",
                "productCode", code, "quantity", BigDecimal.valueOf(5)));
        assertThat(jdbc.queryForList("""
                SELECT e.location_id AS locationId, i.requisition_type AS consumptionType, si.requisition_type AS settlementType
                FROM department_consumption_item i
                JOIN department_consumption dc ON dc.consumption_id = i.consumption_id
                JOIN inventory_event e ON e.event_id = i.inventory_issue_event_id
                JOIN settlement_bill_item si ON si.source_biz_type = 'department_consumption_item' AND si.source_biz_id = i.item_id
                WHERE dc.consumption_no = ?
                """, result.get("consumptionNo"))).satisfiesExactlyInAnyOrder(
                row -> assertThat(row).containsEntry("locationId", null).containsEntry("consumptionType", "normal")
                        .containsEntry("settlementType", "normal"),
                row -> {
                    assertThat(row.get("locationId")).isInstanceOf(Number.class);
                    assertThat(((Number) row.get("locationId")).longValue()).isEqualTo(locationId);
                    assertThat(row).containsEntry("consumptionType", null).containsEntry("settlementType", null);
                });
    }

    private void signAdditionalLooseReceipt(String mixedRequisition) {
        jdbc.update("""
                INSERT INTO department_requisition
                  (requisition_no, dept_id, warehouse_id, source_warehouse_id, requisition_type, status, applicant_id)
                VALUES (?, ?, ?, ?, 'regular_requisition', 'approved', 1)
                """, mixedRequisition, deptId, targetId, sourceId);
        long mixedId = id("SELECT requisition_id FROM department_requisition WHERE requisition_no = ?", mixedRequisition);
        jdbc.update("""
                INSERT INTO department_requisition_item (requisition_id, product_id, quantity, unit, item_type)
                VALUES (?, ?, 1, '个', 'loose')
                """, mixedId, productId);
        long mixedItemId = id("SELECT item_id FROM department_requisition_item WHERE requisition_id = ?", mixedId);
        var picked = delivery.confirmLoosePicking(Map.of("requisitionNo", mixedRequisition, "itemId", mixedItemId,
                "warehouseName", sourceName, "quantity", BigDecimal.ONE));
        delivery.signDelivery(String.valueOf(picked.get("deliveryNo")));
    }

    private String consumeLooseAndReadType(int quantity) {
        var mixed = consumption.createConsumption(Map.of("deptName", "配送验收科室", "warehouseName", code + "-B",
                "productCode", code, "quantity", BigDecimal.valueOf(quantity)));
        return jdbc.queryForObject("""
                SELECT i.requisition_type FROM department_consumption_item i
                JOIN department_consumption dc ON dc.consumption_id = i.consumption_id
                WHERE dc.consumption_no = ?
                """, String.class, mixed.get("consumptionNo"));
    }

    @Test void signedPackageKeepsRequisitionTypeInSettlement() {
        settleOnDepartmentConsumption();
        jdbc.update("UPDATE department_requisition SET requisition_type = 'urgent' WHERE requisition_id = ?", requisitionId);
        List<String> labels = packages();
        String no = (String) delivery.confirmPicking(Map.of("requisitionNo", requisitionNo,
                "itemId", itemId, "warehouseName", sourceName, "labelNos", labels)).get("deliveryNo");
        delivery.signDelivery(no);
        long labelId = id("SELECT label_id FROM quota_package_label WHERE label_no = ?", labels.get(0));
        trace.consumeByLabelId(labelId);
        assertThat(jdbc.queryForObject("""
                SELECT si.requisition_type FROM settlement_bill_item si
                JOIN quota_package_label label ON label.trace_code_id = si.trace_code_id
                WHERE label.label_id = ?
                """, String.class, labelId)).isEqualTo("urgent");
    }

    @Autowired ProcurementControlService putaway;

    private void preparePutaway(String mode) {
        financeOperator();
        for (String slot : List.of("A","B")) {
            jdbc.update("INSERT INTO warehouse_location(warehouse_id,location_code,location_type) VALUES (?,?,'散货位')",sourceId,slot);
        }
        putaway.change(true,"mode",new ProcurementControlService.Command(
                0,sourceId,null,0,0,0,null,null,0,null,null,mode,"A"));
        putaway.receipt(sourceId,productId,batchId,BigDecimal.TEN,1,null);
    }

    private void allocateSlot(String slot,int qty,String requestNo) {
        putaway.change(true,"allocate",new ProcurementControlService.Command(
                batchId,sourceId,null,0,0,0,null,null,qty,null,requestNo,null,slot));
    }

    private void assertSlot(String slot,int available,int locked) {
        assertThat(id("""
                SELECT COALESCE(SUM(b.available_qty),0)=? AND COALESCE(SUM(b.locked_qty),0)=?
                FROM inventory_balance b
                LEFT JOIN warehouse_location l ON l.location_id=b.location_id
                WHERE b.warehouse_id=? AND b.batch_id=? AND b.product_id=? AND l.location_code <=> ?
                """,available,locked,sourceId,batchId,productId,slot)).as("货位 "+slot).isOne();
        assertThat(id("""
                SELECT SUM(available_qty+locked_qty+in_transit_qty+isolated_qty)
                FROM inventory_balance WHERE batch_id=? AND product_id=?
                """,batchId,productId)).isEqualTo(10);
    }

    @Test void putawaySplitPickingCancelsToOriginalSlotsAndSignsOnce() {
        preparePutaway("later");
        assertThatThrownBy(()->pickLoose(4)).isInstanceOf(IllegalArgumentException.class);
        assertSlot(null,0,10);
        allocateSlot("A",2,code+"-A");
        assertThatThrownBy(() -> allocateSlot("B",2,code+"-A")).isInstanceOf(IllegalArgumentException.class);
        allocateSlot("B",2,code+"-B");
        assertThat(id("""
                SELECT COUNT(*) FROM inventory_event
                 WHERE warehouse_id=? AND batch_id=? AND source_biz_type='putaway_allocation'
                   AND ((event_type='warehouse_putaway_in' AND location_id IS NOT NULL AND qty_change=2)
                     OR (event_type='warehouse_putaway_out' AND location_id IS NULL AND qty_change=-2))
                """,sourceId,batchId)).isEqualTo(4);
        assertSlot(null,0,6);
        assertSlot("A",2,0);
        assertSlot("B",2,0);
        var filters = Map.of("warehouseName",sourceName,"productCode",code);
        var summary = (Map<?,?>) counts.balances(filters).get("summary");
        assertThat(((Number) summary.get("availableQty")).intValue()).isEqualTo(4);
        assertThat(((Number) summary.get("lockedQty")).intValue()).isEqualTo(6);
        assertThat(((Number) summary.get("batchCount")).intValue()).isOne();
        var slots = counts.looseStock(filters);
        assertThat(slots.rows()).extracting(row -> row.get("locationCode")).containsExactlyInAnyOrder("A","B");
        String first = pickLoose(4);
        assertSlot("A",0,2);
        assertSlot("B",0,2);
        assertSlot(null,0,6);
        delivery.cancelPick(first,first,BigDecimal.valueOf(4),"按货位核对退回");
        assertSlot("A",2,0);
        assertSlot("B",2,0);
        assertSlot(null,0,6);
        String second = pickLoose(4);
        delivery.signDelivery(second);
        delivery.signDelivery(second);
        assertSlot("A",0,0);
        assertSlot("B",0,0);
        assertSlot(null,0,6);
        assertThat(stock(targetId)).isEqualByComparingTo("4");
        assertThat(id("""
                SELECT COUNT(DISTINCT e.location_id) FROM inventory_event e
                JOIN spd_delivery_order d ON d.delivery_id=e.source_biz_id
                WHERE e.source_biz_type='spd_delivery_order' AND d.delivery_no=?
                  AND e.warehouse_id=? AND e.event_type='delivery_loose_out' AND e.qty_change=-2
                """,second,sourceId)).isEqualTo(2);
        assertThat(events(first,"delivery_loose_out")).isZero();
    }

    @Test void putawayOverlappingFreezesRestorePendingLocksOnlyAfterLastRelease() {
        preparePutaway("later");
        jdbc.update("UPDATE warehouse_location SET location_type='待上架' WHERE warehouse_id=? AND location_code='A'",sourceId);
        allocateSlot("B",4,code+"-partial");
        var local=risks.createRecall(Map.of("businessType","isolate","freezeKind","management","scope","primary",
                "warehouseName",sourceName,"productCode",code,"batchNo",code,"reason","部分已上架"));
        var all=risks.createRecall(Map.of("businessType","isolate","freezeKind","management","scope","all",
                "productCode",code,"batchNo",code,"reason","全院冻结"));
        for (var doc : List.of(local,all)) {
            assertThat((BigDecimal)doc.get("affectedQty")).isEqualByComparingTo("10");
            assertThat(id("SELECT SUM(isolated_qty) FROM inventory_balance WHERE batch_id=?",batchId)).isEqualTo(10);
            assertSlot(null,0,0);
            assertSlot("B",0,0);
            assertThatThrownBy(()->allocateSlot("B",1,code+"-blocked")).hasMessageContaining("冻结");
            assertThatThrownBy(()->exceptionalPutaway("急救领用")).hasMessageContaining("冻结");
            String no=doc.get("recallNo").toString();
            risks.releaseFreeze(no,"request");
            org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes()
                    .setAttribute("currentUserId",2L,0);
            risks.releaseFreeze(no,"approve");
            financeOperator();
        }
        assertSlot(null,0,6);
        assertSlot("B",4,0);
        exceptionalPutaway("急救领用");
        assertSlot(null,0,2);
        assertSlot("A",4,0);
        allocateSlot("B",2,code+"-done");
        assertSlot("B",6,0);
    }

    @Test void putawayQualityFreezeBlocksAllPendingUnits() {
        preparePutaway("later");
        var doc=risks.createRecall(Map.of("businessType","isolate","scope","primary",
                "warehouseName",sourceName,"productCode",code,"batchNo",code,"reason","质量冻结"));
        assertSlot(null,0,0);
        assertThat(id("SELECT SUM(isolated_qty) FROM inventory_balance WHERE batch_id=?",batchId)).isEqualTo(10);
        assertThatThrownBy(()->allocateSlot("A",1,code+"-blocked")).hasMessageContaining("冻结");
        assertThatThrownBy(()->risks.releaseFreeze(doc.get("recallNo").toString(),"request"))
                .hasMessageContaining("质量冻结");
    }

    @Test void putawayFreezeRestoresBothLocations() {
        preparePutaway("later");
        allocateSlot("A",4,code+"-freeze-A");
        allocateSlot("B",6,code+"-freeze-B");
        var doc=risks.createRecall(Map.of("businessType","isolate","freezeKind","management","scope","primary",
                "warehouseName",sourceName,"productCode",code,"batchNo",code,"reason","分货位库存核对"));
        String no=doc.get("recallNo").toString();
        assertSlot("A",0,0);
        assertSlot("B",0,0);
        assertThatThrownBy(()->pickLoose(4)).isInstanceOf(IllegalArgumentException.class);
        risks.releaseFreeze(no,"request");
        org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes()
                .setAttribute("currentUserId",2L,0);
        risks.releaseFreeze(no,"approve");
        assertSlot("A",4,0);
        assertSlot("B",6,0);
    }

    @Test void putawayDirectPartialReturnRestoresOnlyRejectedUnits() {
        preparePutaway("direct");
        assertSlot("A",10,0);
        String no=pickLoose(4);
        delivery.signDelivery(no,Map.of("signedQuantity",2));
        assertSlot("A",6,2);
        delivery.verifyReturn(no,code,BigDecimal.valueOf(2));
        assertSlot("A",8,0);
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(stock(sourceId)).isEqualByComparingTo("8");
    }

    private void exceptionalPutaway(String reason) {
        putaway.change(true,"exception",new ProcurementControlService.Command(
                batchId,sourceId,null,0,0,0,null,null,4,reason,code,null,"A"));
    }

    @Test void putawayExceptionRequiresAuthorityAndReasonAndReleasesOnlyApprovedQuantity() {
        preparePutaway("later");
        jdbc.update("UPDATE warehouse_location SET location_type='待上架' WHERE warehouse_id=? AND location_code='A'",sourceId);
        assertThatThrownBy(()->allocateSlot("A",4,code+"-normal")).isInstanceOf(IllegalArgumentException.class);
        var request=org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes();
        request.setAttribute("currentUserId",999999999L,0);
        request.setAttribute("currentRoles",List.of("ROLE_PICKER"),0);
        assertThatThrownBy(()->exceptionalPutaway("急救领用"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        financeOperator();
        assertThatThrownBy(()->exceptionalPutaway("  ")).isInstanceOf(IllegalArgumentException.class);
        assertSlot(null,0,10);
        exceptionalPutaway("急救领用");
        assertThatThrownBy(()->exceptionalPutaway("急救领用")).isInstanceOf(IllegalArgumentException.class);
        assertSlot(null,0,6);
        assertSlot("A",4,0);
        String no=pickLoose(4);
        assertSlot("A",0,4);
        delivery.signDelivery(no);
        assertSlot("A",0,0);
        assertSlot(null,0,6);
        assertThat(stock(targetId)).isEqualByComparingTo("4");
        allocateSlot("B",6,code+"-rest");
        assertSlot(null,0,0);
        assertSlot("B",6,0);
        assertThat(id("SELECT COUNT(*) FROM warehouse_putaway WHERE batch_id=? AND completed_at IS NOT NULL",batchId)).isOne();
    }

    @Test void putawayOccupiedSlotStillCountsTowardsCapacity() {
        preparePutaway("later");
        jdbc.update("UPDATE warehouse_location SET capacity_limit=4 WHERE warehouse_id=? AND location_code='A'",sourceId);
        allocateSlot("A",4,code+"-initial");
        String no=pickLoose(4);
        assertThatThrownBy(()->allocateSlot("A",1,code+"-extra")).hasMessageContaining("容量");
        assertSlot("A",0,4);
        assertSlot(null,0,6);
        delivery.signDelivery(no);
        allocateSlot("A",1,code+"-extra");
        assertSlot("A",1,0);
        assertSlot(null,0,5);
        assertThat(stock(targetId)).isEqualByComparingTo("4");
    }

    @Test void putawayConcurrentAllocationsCannotOverdraw() throws Exception {
        preparePutaway("later");
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var results=concurrent(() -> {
            financeOperator();
            try {
                int n=calls.incrementAndGet();
                allocateSlot(n==1?"A":"B",6,code+"-"+n);
                return n;
            } finally {clearOperator();}
        });
        assertThat(results.stream().filter(Integer.class::isInstance).count()).isOne();
        assertSlot(null,0,4);
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        assertThat(id("SELECT SUM(quantity) FROM putaway_allocation WHERE batch_id=?",batchId)).isEqualTo(6);
    }

    @Test void partialSigningRequiresVerifiedReturn() throws Exception {
        String no = pickLoose(4);
        assertThat(stock(sourceId)).isEqualByComparingTo("6");

        delivery.signDelivery(no, Map.of("signedQuantity", 2));

        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        String code = jdbc.queryForObject("SELECT system_batch_no FROM inventory_batch WHERE batch_id=?",String.class,batchId);
        assertThatThrownBy(() -> delivery.verifyReturn(no,code,BigDecimal.ONE)).isInstanceOf(IllegalArgumentException.class);
        assertThat(concurrent(() -> delivery.verifyReturn(no,code,BigDecimal.valueOf(2))).stream()
                .filter(Map.class::isInstance).count()).isOne();
        assertThat(stock(sourceId)).isEqualByComparingTo("8");
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(jdbc.queryForObject(
                "SELECT signed_quantity FROM spd_delivery_order WHERE delivery_no = ?", BigDecimal.class, no))
                .isEqualByComparingTo("2");
        assertThat(jdbc.queryForObject("""
                SELECT COALESCE(SUM(r.quantity), 0) FROM spd_delivery_reservation r
                  JOIN spd_delivery_order d ON d.delivery_id = r.delivery_id
                 WHERE d.delivery_no = ? AND r.status = 'released'
                """, BigDecimal.class, no)).isEqualByComparingTo("2");
        assertThat(events(no, "delivery_loose_out")).isEqualTo(1);
    }

    @Test void departmentConsumptionSettlesAndMovesEquivalentLooseStockToTertiary() {
        settleOnDepartmentConsumption();
        delivery.signDelivery(pickLoose(4));
        long tertiary = warehouse(code + "-T", "三级库", deptId);

        var result = consumption.createConsumption(Map.of(
                "deptName", "配送验收科室", "warehouseName", code + "-B",
                "productCode", code, "quantity", BigDecimal.valueOf(2)));

        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(stock(tertiary)).isEqualByComparingTo("2");
        assertThat(id("""
                SELECT COUNT(*) FROM department_consumption_item i
                  JOIN department_consumption c ON c.consumption_id = i.consumption_id
                 WHERE c.consumption_no = ? AND i.tertiary_warehouse_id = ? AND i.tertiary_in_event_id IS NOT NULL
                """, result.get("consumptionNo"), tertiary)).isEqualTo(1);
        assertThat(id("""
                SELECT COUNT(*) FROM settlement_bill_item si
                  JOIN department_consumption_item i ON i.item_id = si.source_biz_id
                  JOIN department_consumption c ON c.consumption_id = i.consumption_id
                 WHERE si.source_biz_type = 'department_consumption_item' AND c.consumption_no = ?
                """, result.get("consumptionNo"))).isEqualTo(1);
    }

    @Autowired SettlementPointService settlementPoints;
    @Autowired com.hospital.spd.common.service.InventoryEventService valuationEvents;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

    @Test void tertiaryLooseReturnPreservesReceiptUntilSecondaryReturn() {
        financeOperator();
        settleOnDepartmentConsumption();
        jdbc.update("UPDATE warehouse SET warehouse_type='二级库' WHERE warehouse_id=?",targetId);
        jdbc.update("UPDATE inventory_batch SET ownership_type='consignment',settlement_mode='department_receipt' WHERE batch_id=?",batchId);
        delivery.signDelivery(pickLoose(4));
        long receipt=id("SELECT item_id FROM settlement_bill_item WHERE source_biz_type='department_receipt' AND batch_id=?",batchId);
        long tertiary=warehouse(code+"-T","三级库",deptId);
        var issue=consumption.createConsumption(Map.of("deptName","配送验收科室","warehouseName",code+"-B",
                "productCode",code,"quantity",BigDecimal.valueOf(2),"tertiaryWarehouseId",tertiary));
        String no=issue.get("consumptionNo").toString();
        assertThat(stock(tertiary)).isEqualByComparingTo("2");
        long thirdBalance=id("SELECT balance_id FROM inventory_balance WHERE warehouse_id=? AND batch_id=?",tertiary,batchId);
        assertThatThrownBy(()->returns.submit(new StockReturnService.ReturnRequest("department",tertiary,sourceId,null,
                "batch","禁止跨级",List.of(new StockReturnService.Selection(thirdBalance,BigDecimal.ONE)),code.substring(3))))
                .isInstanceOf(IllegalArgumentException.class);
        consumption.reverseConsumption(no);
        assertThatThrownBy(()->consumption.reverseConsumption(no)).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(tertiary)).isZero();
        assertThat(stock(targetId)).isEqualByComparingTo("4");
        assertThat(id("SELECT SUM(qty) FROM loose_settled_delta WHERE warehouse_id=? AND batch_id=?",targetId,batchId)).isEqualTo(4);
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE batch_id=?",batchId)).isOne();
        assertThat(id("SELECT quantity FROM settlement_bill_item WHERE item_id=?",receipt)).isEqualTo(4);
        long balance=id("SELECT balance_id FROM inventory_balance WHERE warehouse_id=? AND batch_id=?",targetId,batchId);
        for(int i=0;i<2;i++) {
            var order=returns.submit(new StockReturnService.ReturnRequest("department",targetId,sourceId,null,"batch",
                    "分次退回",List.of(new StockReturnService.Selection(balance,BigDecimal.ONE)),code.substring(4)+i));
            String returnNo=order.get("returnNo").toString();
            returns.confirmWarehouseReturn(returnNo);
            returns.confirmWarehouseReturn(returnNo);
        }
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(stock(sourceId)).isEqualByComparingTo("8");
        assertThat(id("SELECT SUM(quantity) FROM department_return_credit_line WHERE original_item_id=?",receipt)).isEqualTo(2);
        assertThat(id("SELECT SUM(qty) FROM loose_settled_delta WHERE warehouse_id=? AND batch_id=?",targetId,batchId)).isEqualTo(2);
    }

    @Test void looseQuotaReceiptRevaluesOnlyOutstandingStockAndReturnOffsetsOriginalPrice() {
        financeOperator();
        settleOnDepartmentConsumption();
        jdbc.update("UPDATE warehouse SET warehouse_type='二级库' WHERE warehouse_id=?",targetId);
        jdbc.update("UPDATE inventory_batch SET ownership_type='consignment' WHERE batch_id=?",batchId);
        jdbc.update("UPDATE product SET is_quota_managed=1,purchase_price=10 WHERE product_id=?",productId);
        delivery.signDelivery(pickLoose(4));
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var pricing = new QuotaPackagePricingService(jdbc);
            var before = pricing.lockProduct(productId);
            jdbc.update("UPDATE product SET purchase_price=12 WHERE product_id=?",productId);
            pricing.afterCatalogApproval(code,before,1L);
            ConsignmentPricing.revalue(jdbc,valuationEvents,code);
        });
        assertThat(id("SELECT batch_unit_price FROM inventory_batch WHERE batch_id=?",batchId)).isEqualTo(12);
        assertThat(id("SELECT SUM(affected_qty_snapshot) FROM inventory_event WHERE batch_id=? AND source_biz_type='catalog_price_change'",batchId)).isEqualTo(6);
        long balance=id("SELECT balance_id FROM inventory_balance WHERE warehouse_id=? AND batch_id=?",targetId,batchId);
        var result=returns.submit(new StockReturnService.ReturnRequest("department",targetId,sourceId,null,"batch","退库",
                List.of(new StockReturnService.Selection(balance,BigDecimal.ONE)),code.substring(3)));
        String no=result.get("returnNo").toString();
        returns.confirmWarehouseReturn(no);
        returns.confirmWarehouseReturn(no);
        assertThat(id("SELECT SUM(amount) FROM settlement_bill_item WHERE batch_id=?",batchId)).isEqualTo(30);
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE batch_id=?",batchId)).isEqualTo(2);
        assertThat(stock(sourceId)).isEqualByComparingTo("7");
        assertThat(stock(targetId)).isEqualByComparingTo("3");
    }

    // Same production lot, different system batches. The older five units arrived by transfer.
    // The later batch has two signed units and three additional units from an unbilled transfer.
    private long mixedReceipt() {
        settleOnDepartmentConsumption();
        long earlier = batch(code+"-OLD",5);
        jdbc.update("""
                UPDATE inventory_batch SET production_batch_no='MIX',expire_date=CURRENT_DATE+INTERVAL 8 DAY,
                  ownership_type='consignment',settlement_mode='department_receipt',
                  supplier_id=(SELECT supplier_id FROM supplier WHERE supplier_code=?)
                 WHERE product_id=?
                """,code,productId);
        jdbc.update("UPDATE inventory_balance SET warehouse_id=? WHERE warehouse_id=? AND batch_id=?",targetId,sourceId,earlier);
        delivery.signDelivery(pickLoose(4),Map.of("signedQuantity",2));
        movements.transferAvailableFifo(sourceId,targetId,productId,BigDecimal.valueOf(3),
                "warehouse_transfer",requisitionId,"补入未结算散货");
        assertThat(stock(targetId)).isEqualByComparingTo("10");
        assertThat(id("SELECT SUM(quantity) FROM settlement_bill_item WHERE batch_id=?",batchId)).isEqualTo(2);
        return earlier;
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void mixedReceiptOnlyPrioritizesTheUnconsumedSettledSlice() {
        long earlier = mixedReceipt();
        var first = movements.consumeAvailableFifo(targetId,productId,BigDecimal.ONE,
                "department_consumption_out","department_consumption",requisitionId,"首次领用");
        assertThat(first).extracting(InventoryMovementService.InventoryDeduction::batchId).containsExactly(batchId);
        var next = movements.consumeAvailableFifo(targetId,productId,BigDecimal.valueOf(3),
                "department_consumption_out","department_consumption",requisitionId+1,"跨结算边界领用");
        assertThat(next).extracting(InventoryMovementService.InventoryDeduction::batchId).containsExactly(batchId,earlier);
        assertThat(next.get(0).quantity()).isEqualByComparingTo("1");
        assertThat(next.get(1).quantity()).isEqualByComparingTo("2");
        assertThat(stock(targetId)).isEqualByComparingTo("6");
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void transferUsesOnlyLocalSignedQuantityAndDoesNotReuseIt() {
        long earlier = mixedReceipt();
        var moved = movements.transferAvailableFifo(targetId,otherTargetId,productId,BigDecimal.valueOf(3),
                "warehouse_transfer",requisitionId+1,"混合散货调拨");
        assertThat(moved).extracting(InventoryMovementService.InventoryDeduction::batchId).containsExactly(batchId,earlier);
        assertThat(moved.get(0).quantity()).isEqualByComparingTo("2");
        assertThat(moved.get(1).quantity()).isEqualByComparingTo("1");
        assertThat(id("SELECT SUM(qty) FROM loose_settled_delta WHERE warehouse_id=? AND batch_id=?",
                otherTargetId,batchId)).isEqualTo(2);
        assertThat(id("SELECT SUM(qty) FROM loose_settled_delta WHERE warehouse_id=? AND batch_id=?",
                otherTargetId,earlier)).isZero();
        var next = movements.consumeAvailableFifo(targetId,productId,BigDecimal.ONE,
                "department_consumption_out","department_consumption",requisitionId,"调拨后领用");
        assertThat(next).extracting(InventoryMovementService.InventoryDeduction::batchId).containsExactly(earlier);
        assertThat(stock(otherTargetId)).isEqualByComparingTo("3");
        assertThat(stock(targetId)).isEqualByComparingTo("6");
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=?",productId)).isOne();
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void receiptInAnotherWarehouseCannotPrioritizeSharedBatch() {
        long earlier = mixedReceipt();
        for (long batch : List.of(earlier,batchId)) {
            movements.receiveAvailable(otherTargetId,productId,batch,BigDecimal.ONE,
                    "warehouse_transfer_in","warehouse_transfer",requisitionId,"其他仓未结算散货");
        }
        var moved = movements.transferAvailableFifo(otherTargetId,sourceId,productId,BigDecimal.ONE,
                "warehouse_transfer",requisitionId+2,"同批异仓调拨");
        assertThat(moved).extracting(InventoryMovementService.InventoryDeduction::batchId).containsExactly(earlier);
        assertThat(stock(otherTargetId)).isEqualByComparingTo("1");
        assertThat(stock(targetId)).isEqualByComparingTo("10");
    }

    @Test void signedConsignmentBillsOnlyAcceptedUnitsOnce() {
        settleOnDepartmentConsumption();
        jdbc.update("""
                UPDATE inventory_batch SET ownership_type='consignment', settlement_mode='department_receipt',
                       batch_unit_price=12 WHERE batch_id=?
                """, batchId);
        String no = pickLoose(4);
        String totals = "SELECT COALESCE(SUM(amount),0) FROM settlement_bill_item WHERE batch_id=?";
        assertThat(id(totals, batchId)).isZero();
        var partial = Map.<String,Object>of("signedQuantity", 2);
        delivery.signDelivery(no, partial);
        delivery.signDelivery(no, partial);
        assertThat(id("""
                SELECT COUNT(*) FROM settlement_bill_item s JOIN inventory_event e ON e.event_id=s.source_biz_id
                JOIN settlement_bill h ON h.settlement_id=s.settlement_id
                WHERE s.source_biz_type='department_receipt' AND h.settlement_mode='department_receipt'
                  AND s.batch_id=? AND s.quantity=2 AND s.unit_price=12 AND e.warehouse_id=?
                  AND e.event_type='delivery_sign_in' AND e.qty_change=2
                """, batchId, targetId)).isOne();
        consumption.createConsumption(Map.of("deptName","配送验收科室","warehouseName",code+"-B",
                "productCode",code,"quantity",BigDecimal.ONE));
        var today = jdbc.queryForObject("SELECT CURRENT_DATE", java.time.LocalDate.class);
        var result = settlementPoints.generateMissing(new ManualSettlementGenerationRequest(
                SettlementMode.DEPARTMENT_RECEIPT, today, today,
                id("SELECT supplier_id FROM inventory_batch WHERE batch_id=?", batchId)));
        assertThat(result).containsEntry("detailCount", 0).containsEntry("skippedExistingCount", 1);
        assertThat(stock(targetId)).isEqualByComparingTo("1");
        assertThat(id(totals, batchId)).isEqualTo(24);
    }

    @Test void invalidConsignmentRollsBackSigningAndReceipt() {
        jdbc.update("UPDATE inventory_batch SET ownership_type='consignment', settlement_mode='department_receipt', supplier_id=NULL WHERE batch_id=?", batchId);
        String no = pickLoose(4);
        assertThatThrownBy(() -> delivery.signDelivery(no)).hasMessageContaining("供应商");
        assertThat(status(no)).isEqualTo("picked");
        assertThat(stock(targetId)).isZero();
        assertThat(events(no,"delivery_sign_in")).isZero();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE batch_id=?",batchId)).isZero();
    }

    private void settleOnDepartmentConsumption() {
        jdbc.update("""
                INSERT INTO supplier (supplier_code, supplier_name, credit_code, supplier_type, contact_name, contact_phone)
                VALUES (?, ?, ?, '配送商', '验收联系人', '13000000000')
                """, code, code, code.substring(3, 21));
        long supplier = id("SELECT supplier_id FROM supplier WHERE supplier_code = ?", code);
        jdbc.update("UPDATE inventory_batch SET supplier_id = ?, settlement_mode = 'department_consumption' WHERE batch_id = ?",
                supplier, batchId);
    }

    @Test void concurrentPickingCannotExceedRequestedQuantity() throws Exception {
        List<Object> results = concurrent(() -> delivery.confirmLoosePicking(payload(4)));
        assertThat(results.stream().filter(Map.class::isInstance).count()).isEqualTo(1);
        assertThat(results.stream().filter(Throwable.class::isInstance).count()).isEqualTo(1);
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        assertThat(id("SELECT COUNT(*) FROM spd_delivery_order WHERE requisition_no = ?", requisitionNo)).isEqualTo(1);
    }

    @Test void changedDestinationIsRejectedWithoutSubstitutingAnotherDepartmentWarehouse() {
        String no = pickLoose(4);
        jdbc.update("UPDATE warehouse SET status = 0 WHERE warehouse_id = ?", targetId);
        assertThatThrownBy(() -> delivery.signDelivery(no)).hasMessageContaining("同属启用院区");
        assertThat(stock(targetId)).isZero();
        assertThat(stock(otherTargetId)).isZero();
        assertThat(events(no, "delivery_sign_in")).isZero();
        assertThat(status(no)).isEqualTo("picked");
    }

    @Test void laterBatchFailureRollsBackEarlierReceiptAndStatus() {
        jdbc.update("UPDATE inventory_balance SET available_qty = 2 WHERE batch_id = ?", batchId);
        long second = batch(code + "-2", 2);
        String no = pickLoose(4);
        jdbc.update("INSERT INTO inventory_balance (warehouse_id, product_id, batch_id, available_qty) VALUES (?, ?, ?, 99999999999999)", targetId, productId, second);
        BigDecimal before = stock(targetId);
        assertThatThrownBy(() -> delivery.signDelivery(no)).isInstanceOf(RuntimeException.class);
        assertThat(stock(targetId)).isEqualByComparingTo(before);
        assertThat(events(no, "delivery_sign_in")).isZero();
        assertThat(status(no)).isEqualTo("picked");
    }

    @Autowired QuotaTemplateService templates;

    private Map<String,Object> template(String name, int size) {
        return templates.createTemplate(new QuotaTemplateRequest(name,null,null,code,BigDecimal.valueOf(size),"个"));
    }

    private String preparePacking(int count) {
        jdbc.update("UPDATE product SET is_quota_managed=1,purchase_price=10 WHERE product_id=?",productId);
        template(code,2);
        return (String)packing.createTask(new PackingTaskRequest(code,sourceName,BigDecimal.valueOf(count),null)).get("taskNo");
    }

    @Test void summaryAndFefoExcludeExpiredAndShowOnlyPackingReservations() {
        long expired = batch(code+"E",4);
        jdbc.update("UPDATE inventory_batch SET expire_date=DATE_SUB(CURRENT_DATE,INTERVAL 1 DAY) WHERE batch_id=?",expired);
        String task = preparePacking(2);
        var page = packing.packableLooseStock(Map.of("view","summary","warehouseId",Long.toString(sourceId)));
        var summary = (Map<?,?>)((List<?>)page.get("rows")).get(0);
        assertThat(new BigDecimal(summary.get("availableQty").toString())).isEqualByComparingTo("6");
        assertThat(new BigDecimal(summary.get("reservedQty").toString())).isEqualByComparingTo("4");
        assertThat(new BigDecimal(summary.get("packableCount").toString())).isEqualByComparingTo("3");
        var preview = packing.createTask(new PackingTaskRequest(code,sourceName,BigDecimal.valueOf(4),null));
        assertThat(new BigDecimal(preview.get("packablePackageCount").toString())).isEqualByComparingTo("3");
        jdbc.update("UPDATE inventory_batch SET expire_date=DATE_SUB(CURRENT_DATE,INTERVAL 1 DAY) WHERE batch_id=?",batchId);
        assertThatThrownBy(() -> packing.confirmTask(task)).isInstanceOf(IllegalArgumentException.class);
        assertThat(packing.recalculateTask(task)).containsEntry("status","need_recalculate");
        assertThat(stock(sourceId)).isEqualByComparingTo("14");
    }

    @Test void ineligibleTaskMayReleaseButCannotReserveOrConfirm() {
        String task = preparePacking(2);
        jdbc.update("UPDATE product SET is_quota_managed=0 WHERE product_id=?",productId);
        assertThatThrownBy(() -> packing.createTask(new PackingTaskRequest(code,sourceName,BigDecimal.ONE,null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> packing.confirmTask(task)).hasMessageContaining("定数管理");
        assertThatThrownBy(() -> packing.recalculateTask(task)).hasMessageContaining("定数管理");
        assertThatThrownBy(() -> packing.allocateFromReceiving(task,"TEST",BigDecimal.TEN)).hasMessageContaining("定数管理");
        packing.terminateTask(task,null);
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        assertThat(id("SELECT COUNT(*) FROM quota_packing_task_reservation r JOIN quota_packing_task t ON t.task_id=r.task_id WHERE t.task_no=? AND r.status='terminated'",task)).isOne();
    }

    private record SplitPackage(String label, long labelId, long secondBatch) {}

    // Build the package through production services; then simulate a historical lot discrepancy.
    private SplitPackage packTwoReceipts(int secondQuantity) {
        settleOnDepartmentConsumption();
        long second = batch(code + "-B", secondQuantity);
        long supplier = id("SELECT supplier_id FROM inventory_batch WHERE batch_id=?", batchId);
        jdbc.update("""
                UPDATE inventory_batch SET production_batch_no='LOT-A',supplier_id=?,ownership_type='consignment',
                       settlement_mode='department_consumption',expire_date=CURRENT_DATE+INTERVAL 60 DAY WHERE product_id=?
                """, supplier, productId);
        jdbc.update("UPDATE inventory_balance SET available_qty=1 WHERE batch_id=?", batchId);
        String task = preparePacking(1);
        String label = ((List<?>) packing.confirmTask(task).get("labels")).get(0).toString();
        long labelId = id("SELECT label_id FROM quota_package_label WHERE label_no=?", label);
        assertThat(id("SELECT COUNT(DISTINCT batch_id) FROM quota_package_label_source WHERE label_id=?", labelId)).isEqualTo(2);
        return new SplitPackage(label, labelId, second);
    }

    private Map<?, ?> mixedLotRow(SplitPackage old) {
        var page = packing.labels(Map.of("mixedLot", "1", "warehouseId", Long.toString(sourceId)));
        assertThat(((Number) page.get("total")).longValue()).isOne();
        var rows = (List<?>) page.get("rows");
        assertThat(rows).hasSize(1);
        var row = (Map<?, ?>) rows.get(0);
        assertThat(row.get("labelNo")).isEqualTo(old.label());
        assertThat(((Number) row.get("mixedLot")).intValue()).isOne();
        assertThat((String) row.get("sourceLots")).contains("LOT-A:", "LOT-B:");
        return row;
    }

    @Test void mixedLotReworkListTracksCancellationReplacementAndRecalculation() {
        var old = packTwoReceipts(2);
        jdbc.update("UPDATE inventory_batch SET production_batch_no='LOT-B' WHERE batch_id=?", old.secondBatch());
        jdbc.update("""
                INSERT INTO data_quality_issue(source_table,source_key,issue_type,original_data,resolution_status,resolution_note)
                VALUES('quota_package_label',?,'mixed_production_lots',JSON_OBJECT(),'review_required','历史混批')
                """, Long.toString(old.labelId()));
        assertThat(mixedLotRow(old).get("reworkState")).isNull();
        var reason = new PackageActionRequest("复核原生产批号");
        packing.rework(old.label(), reason);
        assertThat(id("""
                SELECT COUNT(*) FROM data_quality_issue WHERE source_table='quota_package_label' AND source_key=?
                AND issue_type='mixed_production_lots' AND resolution_status='resolved'
                """, Long.toString(old.labelId()))).isOne();
        assertThat(mixedLotRow(old).get("reworkState")).isEqualTo("awaiting_repack");
        String first = (String) packing.repack(old.label()).get("taskNo");
        assertThat(mixedLotRow(old).get("reworkState")).isEqualTo("reserved");
        packing.cancelTask(first, reason);
        assertThat(stock(sourceId)).isEqualByComparingTo("3");
        assertThat(mixedLotRow(old).get("reworkState")).isEqualTo("awaiting_repack");
        String retry = (String) packing.repack(old.label()).get("taskNo");
        assertThat(retry).isNotEqualTo(first);
        assertThat(mixedLotRow(old).get("reworkTaskNo")).isEqualTo(retry);

        // FEFO would otherwise select this earlier-expiring, unrelated lot during recalculation.
        long unrelated = batch(code + "-C", 6);
        jdbc.update("""
                UPDATE inventory_batch SET production_batch_no='LOT-C',expire_date=CURRENT_DATE+INTERVAL 10 DAY
                 WHERE batch_id=?
                """, unrelated);
        packing.recalculateTask(retry);
        assertThat(id("SELECT locked_qty FROM inventory_balance WHERE batch_id=?", unrelated)).isZero();
        assertThat(id("SELECT locked_qty FROM inventory_balance WHERE batch_id=?", old.secondBatch())).isEqualTo(2);
        String replacement = ((List<?>) packing.confirmTask(retry).get("labels")).get(0).toString();
        var completed = mixedLotRow(old);
        assertThat(completed.get("reworkState")).isEqualTo("completed");
        assertThat(completed.get("repackedLabelNo")).isEqualTo(replacement);
        assertThat(completed.get("reworkTaskStatus")).isEqualTo("confirmed");
    }

    @Test void mixedLotReworkPreservesEachBatchAndReissuesOnlyOneNewCode() throws Exception {
        var old = packTwoReceipts(2);
        jdbc.update("UPDATE inventory_batch SET production_batch_no='LOT-B' WHERE batch_id=?", old.secondBatch());
        assertThatThrownBy(() -> packing.printLabel(old.label(), 0)).hasMessageContaining("混批");
        assertThat(id("SELECT print_count FROM quota_package_label WHERE label_id=?", old.labelId())).isZero();
        assertThatThrownBy(() -> packing.rework(old.label(), new PackageActionRequest("  ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(sourceId)).isEqualByComparingTo("1");
        var reason = new PackageActionRequest("实物核对后按原批次拆包");
        var attempts = concurrent(() -> packing.rework(old.label(), reason));
        assertThat(attempts.stream().filter(Map.class::isInstance).count()).isOne();
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE label_id=? AND status='void'", old.labelId())).isOne();
        assertThat(id("SELECT COUNT(*) FROM quota_package_rework WHERE label_id=? AND reason=?", old.labelId(), reason.reason())).isOne();
        assertThat(id("SELECT COUNT(*) FROM quota_package_label_source WHERE label_id=?", old.labelId())).isEqualTo(2);
        assertThat(id("SELECT available_qty FROM inventory_balance WHERE batch_id=?", batchId)).isOne();
        assertThat(id("SELECT available_qty FROM inventory_balance WHERE batch_id=?", old.secondBatch())).isEqualTo(2);
        assertThat(id("""
                SELECT COUNT(DISTINCT e.batch_id) FROM inventory_event e JOIN inventory_event_trace_code et USING(event_id)
                JOIN quota_package_label q ON q.trace_code_id=et.trace_code_id
                WHERE q.label_id=? AND e.qty_change=1 AND e.warehouse_id=?
                """, old.labelId(), sourceId)).isEqualTo(2);
        assertThatThrownBy(() -> packing.printLabel(old.label())).isInstanceOf(IllegalArgumentException.class);
        String nextTask = (String) packing.repack(old.label()).get("taskNo");
        assertThat(nextTask).isNotBlank();
        assertThatThrownBy(() -> packing.repack(old.label())).isInstanceOf(IllegalArgumentException.class);
        assertThat(id("SELECT SUM(locked_qty) FROM inventory_balance WHERE product_id=?", productId)).isEqualTo(2);
        assertThat(stock(sourceId)).isEqualByComparingTo("1");
        var labels = (List<?>) packing.confirmTask(nextTask).get("labels");
        assertThat(labels).hasSize(1);
        String replacement = labels.get(0).toString();
        assertThat(replacement).isNotEqualTo(old.label());
        assertThat(id("""
                SELECT COUNT(*) FROM quota_package_rework r JOIN quota_package_label q ON q.task_id=r.task_id
                JOIN quota_package_label_source s ON s.label_id=q.label_id
                WHERE r.label_id=? AND q.label_no=? AND q.status='pending_print' AND s.batch_id=? AND s.source_qty=2
                """, old.labelId(), replacement, old.secondBatch())).isOne();
        packing.printLabel(replacement, 0);
        assertThatThrownBy(() -> packing.repack(old.label())).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(sourceId)).isEqualByComparingTo("1");
        assertThat(id("SELECT SUM(locked_qty) FROM inventory_balance WHERE product_id=?", productId)).isZero();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=?", productId)).isZero();
    }

    @Test void mixedLotCannotReprintOrRepackUsingUnrelatedStock() {
        var old = packTwoReceipts(1);
        packing.printLabel(old.label(), 0); // Two receipts from one production lot are allowed.
        var reason = new PackageActionRequest("实物复核");
        assertThatThrownBy(() -> packing.rework(old.label(), reason)).isInstanceOf(IllegalArgumentException.class);
        jdbc.update("UPDATE inventory_batch SET production_batch_no='LOT-B' WHERE batch_id=?", old.secondBatch());
        assertThatThrownBy(() -> packing.printLabel(old.label(), 1)).hasMessageContaining("混批");
        assertThatThrownBy(() -> packing.unpack(old.label(), reason)).hasMessageContaining("混批");
        assertThat(id("SELECT print_count FROM quota_package_label WHERE label_id=?", old.labelId())).isOne();
        packing.rework(old.label(), reason);
        long unrelated = batch(code + "-C", 6);
        jdbc.update("UPDATE inventory_batch SET production_batch_no='LOT-C' WHERE batch_id=?", unrelated);
        assertThatThrownBy(() -> packing.repack(old.label())).isInstanceOf(IllegalArgumentException.class);
        assertThat(id("SELECT COUNT(*) FROM quota_package_rework WHERE label_id=? AND task_id IS NULL", old.labelId())).isOne();
        assertThat(id("SELECT SUM(locked_qty) FROM inventory_balance WHERE product_id=?", productId)).isZero();
        assertThat(stock(sourceId)).isEqualByComparingTo("8");
    }

    @Test void mixedLotBlocksWholePickingAndRechecksAtSign() {
        var labels = packages();
        long affected = id("SELECT label_id FROM quota_package_label WHERE label_no=?", labels.get(1));
        long other = batch(code + "-B", 1);
        jdbc.update("UPDATE inventory_batch SET production_batch_no='LOT-A' WHERE batch_id=?", batchId);
        jdbc.update("UPDATE inventory_batch SET production_batch_no='LOT-B' WHERE batch_id=?", other);
        jdbc.update("UPDATE quota_package_label_source SET source_qty=1 WHERE label_id=?", affected);
        jdbc.update("INSERT INTO quota_package_label_source(label_id,batch_id,source_qty,unit_price,warehouse_id) VALUES(?,?,1,10,?)",
                affected, other, sourceId);
        Map<String,Object> payload = Map.of("requisitionNo", requisitionNo, "itemId", itemId,
                "warehouseName", sourceName, "labelNos", labels);
        assertThatThrownBy(() -> delivery.confirmPicking(payload)).hasMessageContaining("混批");
        assertThat(id("SELECT COUNT(*) FROM spd_delivery_order WHERE requisition_no=?", requisitionNo)).isZero();
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE product_id=? AND status='available'", productId)).isEqualTo(2);
        jdbc.update("UPDATE inventory_batch SET production_batch_no='LOT-A' WHERE batch_id=?", other);
        String no = (String) delivery.confirmPicking(payload).get("deliveryNo");
        jdbc.update("UPDATE inventory_batch SET production_batch_no='LOT-B' WHERE batch_id=?", other);
        assertThatThrownBy(() -> delivery.signDelivery(no)).hasMessageContaining("混批");
        assertThat(status(no)).isEqualTo("picked");
        assertThat(stock(targetId)).isZero();
        assertThat(events(no, "quota_package_delivery_sign_in")).isZero();
    }

    @Test void printRetryAndUnpackAreIdempotentAndTerminationPreflightsAllSources() {
        String task = preparePacking(2);
        var labels = (List<?>)packing.confirmTask(task).get("labels");
        String first = labels.get(0).toString(), last = labels.get(1).toString();
        assertThat(packing.labels(Map.of("warehouseId",Long.toString(targetId),"labelNo",first)).get("rows").toString()).isEqualTo("[]");
        packing.printLabel(first,0);
        assertThatThrownBy(() -> packing.printLabel(first,0)).hasMessageContaining("打印次数");
        packing.printLabel(first,1);
        assertThat(id("SELECT print_count FROM quota_package_label WHERE label_no=?",first)).isEqualTo(2);
        assertThat(id("SELECT COUNT(*) FROM quota_package_event e JOIN quota_package_label l ON l.label_id=e.label_id WHERE l.label_no=? AND e.operator_name IS NOT NULL AND e.event_type='label_print'",first)).isEqualTo(2);
        long lastId = id("SELECT label_id FROM quota_package_label WHERE label_no=?",last);
        jdbc.update("UPDATE quota_package_label_source SET source_qty=3 WHERE label_id=?",lastId);
        assertThatThrownBy(() -> packing.terminateTask(task,null)).hasMessageContaining("合计");
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        assertThat(id("SELECT COUNT(*) FROM quota_package_event WHERE event_type='terminate_to_loose' AND label_id=?",lastId)).isZero();
        jdbc.update("UPDATE quota_package_label_source SET source_qty=2 WHERE label_id=?",lastId);
        packing.unpack(first,null);
        assertThatThrownBy(() -> packing.unpack(first,null)).hasMessageContaining("可用");
        packing.terminateTask(task,null);
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        assertThatThrownBy(() -> packing.terminateTask(task,null)).hasMessageContaining("终止");
    }

    @Test void compatibleRevisionFollowsSafetyAndConcurrentEnableAllowsOnlyOne() throws Exception {
        jdbc.update("UPDATE product SET is_quota_managed=1 WHERE product_id=?",productId);
        var v1=template(code,2);
        jdbc.update("INSERT INTO quota_safety_stock(dept_id,product_id,template_id,min_qty,max_qty,status) VALUES (?,?,?,2,10,1)",deptId,productId,v1.get("templateId"));
        var v2=template(code,2);
        assertThat(id("SELECT template_id FROM quota_safety_stock WHERE product_id=?",productId)).isEqualTo(((Number)v2.get("templateId")).longValue());
        assertThat(template(code,3)).containsEntry("safetyReviewCount",1);
        assertThat(id("SELECT status FROM quota_safety_stock WHERE product_id=?",productId)).isZero();
        assertThat((List<?>)templates.templates(Map.of("historyCode",code)).get("rows")).hasSize(3);
        templates.disableTemplate(code);
        template(code+"B",2);
        assertThatThrownBy(() -> templates.enableTemplate(code)).hasMessageContaining("已存在");
        templates.disableTemplate(code+"B");
        var seq=new java.util.concurrent.atomic.AtomicInteger();
        var attempts=concurrent(() -> templates.enableTemplate(seq.incrementAndGet()==1?code:code+"B"));
        assertThat(attempts.stream().filter(Map.class::isInstance).count()).isOne();
        assertThat(id("SELECT COUNT(*) FROM quota_package_template t JOIN quota_package_template_item i ON t.template_id=i.template_id WHERE i.product_id=? AND t.status=1 AND t.is_current=1",productId)).isOne();
    }

    @Test void partialReturnCanBePickedExactlyOnceAndKeepsHistory() throws Exception {
        var labels = packages();
        var first = delivery.confirmPicking(Map.of("requisitionNo",requisitionNo,"itemId",itemId,
                "warehouseName",sourceName,"labelNos",labels));
        String no = first.get("deliveryNo").toString();
        delivery.signDelivery(no,Map.of("labelNos",List.of(labels.get(0))));
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(delivery.availablePackageLabels(Map.of("requisitionNo",requisitionNo,"itemId",String.valueOf(itemId)))
                .get("rows").toString()).doesNotContain(labels.get(1));
        assertThat(concurrent(() -> delivery.verifyReturn(no,labels.get(1),BigDecimal.valueOf(2))).stream()
                .filter(Map.class::isInstance).count()).isOne();
        assertThat(delivery.availablePackageLabels(Map.of("requisitionNo",requisitionNo,"itemId",String.valueOf(itemId)))
                .get("rows").toString()).contains(labels.get(1)).doesNotContain(labels.get(0));
        var attempts = concurrent(() -> delivery.confirmPicking(Map.of("requisitionNo",requisitionNo,"itemId",itemId,
                "warehouseName",sourceName,"labelNos",List.of(labels.get(1)))));
        assertThat(attempts.stream().filter(Map.class::isInstance).count()).isOne();
        String next = ((Map<?,?>)attempts.stream().filter(Map.class::isInstance).findFirst().orElseThrow())
                .get("deliveryNo").toString();
        assertThatThrownBy(() -> delivery.signDelivery(no))
                .isInstanceOf(OperationalDeliveryModule.SignConflict.class);
        assertThatThrownBy(() -> delivery.signDelivery(no, Map.of("labelNos", List.of(labels.get(1)))))
                .isInstanceOf(OperationalDeliveryModule.SignConflict.class);
        delivery.signDelivery(no, Map.of("labelNos", List.of(labels.get(0))));
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        delivery.signDelivery(next);
        delivery.signDelivery(next);
        assertThat(stock(targetId)).isEqualByComparingTo("4");
        assertThat(id("SELECT COUNT(*) FROM spd_delivery_package_binding WHERE requisition_id=? AND returned=1",requisitionId)).isOne();
        assertThat(id("SELECT COUNT(*) FROM spd_delivery_package_binding WHERE requisition_id=? AND active_label_id IS NOT NULL",requisitionId)).isEqualTo(2);
        assertThat(delivery.packageLabelDetail(labels.get(1)).get("bindings").toString()).contains(no,next);
    }

    @Test void invalidSourceNeverAddsStockOrVoidsLabel() {
        var label = packages().get(0);
        long labelId = id("SELECT label_id FROM quota_package_label WHERE label_no=?",label);
        var before = stock(sourceId);
        for (int qty : List.of(1,3)) {
            jdbc.update("UPDATE quota_package_label_source SET source_qty=? WHERE label_id=?",qty,labelId);
            assertThatThrownBy(() -> packing.unpack(label,null)).hasMessageContaining("合计");
        }
        jdbc.update("UPDATE quota_package_label_source SET source_qty=2,warehouse_id=? WHERE label_id=?",targetId,labelId);
        assertThatThrownBy(() -> packing.unpack(label,null)).hasMessageContaining("库房");
        jdbc.update("DELETE FROM quota_package_label_source WHERE label_id=?",labelId);
        assertThatThrownBy(() -> packing.unpack(label,null)).hasMessageContaining("缺少来源");
        assertThat(stock(sourceId)).isEqualByComparingTo(before);
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE label_id=? AND status='available'",labelId)).isOne();
        assertThat(id("SELECT COUNT(*) FROM quota_package_event WHERE label_id=?",labelId)).isZero();
    }

    @Test void twoHistoricalVersionPackagesAndMultiPlaceholderSignExactlyOnce() throws Exception {
        List<String> labels = packages();
        Map<String, Object> result = delivery.confirmPicking(Map.of("requisitionNo", requisitionNo,
                "itemId", itemId, "warehouseName", sourceName, "labelNos", labels));
        String no = (String) result.get("deliveryNo");
        jdbc.update("UPDATE spd_delivery_order SET product_code = 'MULTI' WHERE delivery_no = ?", no);
        assertThat(concurrent(() -> delivery.signDelivery(no))).allSatisfy(r -> assertThat(r).isInstanceOf(Map.class));
        assertThat(stock(targetId)).isEqualByComparingTo("4");
        assertThat(events(no, "quota_package_delivery_sign_in")).isEqualTo(2);
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE warehouse_id = ? AND status = 'signed'", targetId)).isEqualTo(2);
        assertThat(id("SELECT COUNT(*) FROM udi_trace_code t JOIN quota_package_label l ON l.trace_code_id = t.trace_code_id WHERE l.warehouse_id = ? AND t.current_status = 'signed'", targetId)).isEqualTo(2);
        assertThat(id("SELECT COUNT(*) FROM udi_trace_event e JOIN quota_package_label l ON l.trace_code_id = e.trace_code_id WHERE l.warehouse_id = ? AND e.event_type = 'department_sign'", targetId)).isEqualTo(2);
        assertThat(id("SELECT COUNT(*) FROM inventory_event_trace_code t JOIN inventory_event e ON e.event_id = t.event_id JOIN spd_delivery_order d ON d.delivery_id = e.source_biz_id WHERE e.source_biz_type = 'spd_delivery_order' AND d.delivery_no = ?", no)).isEqualTo(2);
    }

    @Test void missingOnePackageSourceRejectsTheWholeDelivery() {
        List<String> labels = packages();
        String no = (String) delivery.confirmPicking(Map.of("requisitionNo", requisitionNo,
                "itemId", itemId, "warehouseName", sourceName, "labelNos", labels)).get("deliveryNo");
        long second = id("SELECT label_id FROM quota_package_label WHERE label_no = ?", labels.get(1));
        jdbc.update("DELETE FROM quota_package_label_source WHERE label_id = ?", second);
        assertThatThrownBy(() -> delivery.signDelivery(no)).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(targetId)).isZero();
        assertThat(status(no)).isEqualTo("picked");
        assertThat(events(no, "quota_package_delivery_sign_in")).isZero();
    }

    @Test void mismatchedTemplateSnapshotRejectsPickingBeforeAnyDeliveryWrite() {
        List<String> labels = packages();
        jdbc.update("UPDATE department_requisition_item SET quota_template_version = 2 WHERE item_id = ?", itemId);
        assertThatThrownBy(() -> delivery.confirmPicking(Map.of("requisitionNo", requisitionNo,
                "itemId", itemId, "warehouseName", sourceName, "labelNos", labels)))
                .hasMessageContaining("标签模板版本或包装规格");
        assertThat(id("SELECT COUNT(*) FROM spd_delivery_order WHERE requisition_no = ?", requisitionNo)).isZero();
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE warehouse_id = ? AND status = 'available'", sourceId)).isEqualTo(2);
    }

    private String prepareReviewAndTransferBrowserData() {
        var maker=account("termsMaker","admin");
        var reviewer=account("termsReviewer","admin");
        String tag=code.substring(3,15).toUpperCase(java.util.Locale.ROOT);
        String key="test.browser."+tag;
        var submitted=command(maker,HttpMethod.POST,"/system-config",Map.of("configType","parameter",
                "scopeType","global","scopeId","default","configKey",key,"configValue","true",
                "effectiveMode","realtime","riskLevel","high","status",1),0);
        assertThat(submitted.path("data").path("pending").asBoolean()).isTrue();
        assertThat(id("SELECT COUNT(*) FROM system_config WHERE config_key=?",key)).isZero();
        String origin="FROM_"+tag, destination="TO_"+tag;
        String product="UI-"+tag;
        jdbc.update("""
                INSERT INTO product(product_code,product_name,spec_model,category_id,unit)
                SELECT ?,'结算核验耗材','测试',category_id,'件' FROM product WHERE product_id=?
                """,product,productId);
        long item=id("SELECT product_id FROM product WHERE product_code=?",product);
        String path="/master-data/warehouses/institution-transfers";
        for (String org:List.of(origin,destination)) {
            boolean from=org.equals(origin);
            jdbc.update("INSERT INTO campus(campus_code,campus_name,institution_code) VALUES(?,?,?)",org,org,org);
            jdbc.update("""
                    INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name,manager_user_id)
                    VALUES(?,?,'中心库',?,?)
                    """,org,org,org,from?maker.id():reviewer.id());
            command(maker,HttpMethod.POST,path+"/terms",Map.of("org",org,"productCode",product,
                    "price",from?"12.333333":"15","scope",from?"campus":"institution"),0);
        }
        long from=id("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",origin);
        long to=id("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",destination);
        jdbc.update("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price) VALUES (?,?,10)",product,item);
        jdbc.update("""
                INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,available_qty)
                SELECT ?,product_id,batch_id,3 FROM inventory_batch WHERE system_batch_no=?
                """,from,product);
        long transfer=command(maker,HttpMethod.POST,path,Map.of("sourceId",from,"targetId",to,"productCode",product,
                "quantity",3,"validUntil",java.time.LocalDate.now().plusDays(2).toString()),0).path("data").asLong();
        command(reviewer,HttpMethod.PUT,path+"/"+transfer+"/approve",Map.of(),0);
        command(maker,HttpMethod.PUT,path+"/"+transfer+"/send",Map.of(),0);
        command(reviewer,HttpMethod.PUT,path+"/"+transfer+"/receive",Map.of(),0);
        assertThat(id("SELECT COUNT(*) FROM institution_transfer_settlement WHERE transfer_id=?",transfer)).isEqualTo(2);
        return tag;
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SPD_QUOTA_UI_TESTS", matches = "true")
    void businessPagesAndPackingAgainstTemporaryDatabase() throws Exception {
        assertThat(jdbc.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        var receivingApprover = account("receipt", "approver");
        String password = UUID.randomUUID().toString();
        jdbc.update("UPDATE sys_user SET password=?,status=1,deleted=0 WHERE username='admin'",
                new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(password));
        // Notifications are sent only to active reviewers at submission time.
        String reviewTag=prepareReviewAndTransferBrowserData();
        jdbc.update("""
                INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone,approval_status,status)
                VALUES (?,?,?,'配送商','测试','00000000000','approved',1)
                """,code,code,code.substring(0,18));
        jdbc.update("UPDATE product SET is_quota_managed=1,purchase_price=10,supplier_id=(SELECT supplier_id FROM supplier WHERE supplier_code=?) WHERE product_id=?",code,productId);
        jdbc.update("UPDATE warehouse SET receiving_enabled=1, dept_id=? WHERE warehouse_id=?",deptId,sourceId);
        template(code,2);
        // The handled queue is actor-specific. Include a second page to exercise sorting and export.
        Long admin = id("SELECT user_id FROM sys_user WHERE username=?", "admin");
        // Consume only this fixture's notification so unrelated login scenarios see no approval overlay.
        assertThat(jdbc.update("""
                INSERT INTO system_notice_read(user_id,notice_id)
                SELECT recipient_id,notice_id FROM system_notice WHERE recipient_id=? AND INSTR(content,?)>0
                """,admin,"test.browser."+reviewTag)).isOne();
        assertThat(receivingApprover.id()).isNotEqualTo(admin);
        for (int n=0; n<12; n++) {
            String number = "TEST-" + code + "-" + n;
            jdbc.update("""
                    INSERT INTO pending_product_application
                    (application_no,application_type,product_snapshot,approval_status,product_name,product_code,submit_by,submit_time)
                    VALUES (?,'新品准入','{}','approved',?,?,?,NOW())
                    """,number,"隔离验收商品"+n,number,admin);
            jdbc.update("""
                    INSERT INTO pending_product_approval_action
                    (application_id,approval_round,step_order,actor_id,action,from_status,to_status)
                    SELECT application_id,1,1,?,'approve','pending_step_1','approved'
                      FROM pending_product_application WHERE application_no=?
                    """,admin,number);
        }
        var root = new java.io.File(System.getProperty("user.dir")).getParentFile();
        var log = new java.io.File(root,"output/playwright/quota-business-browser.log");
        java.nio.file.Files.createDirectories(log.toPath().getParent());
        var process = new ProcessBuilder("node","node_modules/@playwright/test/cli.js","test",
                "--config=playwright.quota-isolated.config.ts").directory(root)
                .redirectErrorStream(true).redirectOutput(log);
        var env = process.environment();
        env.keySet().removeIf(k -> k.startsWith("SPD_") || k.equals("MYSQL_PWD") || k.contains("JWT_SECRET"));
        env.put("SPD_E2E_USERNAME","admin");
        env.put("SPD_E2E_PASSWORD",password);
        env.put("SPD_E2E_APPROVER_USERNAME", receivingApprover.username());
        env.put("SPD_E2E_APPROVER_PASSWORD", receivingApprover.password());
        env.put("SPD_E2E_REVIEW_TAG",reviewTag);
        env.put("SPD_E2E_PACK_TEMPLATE",code);
        env.put("SPD_E2E_PACK_WAREHOUSE",sourceName);
        env.put("VITE_API_PROXY_TARGET","http://127.0.0.1:"+port);
        Process browser = process.start();
        try {
            assertThat(browser.waitFor(12,TimeUnit.MINUTES)).as("Business browser regression timed out").isTrue();
            assertThat(browser.exitValue()).as("Check output/playwright/quota-business-browser.log").isZero();
            assertThat(id("""
                    SELECT COUNT(*) FROM system_config_review r JOIN system_config c ON c.config_key=r.config_key
                     WHERE r.config_key=? AND r.state='approved' AND r.applicant<>r.reviewer AND r.reviewer=?
                       AND c.status=1 AND c.risk_level='high' AND JSON_UNQUOTE(c.config_value)='true'
                    ""","test.browser."+reviewTag,admin)).isOne();
            assertThat(jdbc.queryForList("""
                    SELECT vote.operator_id FROM receiving_order ro
                    JOIN business_approval_vote vote
                      ON vote.document_key=CONCAT('receiving-acceptance:receiving-approval:',ro.receiving_no)
                    WHERE ro.warehouse_id=? AND ro.receiver_id=? AND ro.receiving_status='approved'
                    """, Long.class, sourceId, admin)).containsExactly(receivingApprover.id());
        } finally {
            if (browser.isAlive()) browser.destroyForcibly();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SPD_DELIVERY_UI_TESTS", matches = "true")
    void realBrowserPickingAndSigningAcrossViewports() throws Exception {
        long refundTrace = highValueAt(targetId);
        long refundWarehouse = targetId, refundProduct = productId;
        String refundCode = code;
        highValue.receiveBillingCallback(Map.of("sourceSystem","HIS","externalChargeNo",code,"uniqueCode",code,
                "deptName","配送验收科室","patientNo","fixture","quantity",1,"amount",17));
        assertThat(stock(targetId)).isEqualByComparingTo("1");
        List<Map<String, Object>> scenarios = new ArrayList<>();
        for (int width : List.of(1440, 1280, 390)) {
            for (String mode : List.of("loose", "quota_package")) {
                fixture();
                List<String> labels = mode.equals("quota_package") ? packages() : List.of();
                scenarios.add(Map.of("requisitionNo", requisitionNo, "sourceName", sourceName,
                        "targetId", targetId, "productId", productId, "mode", mode,
                        "labels", labels, "width", width, "height", width == 1280 ? 720 : 900));
            }
        }
        fixture();
        String blockedNo = pickLoose(4);
        jdbc.update("UPDATE warehouse SET status = 0 WHERE warehouse_id = ?", targetId);
        String password = UUID.randomUUID().toString();
        jdbc.update("UPDATE sys_user SET password = ?, status = 1, deleted = 0 WHERE username = 'admin'",
                new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(password));
        var projectRoot = new java.io.File(System.getProperty("user.dir")).getParentFile();
        var browserLog = new java.io.File(projectRoot, "output/playwright/delivery-browser.log");
        java.nio.file.Files.createDirectories(browserLog.toPath().getParent());
        var process = new ProcessBuilder("node", "node_modules/@playwright/test/cli.js", "test",
                "--config=playwright.delivery.config.ts")
                .directory(projectRoot)
                .redirectErrorStream(true).redirectOutput(browserLog);
        process.environment().keySet().removeIf(key -> key.startsWith("SPD_DB_")
                || key.startsWith("SPD_TEST_MYSQL_") || key.equals("MYSQL_PWD") || key.contains("JWT_SECRET"));
        process.environment().put("SPD_DELIVERY_API_URL", "http://127.0.0.1:" + port);
        process.environment().put("SPD_DELIVERY_UI_PASSWORD", password);
        process.environment().put("SPD_DELIVERY_UI_CASES", new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(scenarios));
        process.environment().put("SPD_DELIVERY_BLOCKED_NO", blockedNo);
        process.environment().put("SPD_REFUND_PRODUCT", refundCode);
        Process browser = process.start();
        try {
            assertThat(browser.waitFor(240, TimeUnit.SECONDS)).as("Browser acceptance completed within four minutes").isTrue();
            assertThat(browser.exitValue()).as("Real API Playwright acceptance").isZero();
        } finally {
            if (browser.isAlive()) browser.destroyForcibly();
        }
        for (Map<String, Object> scenario : scenarios) {
            assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(available_qty), 0) FROM inventory_balance WHERE warehouse_id = ? AND product_id = ?",
                    BigDecimal.class, scenario.get("targetId"), scenario.get("productId"))).isEqualByComparingTo("4");
            assertThat(id("SELECT COUNT(*) FROM spd_delivery_order WHERE requisition_no = ? AND status = 'signed'", scenario.get("requisitionNo"))).isEqualTo(1);
        }
        assertThat(id("SELECT SUM(available_qty) FROM inventory_balance WHERE warehouse_id=? AND product_id=?",refundWarehouse,refundProduct)).isEqualTo(2);
        assertThat(id("SELECT COUNT(*) FROM inventory_batch_trace_code WHERE trace_code_id=? AND lifecycle_status='signed'",refundTrace)).isOne();
        assertThat(id("SELECT COUNT(*) FROM inventory_event WHERE product_id=? AND event_type='his_refund_in'",refundProduct)).isOne();
        assertThat(status(blockedNo)).isEqualTo("picked");
        assertThat(stock(targetId)).isZero();
    }

    List<String> packages() {
        jdbc.update("INSERT INTO quota_package_template (template_code, template_name, version_no, is_current, status) VALUES (?, '历史验收模板', 1, 0, 0)", code);
        long template = id("SELECT template_id FROM quota_package_template WHERE template_code = ?", code);
        jdbc.update("INSERT INTO quota_package_template_item (template_id, product_id, quantity, unit) VALUES (?, ?, 2, '包')", template, productId);
        jdbc.update("UPDATE department_requisition_item SET item_type = 'quota_package', quota_template_id = ?, quota_template_version = 1, quota_package_quantity = 2, quota_package_unit = '包' WHERE item_id = ?", template, itemId);
        List<String> labels = List.of(code + "-1", code + "-2");
        for (String label : labels) {
            jdbc.update("INSERT INTO quota_package_label (label_no, template_id, warehouse_id, product_id, package_quantity, status) VALUES (?, ?, ?, ?, 2, 'available')", label, template, sourceId, productId);
            long labelId = id("SELECT label_id FROM quota_package_label WHERE label_no = ?", label);
            jdbc.update("INSERT INTO quota_package_label_source (label_id, batch_id, source_qty, unit_price, warehouse_id) VALUES (?, ?, 2, 10, ?)", labelId, batchId, sourceId);
            trace.ensureTrace(labelId);
        }
        return labels;
    }
    long warehouse(String name, String type, Long dept) {
        jdbc.update("INSERT INTO warehouse (warehouse_code, warehouse_name, warehouse_type, campus_name, dept_id) VALUES (?, ?, ?, '验收院区', ?)", name, name, type, dept);
        return id("SELECT warehouse_id FROM warehouse WHERE warehouse_code = ?", name);
    }
    long batch(String no, int qty) {
        jdbc.update("INSERT INTO inventory_batch (system_batch_no, product_id, batch_unit_price) VALUES (?, ?, 10)", no, productId);
        long batch = id("SELECT batch_id FROM inventory_batch WHERE system_batch_no = ?", no);
        jdbc.update("INSERT INTO inventory_balance (warehouse_id, product_id, batch_id, available_qty) VALUES (?, ?, ?, ?)", sourceId, productId, batch, qty);
        return batch;
    }
    long id(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }
    Map<String, Object> payload(int qty) { return Map.of("requisitionNo", requisitionNo, "itemId", itemId, "warehouseName", sourceName, "quantity", qty); }
    String pickLoose(int qty) { return (String) delivery.confirmLoosePicking(payload(qty)).get("deliveryNo"); }
    BigDecimal stock(long warehouse) { return jdbc.queryForObject("SELECT COALESCE(SUM(available_qty), 0) FROM inventory_balance WHERE warehouse_id = ? AND product_id = ?", BigDecimal.class, warehouse, productId); }
    long events(String no, String type) { return id("SELECT COUNT(*) FROM inventory_event e JOIN spd_delivery_order d ON d.delivery_id = e.source_biz_id WHERE e.source_biz_type = 'spd_delivery_order' AND d.delivery_no = ? AND e.event_type = ?", no, type); }
    String status(String no) { return jdbc.queryForObject("SELECT status FROM spd_delivery_order WHERE delivery_no = ?", String.class, no); }
    List<Object> concurrent(Callable<?> action) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2), start = new CountDownLatch(1);
        Callable<Object> task = () -> { ready.countDown(); start.await(10, TimeUnit.SECONDS); try { return action.call(); } catch (Exception e) { return e; } };
        try {
            Future<Object> first = executor.submit(task), second = executor.submit(task);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue(); start.countDown();
            return List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
        } finally { start.countDown(); executor.shutdownNow(); }
    }
}
