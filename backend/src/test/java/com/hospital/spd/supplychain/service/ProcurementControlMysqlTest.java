package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.service.ProcurementControlService.Command;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class ProcurementControlMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup(){if(database!=null)database.close();}
    @AfterEach void reset(){RequestContextHolder.resetRequestAttributes();}
    @Autowired ProcurementControlService service;
    @Autowired JdbcTemplate db;
    @Autowired com.hospital.spd.masterdata.service.ProductService catalog;
    @Autowired com.hospital.spd.masterdata.service.PurchaseStopJob stopJob;
    @Autowired PurchaseOrderService orders;
    @Autowired InventoryMovementService movements;

    @Test void stoppedCatalogRejectsManualDisableAndLaterReactivation() {
        catalog.stopPurchase(code);
        var disable = new com.hospital.spd.masterdata.ProductStatusUpdateRequest(List.of(code), 0);
        assertThatThrownBy(() -> catalog.updateHospitalProductStatus(disable)).hasMessageContaining("已停采");
        assertThat(db.queryForObject("SELECT status FROM product WHERE product_id=?", Integer.class, product)).isOne();
        movements.consumeAvailableFifo(warehouse, product, BigDecimal.valueOf(4), "department_consumption_out",
                "department_consumption", product, "停采后耗尽库存");
        stopJob.checkDepletedProducts();
        var enable = new com.hospital.spd.masterdata.ProductStatusUpdateRequest(List.of(code), 1);
        assertThatThrownBy(() -> catalog.updateHospitalProductStatus(enable)).hasMessageContaining("已停采");
        assertThat(db.queryForObject("SELECT status FROM product WHERE product_id=?", Integer.class, product)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM pending_product_application WHERE product_code=?", Integer.class, code)).isZero();
    }

    @Test void stopBlocksDirectOrderButExistingUnitsRemainUsableUntilLastIssue() {
        var dept=db.queryForObject("SELECT MIN(dept_id) FROM sys_dept WHERE deleted=0 AND status=1",Long.class);
        assertThat(dept).isNotNull();
        var item=new com.hospital.spd.supplychain.PurchaseOrderItemRequest(code,BigDecimal.ONE,"件",BigDecimal.ONE);
        var order=new com.hospital.spd.supplychain.PurchaseOrderRequest(code,"manual",null,List.of(item),dept);
        catalog.stopPurchase(code);
        var stopped=catalog.hospitalProducts(java.util.Map.of("productCode",code,"purchaseStopped","true"));
        assertThat(stopped.rows()).singleElement().satisfies(row->{
            assertThat(row).containsEntry("purchaseStopped",true);
            assertThat(row.get("purchaseStoppedAt")).isNotNull();
        });
        assertThat(catalog.hospitalProducts(java.util.Map.of("productCode",code,"purchaseStopped","false")).rows()).isEmpty();
        assertThatThrownBy(()->orders.createOrder(order)).hasMessageContaining("停采");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM purchase_order WHERE supplier_id=?",Integer.class,supplier)).isZero();
        for (int qty:List.of(3,1)) {
            movements.consumeAvailableFifo(warehouse,product,BigDecimal.valueOf(qty),"department_consumption_out",
                    "department_consumption",product,"已停采耗材继续使用");
            stopJob.checkDepletedProducts();
            assertThat(db.queryForObject("SELECT status FROM product WHERE product_id=?",Integer.class,product))
                    .isEqualTo(qty==3 ? 1 : 0);
        }
        assertThat(db.queryForObject("SELECT SUM(qty_change) FROM inventory_event WHERE batch_id=?",Integer.class,batch)).isEqualTo(-4);
        movements.receiveAvailable(warehouse,product,batch,BigDecimal.ONE,"his_refund_in","his_refund",product,"退费恢复流转");
        assertThat(db.queryForObject("SELECT status FROM product WHERE product_id=? AND purchase_stopped_at IS NOT NULL",Integer.class,product)).isOne();
        assertThatThrownBy(()->orders.createOrder(order)).hasMessageContaining("停采");
    }

    @Test void stopIsImmediateAndIdempotentButIsolatedStockPreventsDisable() {
        policy("warn");
        assertThat(catalog.stopPurchase(code)).containsEntry("disabled",false);
        assertThat(catalog.stopPurchase(code)).containsEntry("purchaseStopped",true);
        service.scan(LocalDate.now());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM purchase_demand WHERE product_id=?",Integer.class,product)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE biz_type='product' AND operation_type='stop_purchase' AND biz_id=?",Integer.class,product)).isOne();
        db.update("UPDATE inventory_balance SET available_qty=0,isolated_qty=4 WHERE product_id=?",product);
        stopJob.checkDepletedProducts();
        assertThat(db.queryForObject("SELECT status FROM product WHERE product_id=?",Integer.class,product)).isOne();
        db.update("UPDATE inventory_balance SET isolated_qty=0 WHERE product_id=?",product);
        stopJob.checkDepletedProducts();
        stopJob.checkDepletedProducts();
        assertThat(db.queryForObject("SELECT status FROM product WHERE product_id=?",Integer.class,product)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE biz_type='product' AND operation_type='auto_disable' AND biz_id=?",Integer.class,product)).isOne();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={0,3,30})
    void pendingReceiptsAlwaysProtectStoppedCatalog(int days) {
        db.update("UPDATE inventory_balance SET available_qty=0 WHERE product_id=?",product);
        db.update("INSERT INTO purchase_order(order_no,supplier_id,order_status,send_time) VALUES (?,?,'sent',NOW()-INTERVAL ? DAY)",code,supplier,days);
        db.update("""
                INSERT INTO purchase_order_item(purchase_order_id,product_id,quantity,unit,estimated_unit_price,amount,received_quantity)
                SELECT purchase_order_id,?,2,'件',1,2,1 FROM purchase_order WHERE order_no=?
                """,product,code);
        assertThat(catalog.stopPurchase(code)).containsEntry("disabled",false);
        db.update("UPDATE purchase_order_item SET received_quantity=2 WHERE product_id=?",product);
        stopJob.checkDepletedProducts();
        assertThat(db.queryForObject("SELECT status FROM product WHERE product_id=?",Integer.class,product)).isZero();
    }
    String code;
    long warehouse,product,batch,supplier;
    private void actor(long id){
        var request=new MockHttpServletRequest();
        request.setAttribute("currentUserId",id);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
    @BeforeEach void setup(){
        actor(1);
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        code=UUID.randomUUID().toString().replace("-","");
        db.update("INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone,approval_status,status) VALUES (?,?,?,'配送商','测试','00000000000','approved',1)",code,code,code.substring(0,18));
        supplier=db.queryForObject("SELECT supplier_id FROM supplier WHERE supplier_code=?",Long.class,code);
        db.update("INSERT INTO product_category(category_code,category_name,level) VALUES (?, ?,1)",code,code);
        db.update("INSERT INTO product(product_code,product_name,spec_model,category_id,unit,supplier_id) SELECT ?,?,'常规',category_id,'件',? FROM product_category WHERE category_code=?",code,code,supplier,code);
        product=db.queryForObject("SELECT product_id FROM product WHERE product_code=?",Long.class,code);
        db.update("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,'中心库','北')",code,code);
        warehouse=db.queryForObject("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",Long.class,code);
        db.update("INSERT INTO warehouse_location(warehouse_id,location_code,location_type) VALUES (?,'A','普通')",warehouse);
        db.update("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price) VALUES (?,?,10)",code,product);
        batch=db.queryForObject("SELECT batch_id FROM inventory_batch WHERE system_batch_no=?",Long.class,code);
        db.update("INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,available_qty) VALUES (?,?,?,4)",warehouse,product,batch);
    }
    Command command(long id) {return new Command(id,warehouse,code,6,12,30,"高","block",4,"急用",code,"later","A");}
    private void policy(String mode) {
        service.change(false,"rule",new Command(0,warehouse,code,6,12,30,"高",mode,4,"急用",code,"later","A"));
    }
    @Test void stagnantAtThresholdBlocksScanAndRequiresSingleUseApprovalForDirectPurchase(){
        db.update("""
            INSERT INTO inventory_event(event_no,event_type,source_biz_type,source_biz_id,warehouse_id,product_id,batch_id,qty_change,qty_after,event_time)
            VALUES (?,'purchase_in','audit',1,?,?,?,4,4,CURRENT_DATE-INTERVAL 30 DAY)
            """,code,warehouse,product,batch);
        policy("block");
        service.scan(LocalDate.now());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM purchase_demand WHERE product_id=?",Integer.class,product)).isZero();
        var qty=BigDecimal.valueOf(4);
        assertThatThrownBy(()->service.check(code,qty,warehouse)).hasMessageContaining("滞销再采购");
        policy("warn");
        assertThat(service.check(code,qty,warehouse)).singleElement().asString().contains("高 滞销再采购");
        policy("review");
        service.change(false,"stagnant",command(0));
        long id=db.queryForObject("SELECT id FROM procurement_clearance WHERE product_id=?",Long.class,product);
        assertThatThrownBy(()->service.change(false,"approve",command(id))).hasMessageContaining("自审");
        assertThatThrownBy(()->service.check(code,qty,warehouse)).hasMessageContaining("尚未审批");
        actor(2);
        service.change(false,"approve",command(id));
        actor(1);
        assertThatThrownBy(()->service.check(code,qty.add(BigDecimal.ONE),warehouse)).hasMessageContaining("尚未审批");
        assertThat(service.check(code,qty,warehouse)).isEmpty();
        assertThatThrownBy(()->service.check(code,qty,warehouse)).hasMessageContaining("尚未审批");
        assertThat(db.queryForObject("SELECT state FROM procurement_clearance WHERE id=?",String.class,id)).isEqualTo("used");
    }
    @Test void warningSkipsUnsetAndCreatesOnce(){
        LocalDate day=LocalDate.now();
        service.scan(day);
        String query="SELECT COUNT(*) FROM purchase_demand WHERE product_id=?";
        assertThat(db.queryForObject(query,Long.class,product)).isZero();
        service.change(false,"rule",command(0));
        service.scan(day);
        service.scan(day);
        assertThat(db.queryForObject(query,Long.class,product)).isOne();
    }
    @Test void shipmentRequiresApprovalAndPutawayReleasesOnce(){
        service.change(false,"urgent",command(0));
        long id=db.queryForObject("SELECT id FROM procurement_clearance WHERE product_id=?",Long.class,product);
        assertThatThrownBy(()->service.change(false,"ship",command(id))).hasMessageContaining("未批准");
        assertThatThrownBy(()->service.change(false,"approve",command(id))).hasMessageContaining("自审");
        actor(2);
        service.change(false,"approve",command(id));
        service.change(false,"ship",command(id));
        assertThatThrownBy(()->service.change(false,"ship",command(id))).hasMessageContaining("超限");
        service.change(true,"mode",command(0));
        service.receipt(warehouse,product,batch,BigDecimal.valueOf(4),supplier,"紧急配送#"+code);
        String qty="SELECT SUM(available_qty) FROM inventory_balance WHERE batch_id=?";
        assertThat(db.queryForObject(qty,BigDecimal.class,batch)).isZero();
        var part=new Command(batch,warehouse,code,6,12,30,"高","block",1,"分批",code+"-A","later","A");
        service.change(true,"allocate",part);
        assertThat(db.queryForObject(qty,BigDecimal.class,batch)).isEqualByComparingTo("1");
        assertThatThrownBy(()->service.change(true,"allocate",part)).hasMessageContaining("已处理");
        service.change(true,"complete",command(batch));
        assertThat(db.queryForObject(qty,BigDecimal.class,batch)).isEqualByComparingTo("4");
        assertThat(db.queryForObject("SELECT available_qty+locked_qty FROM inventory_balance WHERE batch_id=? AND location_id IS NULL",BigDecimal.class,batch)).isZero();
        assertThat(db.queryForObject("SELECT available_qty FROM inventory_balance WHERE batch_id=? AND location_id IS NOT NULL",BigDecimal.class,batch)).isEqualByComparingTo("4");
        assertThatThrownBy(()->service.change(true,"complete",command(batch))).hasMessageContaining("已完成");
    }

    @Autowired SlotMoveService slots;
    @Test void recommendAndMoveOnlyAvailableStockOnce() {
        service.change(true,"mode",command(0));
        service.receipt(warehouse,product,batch,BigDecimal.valueOf(4),supplier,null);
        db.update("INSERT INTO warehouse_location(warehouse_id,location_code,location_type,capacity_limit) VALUES (?,'B','普通',2),(?,'C','待上架',10)",warehouse,warehouse);
        assertThat(slots.recommend(warehouse,batch,4)).isEqualTo("A");
        service.change(true,"complete",command(batch));
        var move=new SlotMoveService.Move(warehouse,code,"A","B",2,code);
        assertThatThrownBy(()->slots.move(new SlotMoveService.Move(warehouse,code,"A","C",1,code)))
                .isInstanceOf(IllegalArgumentException.class);
        var receipt=db.queryForMap("""
                SELECT source.event_id AS outId,target.event_id AS inId
                FROM inventory_event source JOIN inventory_event target ON target.source_biz_id=source.source_biz_id
                WHERE source.batch_id=? AND target.batch_id=? AND source.event_type='warehouse_putaway_out'
                AND target.event_type='warehouse_putaway_in'
                """,batch,batch);
        db.update("INSERT INTO loose_settled_issue(event_id,settled_qty,transfer_in_event_id) VALUES(?,1,?)",
                receipt.get("outId"),receipt.get("inId"));
        db.update("UPDATE warehouse SET warehouse_type='科室库' WHERE warehouse_id=?",warehouse);
        assertThatThrownBy(()->slots.move(move)).isInstanceOf(IllegalArgumentException.class);
        db.update("UPDATE warehouse SET warehouse_type='中心库' WHERE warehouse_id=?",warehouse);
        long id=slots.move(move);
        assertThat(db.queryForObject("""
                SELECT SUM(d.qty) FROM loose_settled_delta d JOIN warehouse_location l USING(location_id)
                 WHERE d.batch_id=? AND l.location_code='B'
                """,BigDecimal.class,batch)).isEqualByComparingTo("1");
        assertThatThrownBy(()->slots.move(move)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->slots.move(new SlotMoveService.Move(warehouse,code,"A","B",1,code+"-2")))
                .hasMessageContaining("容量");
        assertThat(db.queryForList("SELECT available_qty FROM inventory_balance WHERE batch_id=? AND location_id IS NOT NULL",Integer.class,batch))
                .containsExactlyInAnyOrder(2,2);
        assertThat(db.queryForList("SELECT qty_change FROM inventory_event WHERE source_biz_type='warehouse_slot_move' AND source_biz_id=?",Integer.class,id))
                .containsExactlyInAnyOrder(-2,2);
    }
}
