package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Rule 33. Exercise SPD receipt posting without making any external HIS request. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"server.address=127.0.0.1","SPD_INTERNAL_BILLING_ENABLED=true"})
@EnabledIfEnvironmentVariable(named = "SPD_MYSQL_INTEGRATION_TESTS", matches = "true")
class InternalBillingMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase(); database.register(registry);
    }
    @AfterAll static void cleanup() { if (database != null) database.close(); }
    @Autowired JdbcTemplate jdbc;
    @Autowired BillingConflictReviewService reviews;
    @Autowired OperationalHighValueModule billing;
    String code, sourceName;
    long productId, sourceId, targetId, deptId, batchId;

    @BeforeEach void fixture() {
        code = "IB-" + UUID.randomUUID().toString().replace("-", "");
        sourceName = code;
        jdbc.update("INSERT IGNORE INTO campus (campus_code, campus_name) VALUES ('DELIVERY-TEST', '验收院区')");
        jdbc.update("INSERT INTO sys_dept (dept_code, dept_name, campus_name) VALUES (?, '配送验收科室', '验收院区')", code);
        deptId = id("SELECT dept_id FROM sys_dept WHERE dept_code = ?", code);
        jdbc.update("INSERT INTO product_category (category_code, category_name, level) VALUES (?, '验收分类', 1)", code);
        long category = id("SELECT category_id FROM product_category WHERE category_code = ?", code);
        jdbc.update("INSERT INTO product (product_code, product_name, spec_model, category_id, unit) VALUES (?, '配送验收耗材', '验收规格', ?, '个')", code, category);
        productId = id("SELECT product_id FROM product WHERE product_code = ?", code);
        sourceId = warehouse(code, "中心库", null);
        targetId = warehouse(code + "-B", "科室库", deptId);
        batchId = batch(code, 10);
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
    BigDecimal stock(long warehouse) { return jdbc.queryForObject("SELECT COALESCE(SUM(available_qty), 0) FROM inventory_balance WHERE warehouse_id = ? AND product_id = ?", BigDecimal.class, warehouse, productId); }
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
    private void settleOnDepartmentConsumption() {
        jdbc.update("""
                INSERT INTO supplier (supplier_code, supplier_name, credit_code, supplier_type, contact_name, contact_phone)
                VALUES (?, ?, ?, '配送商', '验收联系人', '13000000000')
                """, code, code, code.substring(3, 21));
        long supplier = id("SELECT supplier_id FROM supplier WHERE supplier_code = ?", code);
        jdbc.update("UPDATE inventory_batch SET supplier_id = ?, settlement_mode = 'department_consumption' WHERE batch_id = ?",
                supplier, batchId);
    }

    private void verifyPosting(long unit, int posted) {
        assertThat(stock(targetId)).isEqualByComparingTo(BigDecimal.valueOf(2 - posted));
        assertThat(id("SELECT COUNT(*) FROM high_value_charge WHERE trace_code_id=? AND status='charged'",unit)).isEqualTo(posted);
        assertThat(id("SELECT COUNT(*) FROM inventory_event_trace_code WHERE trace_code_id=?",unit)).isEqualTo(posted);
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=?",unit)).isEqualTo(posted);
    }

    @Autowired ChargeCaptureService captures;

    @Test void internalChargeUsesRetailPriceAndRollsBackIncompleteCatalog() {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute("currentUserId",1L);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",java.util.List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));
        try {
            long unit=highValueAt(targetId);
            jdbc.update("UPDATE product SET is_chargeable=0,retail_price=17.125 WHERE product_id=?",productId);
            var input=new ChargeCaptureService.Input(code.substring(3),0,"fixture",code,"",true);
            assertThatThrownBy(()->captures.charge(input)).hasMessageContaining("收费属性");
            verifyPosting(unit,0);
            assertThat(id("SELECT COUNT(*) FROM charge_capture WHERE request_key=?",input.requestKey())).isZero();
            jdbc.update("UPDATE product SET is_chargeable=1 WHERE product_id=?",productId);
            assertThat(captures.charge(input)).containsEntry("state","charged");
            assertThatThrownBy(()->captures.charge(input)).hasMessageContaining("已处理");
            verifyPosting(unit,1);
            assertThat(jdbc.queryForObject("SELECT amount FROM high_value_charge WHERE trace_code_id=? AND source_system='SPD_INTERNAL'",
                    BigDecimal.class,unit)).isEqualByComparingTo("17.13");
            assertThat(id("SELECT SUM(amount) FROM settlement_bill_item WHERE trace_code_id=?",unit)).isEqualTo(10);
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test void invalidReceiptThenSuccessAndCrossSourceReplayPostOnlyOnce() {
        long unit = highValueAt(targetId);
        billing.bindPatient(Map.of("uniqueCode",code,"patientNo","fixture"));
        verifyPosting(unit,0);
        var receipt = new HashMap<String,Object>(Map.of("sourceSystem","HIS","externalChargeNo",code,
                "uniqueCode",code,"patientNo","different","quantity",1,"amount",17));
        assertThatThrownBy(() -> billing.receiveBillingCallback(receipt))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不一致");
        verifyPosting(unit,0);
        receipt.put("patientNo","fixture");
        var result = billing.receiveBillingCallback(receipt);
        assertThat(result).containsEntry("status","charged").containsEntry("idempotent",false);
        assertThat(billing.receiveBillingCallback(receipt)).containsEntry("idempotent",true)
                .containsEntry("chargeNo",result.get("chargeNo"));
        verifyPosting(unit,1);
        receipt.put("amount",18);
        assertThatThrownBy(()->billing.receiveBillingCallback(receipt)).hasMessageContaining("不一致");
        long bill=id("SELECT settlement_id FROM settlement_bill_item WHERE trace_code_id=?",unit);
        var rules=new OperationalRules(jdbc);
        rules.guardBill(bill);
        jdbc.update("UPDATE system_config SET config_value=JSON_ARRAY('amount') WHERE config_key='billing.block_conflicts'");
        try {
            assertThatThrownBy(()->rules.guardBill(bill)).hasMessageContaining("差异");
            rules.guardBill(-1L);
            long item=id("SELECT item_id FROM settlement_bill_item WHERE trace_code_id=?",unit);
            assertThatThrownBy(()->reviews.review(item,2,"旧页面")).hasMessageContaining("变更");
            reviews.review(item,1,"核对原金额无误");
            rules.guardBill(bill);
            assertThatThrownBy(()->billing.receiveBillingCallback(receipt)).hasMessageContaining("不一致");
            assertThatThrownBy(()->rules.guardBill(bill)).hasMessageContaining("差异");
        } finally {
            jdbc.update("UPDATE system_config SET config_value=JSON_ARRAY() WHERE config_key='billing.block_conflicts'");
        }
        receipt.put("amount",17);
        receipt.put("sourceSystem","AIMS");
        receipt.put("externalChargeNo",code+"-retry");
        assertThatThrownBy(() -> billing.receiveBillingCallback(receipt)).isInstanceOf(IllegalArgumentException.class);
        verifyPosting(unit,1);
        assertThat(id("SELECT SUM(amount) FROM settlement_bill_item WHERE trace_code_id=?",unit)).isEqualTo(10);
    }
}
