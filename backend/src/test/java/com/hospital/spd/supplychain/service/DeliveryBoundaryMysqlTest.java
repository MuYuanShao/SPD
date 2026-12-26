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
class DeliveryBoundaryMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase(); database.register(registry);
    }
    @AfterAll static void cleanup() { if (database != null) database.close(); }
    @Autowired JdbcTemplate jdbc;
    @Autowired OperationalDeliveryModule delivery;
    @Autowired DeliveryHandoffService handoff;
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

    void change(String no,String action,String mode,String user) {
        handoff.save(no,new DeliveryHandoffService.Change(action,mode,"东线","BOX",user,"临时值班"));
    }
    Map<String,Object> refuse(String action) {
        return Map.of("signMode","refuse","refusalReason","包装破损","refusalAction",action);
    }
    @Test void rejectAndRepickAfterVerification() {
        String no=pickLoose(4);
        delivery.signDelivery(no,refuse("resend"));
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        assertThat(stock(targetId)).isZero();
        assertThatThrownBy(()->delivery.verifyReturn(no,"bad",BigDecimal.valueOf(4))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->pickLoose(4)).isInstanceOf(IllegalArgumentException.class);
        delivery.verifyReturn(no,code,BigDecimal.valueOf(4));
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        assertThat(pickLoose(4)).isNotEqualTo(no);
    }
    @Test void closeDoesNotReopenDemand() {
        String no=pickLoose(4);
        delivery.signDelivery(no,refuse("close"));
        delivery.verifyReturn(no,code,BigDecimal.valueOf(4));
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        assertThatThrownBy(()->pickLoose(4)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void dualAndProxy() {
        String no=pickLoose(4);
        change(no,"policy","dual",null);
        change(no,"send",null,null);
        var body=Map.<String,Object>of("boxCode","BOX","signMode","all");
        assertThatThrownBy(()->delivery.signDelivery(no,body)).hasMessageContaining("双人");
        jdbc.update("INSERT INTO sys_user(username,password,dept_id,status) VALUES(?,'disabled',?,1)",code,deptId);
        long other=id("SELECT user_id FROM sys_user WHERE username=?",code);
        change(no,"grant",null,code);
        var req=((org.springframework.web.context.request.ServletRequestAttributes)
                org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes()).getRequest();
        req.setAttribute("currentUserId",other);
        req.setAttribute("currentUsername",code);
        assertThatThrownBy(()->delivery.signDelivery(no,Map.of("boxCode","BAD"))).hasMessageContaining("箱码");
        delivery.signDelivery(no,body);
        assertThat(id("SELECT actual_signer FROM spd_delivery_order WHERE delivery_no=?",no)).isEqualTo(other);
    }
    @Test void electronicRequiresAuthenticatedAccount() {
        String no=pickLoose(4);
        change(no,"policy","electronic",null);
        jdbc.update("INSERT INTO sys_user(username,password,dept_id,status) VALUES(?,'disabled',?,0)",code,deptId);
        long signer=id("SELECT user_id FROM sys_user WHERE username=?",code);
        var request=((org.springframework.web.context.request.ServletRequestAttributes)
                org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes()).getRequest();
        request.setAttribute("currentUserId",signer);
        request.setAttribute("currentUsername",code);
        assertThatThrownBy(()->delivery.signDelivery(no,Map.of("signature",code))).hasMessageContaining("电子签名");
        jdbc.update("UPDATE sys_user SET status=1 WHERE user_id=?",signer);
        assertThatThrownBy(()->delivery.signDelivery(no,Map.of("signature","wrong"))).hasMessageContaining("电子签名");
        delivery.signDelivery(no,Map.of("signature",code,"signMode","all"));
        assertThat(id("SELECT actual_signer FROM spd_delivery_order WHERE delivery_no=?",no)).isEqualTo(signer);
        assertThat(stock(targetId)).isEqualByComparingTo("4");
    }
}
