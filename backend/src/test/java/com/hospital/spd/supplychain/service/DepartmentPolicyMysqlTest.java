package com.hospital.spd.supplychain.service;

import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@org.springframework.transaction.annotation.Transactional
@EnabledIfEnvironmentVariable(named = "SPD_MYSQL_INTEGRATION_TESTS", matches = "true")
class DepartmentPolicyMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase(); database.register(registry);
    }
    @AfterAll static void cleanup() { if (database != null) database.close(); }
    @Autowired JdbcTemplate jdbc;
    @Autowired OperationalDeliveryModule delivery;
    @Autowired DepartmentPolicyService policy;
    String code, sourceName, requisitionNo;
    long productId, sourceId, targetId, otherTargetId, deptId, batchId, itemId, requisitionId;

    @BeforeEach void fixture() {
        code = "DA-" + UUID.randomUUID().toString().replace("-", "");
        financeOperator();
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

    @Test void actualDepartmentOverrideAndReceiptOnce() {
        jdbc.update("UPDATE product SET is_chargeable=0,is_high_value=0,is_quota_managed=0 WHERE product_id=?",productId);
        jdbc.update("INSERT INTO spd_dept_rule VALUES (?,'门诊',NULL,NULL,'none')",deptId);
        assertThat(DepartmentPolicyService.receipt(jdbc,deptId,targetId)).isTrue();
        assertThat(DepartmentPolicyService.receipt(jdbc,deptId+1,targetId)).isFalse();
        assertThatThrownBy(()->DepartmentPolicyService.requireSmart(jdbc,deptId,targetId)).hasMessageContaining("定期定量");
        jdbc.update("INSERT INTO spd_warehouse_rule VALUES (?,'scan',1,30)",targetId);
        assertThat(DepartmentPolicyService.receipt(jdbc,deptId,targetId)).isFalse();
        jdbc.update("UPDATE spd_warehouse_rule SET consume_mode='receipt' WHERE warehouse_id=?",targetId);
        String no=pickLoose(4);
        var partial=Map.<String,Object>of("signedQuantity",2);
        delivery.signDelivery(no,partial);
        delivery.signDelivery(no,partial);
        assertThat(id("SELECT SUM(quantity) FROM department_consumption_item i JOIN department_consumption c USING(consumption_id) WHERE c.warehouse_id=?",targetId)).isEqualTo(2);
        assertThat(stock(targetId)).isZero();
        assertThat(id("SELECT COUNT(*) FROM department_consumption WHERE dept_id=? AND warehouse_id=?",deptId,targetId)).isEqualTo(1);
    }

    @Test void limitModes() {
        jdbc.update("INSERT INTO spd_dept_rule VALUES (?,'住院',2,10,'none')",deptId);
        assertThat(DepartmentPolicyService.checkLimit(jdbc,deptId,1,BigDecimal.TEN,BigDecimal.ONE)).isNull();
        jdbc.update("UPDATE spd_dept_rule SET limit_mode='block' WHERE dept_id=?",deptId);
        assertThatThrownBy(()->DepartmentPolicyService.checkLimit(jdbc,deptId,1,BigDecimal.TEN,BigDecimal.ONE)).hasMessageContaining("超限");
        jdbc.update("UPDATE spd_dept_rule SET limit_mode='warn' WHERE dept_id=?",deptId);
        assertThat(DepartmentPolicyService.checkLimit(jdbc,deptId,1,BigDecimal.ONE,new BigDecimal("11"))).contains("超限");
        jdbc.update("UPDATE spd_dept_rule SET limit_mode='review' WHERE dept_id=?",deptId);
        assertThat(DepartmentPolicyService.checkLimit(jdbc,deptId,2,BigDecimal.TEN,BigDecimal.ONE)).contains("复核");
    }

    @Autowired com.hospital.spd.specialty.service.QuotaPackageTraceFlowService trace;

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

    private void timeout(String no) {
        jdbc.update("INSERT INTO spd_warehouse_rule VALUES (?,'inherit',2,1)",sourceId);
        jdbc.update("UPDATE spd_delivery_order SET create_time=NOW()-INTERVAL 5 MINUTE WHERE delivery_no=?",no);
        policy.checkPickingTimeouts();
        assertThat(id("SELECT COUNT(*) FROM spd_delivery_order WHERE delivery_no=? AND status='picked' AND timeout_notified_at IS NOT NULL",no)).isOne();
    }

    @Test void highValueReleaseRepickAndConsumeOnceByTrace() {
        jdbc.update("UPDATE inventory_batch SET supplier_id=(SELECT MIN(supplier_id) FROM supplier),ownership_type='consignment',settlement_mode='actual_sale' WHERE batch_id=?",batchId);
        jdbc.update("UPDATE product SET is_high_value=1 WHERE product_id=?",productId);
        jdbc.update("""
                INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,current_location,
                    current_status,risk_level,last_event_time)
                VALUES (?,?,'high_value',?,'验收耗材',?,'in_stock','normal',NOW())
                """,code,code,code,sourceName);
        long traceId = id("SELECT trace_code_id FROM udi_trace_code WHERE unique_code=?",code);
        jdbc.update("INSERT INTO inventory_batch_trace_code(batch_id,trace_code_id,receiving_item_id,current_warehouse_id,lifecycle_status) VALUES (?,?,0,?,'in_stock')",
                batchId,traceId,sourceId);
        jdbc.update("UPDATE product SET is_chargeable=0 WHERE product_id=?",productId);
        jdbc.update("UPDATE department_requisition_item SET item_type='unique_code',quantity=1 WHERE item_id=?",itemId);
        jdbc.update("INSERT INTO spd_dept_rule VALUES (?,'门诊',NULL,NULL,'none')",deptId);
        String first=(String)delivery.confirmHighValuePicking(itemId,List.of(traceId)).get("deliveryNo");
        timeout(first);
        assertThat(stock(sourceId)).isEqualByComparingTo("9");
        delivery.releaseTimeout(first,first,BigDecimal.ONE);
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        assertThat(id("SELECT COUNT(*) FROM inventory_batch_trace_code WHERE trace_code_id=? AND lifecycle_status='in_stock'",traceId)).isOne();
        String cancelNo=(String)delivery.confirmHighValuePicking(itemId,List.of(traceId)).get("deliveryNo");
        delivery.cancelPick(cancelNo,cancelNo,BigDecimal.ONE,"误拣");
        String next=(String)delivery.confirmHighValuePicking(itemId,List.of(traceId)).get("deliveryNo");
        delivery.signDelivery(next);
        delivery.signDelivery(next);
        assertThat(stock(targetId)).isZero();
        assertThat(id("SELECT COUNT(*) FROM department_consumption_item WHERE trace_code_id=?",traceId)).isOne();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=? AND source_biz_type='department_consumption_item'",traceId)).isOne();
        for (String released : List.of(first,cancelNo)) {
            assertThat(id("SELECT COUNT(*) FROM spd_delivery_reservation r JOIN spd_delivery_order d ON d.delivery_id=r.delivery_id WHERE r.trace_code_id=? AND r.status='released' AND d.delivery_no=?",traceId,released)).isOne();
        }
    }

    private long shareTarget() {
        jdbc.update("INSERT INTO sys_dept (dept_code,dept_name,campus_name) VALUES (?,'共享库归属科室','验收院区')",code+"-owner");
        long owner=id("SELECT dept_id FROM sys_dept WHERE dept_code=?",code+"-owner");
        jdbc.update("UPDATE warehouse SET dept_id=? WHERE warehouse_id=?",owner,targetId);
        jdbc.update("INSERT INTO department_warehouse_catalog(dept_id,warehouse_id,product_id,source_type) VALUES (?,?,?,'manual')",deptId,targetId,productId);
        return owner;
    }

    private void signSharedPackages() {
        jdbc.update("UPDATE inventory_batch SET supplier_id=(SELECT MIN(supplier_id) FROM supplier),ownership_type='consignment',settlement_mode='department_consumption' WHERE batch_id=?",batchId);
        jdbc.update("UPDATE product SET is_chargeable=0,is_high_value=0,is_quota_managed=1 WHERE product_id=?",productId);
        jdbc.update("INSERT INTO spd_dept_rule VALUES (?,'门诊',NULL,NULL,'none')",deptId);
        String no=(String)delivery.confirmPicking(Map.of("requisitionNo",requisitionNo,"itemId",itemId,"warehouseName",sourceName,"labelNos",packages())).get("deliveryNo");
        delivery.signDelivery(no);
    }

    @Test void sharedPackagesUseActualRecipient() {
        long owner=shareTarget();
        signSharedPackages();
        assertThat(stock(targetId)).isZero();
        assertThat(id("SELECT COUNT(*) FROM department_consumption WHERE dept_id=? AND warehouse_id=?",deptId,targetId)).isEqualTo(2);
        assertThat(id("SELECT COUNT(*) FROM department_consumption WHERE dept_id=? AND warehouse_id=?",owner,targetId)).isZero();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=? AND source_biz_type='department_consumption_item'",productId)).isEqualTo(2);
    }

    @Test void sharedTransitKeepsSignedPackagesUntilScan() {
        long owner=shareTarget();
        warehouse(code+"-T1","三级库",owner);
        warehouse(code+"-T2","三级库",owner);
        signSharedPackages();
        assertThat(stock(targetId)).isEqualByComparingTo("4");
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE product_id=? AND status='signed'",productId)).isEqualTo(2);
        assertThat(id("SELECT COUNT(*) FROM department_consumption WHERE warehouse_id=?",targetId)).isZero();
    }

    @Test void disabledSharingCannotAuthorizeDelivery() {
        shareTarget();
        jdbc.update("UPDATE department_warehouse_catalog SET status=0 WHERE warehouse_id=?",targetId);
        assertThatThrownBy(()->RequisitionRoute.lock(jdbc,requisitionNo)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void packageReleaseRepickAndConsumeOnlySignedLabels() {
        jdbc.update("UPDATE inventory_batch SET supplier_id=(SELECT MIN(supplier_id) FROM supplier),ownership_type='consignment',settlement_mode='department_consumption' WHERE batch_id=?",batchId);
        jdbc.update("UPDATE product SET is_chargeable=0,is_high_value=0,is_quota_managed=1 WHERE product_id=?",productId);
        jdbc.update("INSERT INTO spd_dept_rule VALUES (?,'门诊',NULL,NULL,'none')",deptId);
        var labels=packages();
        var body=Map.<String,Object>of("requisitionNo",requisitionNo,"itemId",itemId,"warehouseName",sourceName,"labelNos",labels);
        String no=(String)delivery.confirmPicking(body).get("deliveryNo");
        timeout(no);
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE product_id=? AND status='delivered'",productId)).isEqualTo(2);
        delivery.releaseTimeout(no,no,BigDecimal.valueOf(4));
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE product_id=? AND status='available'",productId)).isEqualTo(2);
        String cancelNo=(String)delivery.confirmPicking(body).get("deliveryNo");
        delivery.cancelPick(cancelNo,cancelNo,BigDecimal.valueOf(4),"误拣");
        String next=(String)delivery.confirmPicking(body).get("deliveryNo");
        delivery.signDelivery(next,Map.of("signMode","partial","labelNos",List.of(labels.get(0))));
        assertThat(stock(targetId)).isZero();
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE product_id=? AND status='consumed'",productId)).isOne();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=? AND source_biz_type='department_consumption_item'",productId)).isOne();
        assertThat(id("SELECT COUNT(*) FROM quota_package_label WHERE product_id=? AND status='return_pending'",productId)).isOne();
    }

    @Test void chargeableStockIsNotConsumedOnReceipt() {
        jdbc.update("UPDATE product SET is_chargeable=1 WHERE product_id=?",productId);
        jdbc.update("INSERT INTO spd_dept_rule VALUES (?,'门诊',NULL,NULL,'none')",deptId);
        delivery.signDelivery(pickLoose(4));
        assertThat(stock(targetId)).isEqualByComparingTo("4");
    }

    @Test void tertiaryTransitRemainsInStock() {
        jdbc.update("UPDATE product SET is_chargeable=0 WHERE product_id=?",productId);
        jdbc.update("INSERT INTO spd_dept_rule VALUES (?,'门诊',NULL,NULL,'none')",deptId);
        long child=warehouse(code+"-C","三级库",deptId);
        jdbc.update("UPDATE warehouse SET parent_id=? WHERE warehouse_id=?",targetId,child);
        delivery.signDelivery(pickLoose(4));
        assertThat(stock(targetId)).isEqualByComparingTo("4");
    }

    @Test void cancelBeforeHandoffRestoresStockOnceAndAllowsRepick() {
        String no=pickLoose(4);
        BigDecimal qty=BigDecimal.valueOf(4);
        assertThatThrownBy(()->delivery.cancelPick(no,"other",qty,"误拣")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->delivery.cancelPick(no,no,BigDecimal.ONE,"误拣")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->delivery.cancelPick(no,no,qty," ")).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        var other=new org.springframework.mock.web.MockHttpServletRequest();
        other.setAttribute("currentUserId",999999L);
        other.setAttribute("currentUsername","unprivileged-fixture");
        other.setAttribute("currentRoles",List.of());
        other.setAttribute("currentDataScope",4);
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(other));
        try {
            assertThatThrownBy(()->delivery.cancelPick(no,no,qty,"误拣")).hasMessageContaining("无权限");
        } finally { financeOperator(); }
        delivery.cancelPick(no,no,qty,"误拣");
        assertThatThrownBy(()->delivery.cancelPick(no,no,qty,"误拣")).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        String repick=pickLoose(4);
        jdbc.update("UPDATE spd_delivery_order SET handoff_by=1,timeout_notified_at=NOW() WHERE delivery_no=?",repick);
        assertThatThrownBy(()->delivery.cancelPick(repick,repick,qty,"误拣")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->delivery.releaseTimeout(repick,repick,qty)).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
    }

    @Test void timeoutRemindsBothAndOnlyManualReleaseRestoresStock() {
        jdbc.update("INSERT INTO spd_warehouse_rule VALUES (?,'inherit',2,1)",sourceId);
        String no=pickLoose(4);
        jdbc.update("UPDATE spd_delivery_order SET create_time=NOW()-INTERVAL 5 MINUTE WHERE delivery_no=?",no);
        policy.checkPickingTimeouts();
        policy.checkPickingTimeouts();
        assertThat(id("SELECT COUNT(*) FROM system_notice WHERE title='拣货超时' AND content LIKE ? AND recipient_id IN(1,2)","%"+no+"%")).isEqualTo(2);
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        delivery.releaseTimeout(no,no,BigDecimal.valueOf(4));
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        assertThat(id("SELECT released_by FROM spd_delivery_order WHERE delivery_no=?",no)).isEqualTo(1);
    }
}
