package com.hospital.spd.supplychain.service;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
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
class PickingWaveMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase(); database.register(registry);
    }
    @AfterAll static void cleanup() { if (database != null) database.close(); }
    @Autowired JdbcTemplate jdbc;
    @Autowired OperationalDeliveryModule delivery;
    @Autowired PickingWaveService waves;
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

    @Test void summaryAllocatesByOriginalOrderAndSigningOnlySettlesBoundSource(){
        jdbc.update("UPDATE department_requisition SET approve_time=NOW()-INTERVAL 1 HOUR WHERE requisition_id=?",requisitionId);
        jdbc.update("""
                INSERT INTO shortage_replenishment_task(task_no,dept_name,product_code,product_name,min_qty,current_qty,
                    replenish_qty,status,target_warehouse_id,product_id,target_dept_id,binding_required)
                VALUES (?,?,?,'耗材',1,0,3,'pending_replenish',?,?,?,1)
                """,code,"配送验收科室",code,targetId,productId,deptId);
        waves.change("bind",new PickingWaveService.Change(code,sourceId,null));
        long bound=id("SELECT i.item_id FROM department_requisition_item i JOIN shortage_replenishment_task t ON t.task_id=i.shortage_task_id WHERE t.task_no=?",code);
        var expected=List.of(new PickingWaveService.Expected(bound,BigDecimal.valueOf(3),null),
                new PickingWaveService.Expected(itemId,BigDecimal.valueOf(4),null));
        var scan=new PickingWaveService.Scan(sourceId,code,"loose",expected,List.of(code),BigDecimal.valueOf(6));
        waves.allocate(scan);
        assertThat(stock(sourceId)).isEqualByComparingTo("4");
        assertThat(id("SELECT quantity FROM spd_delivery_order WHERE requisition_item_id=?",itemId)).isEqualTo(4);
        assertThat(id("SELECT quantity FROM spd_delivery_order WHERE requisition_item_id=?",bound)).isEqualTo(2);
        delivery.signDelivery(jdbc.queryForObject("SELECT delivery_no FROM spd_delivery_order WHERE requisition_item_id=?",String.class,itemId));
        assertThat(id("SELECT fulfilled_qty FROM shortage_replenishment_task WHERE task_no=?",code)).isZero();
        delivery.signDelivery(jdbc.queryForObject("SELECT delivery_no FROM spd_delivery_order WHERE requisition_item_id=?",String.class,bound));
        assertThat(id("SELECT fulfilled_qty FROM shortage_replenishment_task WHERE task_no=?",code)).isEqualTo(2);
        assertThatThrownBy(()->waves.allocate(scan)).isInstanceOf(IllegalArgumentException.class);
        assertThat(stock(sourceId)).isEqualByComparingTo("4");
    }

    @Test void summaryRejectsForeignClaimAndWrongScannedProduct(){
        var change=new PickingWaveService.Change(null,null,List.of(itemId));
        waves.change("create",change);
        String wave=jdbc.queryForObject("SELECT wave_no FROM department_requisition_item WHERE item_id=?",String.class,itemId);
        var expected=List.of(new PickingWaveService.Expected(itemId,BigDecimal.valueOf(4),wave));
        var scan=new PickingWaveService.Scan(sourceId,code,"loose",expected,List.of(code),BigDecimal.ONE);
        assertThatThrownBy(()->waves.allocate(scan)).hasMessageContaining("本人认领");
        waves.change("claim",change);
        var wrong=new PickingWaveService.Scan(sourceId,code,"loose",expected,List.of("wrong"),BigDecimal.ONE);
        assertThatThrownBy(()->waves.allocate(wrong)).hasMessageContaining("扫描");
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        waves.allocate(scan);
        assertThat(stock(sourceId)).isEqualByComparingTo("9");
        assertThatThrownBy(()->waves.allocate(scan)).hasMessageContaining("变化");
        assertThat(stock(sourceId)).isEqualByComparingTo("9");
    }

    @Test void onlyBoundTaskReceivesDeliveryAndOnlyOnce(){
        for(int i=0;i<2;i++) jdbc.update("""
                INSERT INTO shortage_replenishment_task(task_no,dept_name,product_code,product_name,min_qty,current_qty,
                    replenish_qty,status,target_warehouse_id,product_id,target_dept_id,binding_required)
                VALUES (?,?,?,'耗材',1,0,3,'pending_replenish',?,?,?,1)
                """,code+i,"配送验收科室",code,targetId,productId,deptId);
        delivery.signDelivery(pickLoose(4));
        assertThat(id("SELECT SUM(fulfilled_qty) FROM shortage_replenishment_task WHERE product_id=?",productId)).isZero();
        var input=new PickingWaveService.Change(code+1,sourceId,null);
        waves.change("bind",input);
        itemId=id("SELECT i.item_id FROM department_requisition_item i JOIN shortage_replenishment_task t ON t.task_id=i.shortage_task_id WHERE t.task_no=?",code+1);
        requisitionNo=jdbc.queryForObject("SELECT r.requisition_no FROM department_requisition r JOIN department_requisition_item i USING(requisition_id) WHERE i.item_id=?",String.class,itemId);
        assertThat(stock(sourceId)).isEqualByComparingTo("6");
        String no=pickLoose(3);
        delivery.signDelivery(no);
        delivery.signDelivery(no);
        assertThat(id("SELECT fulfilled_qty FROM shortage_replenishment_task WHERE task_no=?",code+0)).isZero();
        assertThat(id("SELECT fulfilled_qty FROM shortage_replenishment_task WHERE task_no=?",code+1)).isEqualTo(3);
        assertThatThrownBy(()->waves.change("bind",input)).hasMessageContaining("已绑定");
    }
    @Test void verifiedCloseReducesOnlyRefusedQuantity(){
        jdbc.update("""
                INSERT INTO shortage_replenishment_task(task_no,dept_name,product_code,product_name,min_qty,current_qty,
                    replenish_qty,status,target_warehouse_id,product_id,target_dept_id,binding_required)
                VALUES (?,?,?,'耗材',1,0,4,'pending_replenish',?,?,?,1)
                """,code,"配送验收科室",code,targetId,productId,deptId);
        jdbc.update("UPDATE department_requisition_item SET shortage_task_id=(SELECT task_id FROM shortage_replenishment_task WHERE task_no=?) WHERE item_id=?",code,itemId);
        String no=pickLoose(2);
        delivery.signDelivery(no,Map.of("signMode","refuse","refusalAction","close","refusalReason","退回"));
        assertThat(id("SELECT replenish_qty FROM shortage_replenishment_task WHERE task_no=?",code)).isEqualTo(4);
        delivery.verifyReturn(no,code,BigDecimal.valueOf(2));
        assertThat(id("SELECT replenish_qty FROM shortage_replenishment_task WHERE task_no=?",code)).isEqualTo(2);
        delivery.signDelivery(pickLoose(2));
        assertThat(id("SELECT fulfilled_qty FROM shortage_replenishment_task WHERE task_no=? AND status='closed'",code)).isEqualTo(2);
    }
    // The fixture and wave must commit before two independent worker transactions can see the same line.
    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void simultaneousOperatorsCompeteForOneLine() throws Exception {
        var items=new PickingWaveService.Change(null,null,List.of(itemId));
        waves.change("create",items);
        var start=new CyclicBarrier(2);
        var workers=Executors.newFixedThreadPool(2);
        try {
            List<Future<Long>> claims=new ArrayList<>();
            for (long user:List.of(1L,2L)) {
                claims.add(workers.submit(()->{
                    financeOperator();
                    try {
                        var attrs=(org.springframework.web.context.request.ServletRequestAttributes)
                                org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes();
                        attrs.getRequest().setAttribute("currentUserId",user);
                        attrs.getRequest().setAttribute("currentUsername","picker-"+user);
                        start.await(10,TimeUnit.SECONDS);
                        waves.change("claim",items);
                        return user;
                    } catch (IllegalArgumentException conflict) {
                        assertThat(conflict).hasMessageContaining("已认领");
                        return 0L;
                    } finally {
                        clearOperator();
                    }
                }));
            }
            long first=claims.get(0).get(20,TimeUnit.SECONDS);
            long second=claims.get(1).get(20,TimeUnit.SECONDS);
            assertThat(first==0L ^ second==0L).isTrue();
            long winner=first+second;
            assertThat(id("SELECT wave_owner FROM department_requisition_item WHERE item_id=?",itemId)).isEqualTo(winner);
            assertThat(stock(sourceId)).isEqualByComparingTo("10");
            var request=((org.springframework.web.context.request.ServletRequestAttributes)
                    org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes()).getRequest();
            request.setAttribute("currentUserId",3L-winner);
            assertThatThrownBy(()->pickLoose(2)).hasMessageContaining("本人认领");
            request.setAttribute("currentUserId",winner);
            pickLoose(2);
            assertThat(stock(sourceId)).isEqualByComparingTo("8");
            assertThat(id("SELECT COUNT(*) FROM spd_delivery_order WHERE requisition_no=?",requisitionNo)).isOne();
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10,TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void concurrentScanAndLostResponseRetryReserveOnlyOnce() throws Exception {
        var scan=new PickingWaveService.Scan(sourceId,code,"loose",
                List.of(new PickingWaveService.Expected(itemId,BigDecimal.valueOf(4),null)),List.of(code),BigDecimal.ONE);
        var pool=Executors.newFixedThreadPool(2);
        var start=new CyclicBarrier(2);
        try {
            List<Future<Integer>> results=new ArrayList<>();
            for(long user:List.of(1L,2L)) results.add(pool.submit(()->{
                financeOperator();
                try {
                    var ctx=org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes();
                    ctx.setAttribute("currentUserId",user,0);
                    ctx.setAttribute("currentUsername","picker-"+user,0);
                    start.await(10,TimeUnit.SECONDS);
                    waves.allocate(scan);
                    return 1;
                } catch(IllegalArgumentException conflict) {
                    assertThat(conflict).hasMessageContaining("变化");
                    return 0;
                } finally { clearOperator(); }
            }));
            assertThat(results.get(0).get(20,TimeUnit.SECONDS)+results.get(1).get(20,TimeUnit.SECONDS)).isOne();
            clearOperator();
            financeOperator();
            assertThatThrownBy(()->waves.allocate(scan)).hasMessageContaining("变化");
            assertThat(stock(sourceId)).isEqualByComparingTo("9");
            assertThat(id("SELECT COUNT(*) FROM spd_delivery_order WHERE requisition_no=?",requisitionNo)).isOne();
        } finally { pool.shutdownNow(); }
    }

    @Test void exclusiveClaimsDoNotReserveInventory(){
        var items=new PickingWaveService.Change(null,null,List.of(itemId));
        waves.change("create",items);
        assertThatThrownBy(()->delivery.requireWaveClaim(itemId)).hasMessageContaining("本人认领");
        assertThatThrownBy(()->pickLoose(2)).hasMessageContaining("本人认领");
        waves.change("claim",items);
        var request=((org.springframework.web.context.request.ServletRequestAttributes)
                org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes()).getRequest();
        request.setAttribute("currentUserId",2L);
        assertThatThrownBy(()->waves.change("claim",items)).hasMessageContaining("已认领");
        assertThatThrownBy(()->waves.change("release",items)).hasMessageContaining("仅本人");
        assertThatThrownBy(()->pickLoose(2)).hasMessageContaining("本人认领");
        request.setAttribute("currentUserId",1L);
        waves.change("release",items);
        request.setAttribute("currentUserId",2L);
        waves.change("claim",items);
        assertThat(stock(sourceId)).isEqualByComparingTo("10");
        pickLoose(2);
        assertThat(stock(sourceId)).isEqualByComparingTo("8");
    }
}
