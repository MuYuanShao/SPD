package com.hospital.spd.supplychain.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.hospital.spd.masterdata.CampusSupplyGrantRequest;
import com.hospital.spd.supplychain.QuotaTemplateRequest;
import com.hospital.spd.supplychain.PackingTaskRequest;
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
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@EnabledIfEnvironmentVariable(named = "SPD_MYSQL_INTEGRATION_TESTS", matches = "true")
class DeliveryMysqlAcceptanceTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase(); database.register(registry);
    }
    @AfterAll static void cleanup() { if (database != null) database.close(); }
    @Autowired JdbcTemplate jdbc;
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
        for (int n=0;n<2;n++) jdbc.update("""
                INSERT INTO shortage_replenishment_task(task_no,dept_name,product_code,product_name,min_qty,current_qty,
                    replenish_qty,status,target_warehouse_id,product_id)
                VALUES (?, '验收科室', ?, '耗材',1,0,3,'pending_replenish',?,?)
                """,code+n,code,targetId,productId);
        String no = pickLoose(4);
        delivery.signDelivery(no);
        delivery.signDelivery(no);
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
        assertThatThrownBy(()->losses.confirm(new InventoryInstanceLossService.Request(targetId,code,"异常复盘",false)))
                .hasMessageContaining("结算");
        assertThatThrownBy(()->highValue.receiveBillingCallback(Map.of("externalChargeNo",code+"-second",
                "uniqueCode",code,"patientNo","fixture","quantity",1))).hasMessageContaining("绑定扣库");
        assertThat(stock(targetId)).isEqualByComparingTo("1");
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
                        : returns.submit(request);
            } finally { clearOperator(); }
        });
        assertThat(outcomes.stream().filter(Map.class::isInstance).count()).isOne();
        assertThat(outcomes.stream().filter(IllegalArgumentException.class::isInstance).count()).isOne();
        boolean patientBound = id("SELECT COUNT(*) FROM udi_trace_patient_binding WHERE trace_code_id=?",unit)==1;
        assertThat(stock(targetId)).isEqualByComparingTo(patientBound ? "2" : "1");
        assertThat(id("SELECT COUNT(*) FROM inventory_event_trace_code WHERE trace_code_id=?",unit))
                .isEqualTo(patientBound ? 0L : 1L);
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
        losses.confirm(new InventoryInstanceLossService.Request(sourceId,code,"已结算盘亏",false));
        assertThat(stock(sourceId)).isEqualByComparingTo("9");
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=?",traceId)).isOne();
        assertThat(id("SELECT COUNT(*) FROM inventory_event_trace_code WHERE trace_code_id=?",traceId)).isOne();
    }

    @Test void signedPackageLoss() {
        settleOnDepartmentConsumption();
        var labels = packages();
        var no = delivery.confirmPicking(Map.of("requisitionNo",requisitionNo,"itemId",itemId,
                "warehouseName",sourceName,"labelNos",labels)).get("deliveryNo").toString();
        delivery.signDelivery(no);
        financeOperator();
        var request = new InventoryInstanceLossService.Request(targetId,labels.get(0),"盘亏验收",true);
        losses.confirm(request);
        assertThatThrownBy(()->losses.confirm(request)).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(targetId)).isEqualByComparingTo("2");
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=? AND source_biz_type='inventory_instance_loss'",productId)).isOne();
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
        assertThat(stock(sourceId)).isEqualByComparingTo("9");
        assertThat(id("SELECT SUM(total_amount) FROM settlement_bill WHERE supplier_id=?",supplier)).isEqualTo(90);
        assertThatThrownBy(() -> jdbc.update("UPDATE settlement_bill_item SET quantity=-1,amount=-10 WHERE settlement_id=?",bill))
                .hasStackTraceContaining("ck_settlement_item_values_v134");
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

    @Test
    @EnabledIfEnvironmentVariable(named = "SPD_QUOTA_UI_TESTS", matches = "true")
    void businessPagesAndPackingAgainstTemporaryDatabase() throws Exception {
        assertThat(jdbc.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        var receivingApprover = account("receipt", "approver");
        String password = UUID.randomUUID().toString();
        jdbc.update("UPDATE sys_user SET password=?,status=1,deleted=0 WHERE username='admin'",
                new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(password));
        jdbc.update("""
                INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone,approval_status,status)
                VALUES (?,?,?,'配送商','测试','00000000000','approved',1)
                """,code,code,code.substring(0,18));
        jdbc.update("UPDATE product SET is_quota_managed=1,purchase_price=10,supplier_id=(SELECT supplier_id FROM supplier WHERE supplier_code=?) WHERE product_id=?",code,productId);
        jdbc.update("UPDATE warehouse SET receiving_enabled=1, dept_id=? WHERE warehouse_id=?",deptId,sourceId);
        template(code,2);
        // The handled queue is actor-specific. Include a second page to exercise sorting and export.
        Long admin = id("SELECT user_id FROM sys_user WHERE username=?", "admin");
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
        env.put("SPD_E2E_PACK_TEMPLATE",code);
        env.put("SPD_E2E_PACK_WAREHOUSE",sourceName);
        env.put("VITE_API_PROXY_TARGET","http://127.0.0.1:"+port);
        Process browser = process.start();
        try {
            assertThat(browser.waitFor(12,TimeUnit.MINUTES)).as("Business browser regression timed out").isTrue();
            assertThat(browser.exitValue()).as("Check output/playwright/quota-business-browser.log").isZero();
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
