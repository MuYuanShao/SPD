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
import com.hospital.spd.supplychain.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class ReceivingBoundaryMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup(){if(database!=null)database.close();}
    @AfterEach void reset(){RequestContextHolder.resetRequestAttributes();}
    @Autowired ProcurementControlService service;
    @Autowired JdbcTemplate db;
    String code;
    long warehouse,product,supplier;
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
        db.update("UPDATE warehouse SET receiving_enabled=1 WHERE warehouse_id=?",warehouse);
        db.update("UPDATE product SET purchase_price=12 WHERE product_id=?",product);
        service.change(false,"urgent",command(0));
        long id=db.queryForObject("SELECT id FROM procurement_clearance WHERE product_id=?",Long.class,product);
        actor(2);
        service.change(false,"approve",command(id));
        service.change(false,"ship",command(id));
        reset();
    }
    Command command(long id) {return new Command(id,warehouse,code,6,12,30,"高","block",4,"急用",code,"later","A");}
    @Autowired ReceivingOrderService receiving;
    ReceivingItemRequest line(String lot,int good,int bad){
        return new ReceivingItemRequest(code,lot,"",LocalDate.now().minusDays(2).toString(),LocalDate.now().plusMonths(2).toString(),
                BigDecimal.valueOf(good+bad),BigDecimal.valueOf(good),BigDecimal.valueOf(bad));
    }
    String draft(ReceivingItemRequest... items){
        return receiving.create(new ReceivingOrderRequest("temporary",null,supplier,null,code,null,"normal",false,
                "紧急配送#"+code,List.of(items))).get("receivingNo").toString();
    }
    void approve(String no){
        receiving.action(no,new ReceivingActionRequest("approve","验收"));
    }
    long count(String query){return db.queryForObject(query,Long.class,product);}
    @Test void separateAcceptanceDoesNotPostStockUntilExplicitPost() {
        actor(1);
        service.change(true,"separate",command(0));
        String no=draft(line("A",3,1));
        assertThatThrownBy(()->approve(no)).hasMessageContaining("无权审批");
        reset(); // Same system approval fixture as the other receiving scenarios.
        approve(no);
        assertThat(count("SELECT COUNT(*) FROM inventory_batch WHERE product_id=?")).isZero();
        assertThatThrownBy(()->approve(no)).isInstanceOf(IllegalArgumentException.class);
        var post=new ReceivingActionRequest("post","入库");
        receiving.action(no,post);
        assertThatThrownBy(()->receiving.action(no,post)).isInstanceOf(IllegalArgumentException.class);
        assertThat(count("SELECT SUM(available_qty) FROM inventory_balance WHERE product_id=?")).isEqualTo(3);
        long item=count("SELECT item_id FROM receiving_order_item WHERE product_id=?");
        actor(1);
        service.change(true,"closed",command(item));
        assertThatThrownBy(()->service.change(true,"repool",command(item))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void rejectedLineReturnsToPoolOnce() {
        String no=draft(line("A",2,2));
        approve(no);
        long item=count("SELECT item_id FROM receiving_order_item WHERE product_id=?");
        actor(1);
        service.change(true,"repool",command(item));
        assertThat(count("SELECT SUM(quantity) FROM purchase_demand WHERE product_id=?")).isEqualTo(2);
        assertThatThrownBy(()->service.change(true,"redeliver",command(item))).hasMessageContaining("已经处理");
    }
    @Test void bothDeliveryDocumentsSurvivePartialRejectionAndReplay() {
        var items=List.of(line("A",1,1),line("B",2,0));
        var request=new ReceivingOrderRequest("temporary",null,supplier,null,code,null,"normal",false,
                "紧急配送#"+code,items,false,"DN"+code,"OR"+code,new BigDecimal("60.00"),new BigDecimal("48.00"));
        String no=receiving.create(request).get("receivingNo").toString();
        assertThat(((Map<?,?>)receiving.detail(no).get("order")).get("postedAmount")).isNull();
        approve(no);
        assertThatThrownBy(()->approve(no)).isInstanceOf(IllegalArgumentException.class);
        for(String ref:List.of("DN"+code,"OR"+code)) {
            var page=receiving.list(Map.of("receivingNo",ref));
            var rows=(List<?>)page.get("rows");
            assertThat(rows).hasSize(1);
            assertThat(((Map<?,?>)rows.get(0)).get("receivingNo")).isEqualTo(no);
        }
        var order=(Map<?,?>)receiving.detail(no,Map.of("size","1")).get("order");
        assertThat(order.get("deliveryNoteNo")).isEqualTo("DN"+code);
        assertThat(order.get("originalNoteNo")).isEqualTo("OR"+code);
        assertThat(order.get("originalNoteAmount")).isEqualTo("60.00");
        assertThat(order.get("shipmentAmount")).isEqualTo("48.00");
        assertThat((BigDecimal)order.get("postedAmount")).isEqualByComparingTo("36");
    }

    @Test void multipleLotsPartialRejectionAndReplay(){
        String no=draft(line("A",1,1),line("B",2,0));
        approve(no);
        assertThat(count("SELECT COUNT(*) FROM inventory_batch WHERE product_id=?")).isEqualTo(2);
        assertThat(count("SELECT SUM(available_qty) FROM inventory_balance WHERE product_id=?")).isEqualTo(3);
        assertThat(count("SELECT SUM(received_quantity) FROM purchase_order_item WHERE product_id=?")).isEqualTo(3);
        assertThat(count("SELECT SUM(quantity) FROM purchase_order_item WHERE product_id=?")).isEqualTo(3);
        assertThat(db.queryForObject("""
                SELECT po.total_amount FROM receiving_order ro JOIN purchase_order po ON po.purchase_order_id=ro.purchase_order_id
                 WHERE ro.receiving_no=? AND po.order_status='closed' AND po.order_source='urgent'
                """,BigDecimal.class,no)).isEqualByComparingTo("36");
        assertThat(db.queryForObject("SELECT rejected_qty FROM procurement_dispatch WHERE reference_no=?",Long.class,code)).isOne();
        assertThatThrownBy(()->approve(no)).isInstanceOf(IllegalArgumentException.class);
        String another=draft(line("C",1,0));
        assertThatThrownBy(()->approve(another)).hasMessageContaining("剩余数量");
        assertThat(count("SELECT COUNT(*) FROM purchase_order_item WHERE product_id=?")).isOne();
        assertThat(count("SELECT COUNT(*) FROM inventory_batch WHERE product_id=?")).isEqualTo(2);
    }
    @Test void explicitRefusalClosesDispatchEvenWhenDraftWasQualified(){
        String no=draft(line("A",2,0),line("B",2,0));
        receiving.action(no,new ReceivingActionRequest("reject","包装破损"));
        assertThat(db.queryForObject("SELECT remark FROM receiving_order WHERE receiving_no=?",String.class,no)).isEqualTo("紧急配送#"+code);
        assertThat(db.queryForObject("SELECT rejected_qty FROM procurement_dispatch WHERE reference_no=?",Long.class,code)).isEqualTo(4);
        assertThatThrownBy(()->approve(draft(line("C",1,0)))).hasMessageContaining("剩余数量");
        assertThat(count("SELECT COUNT(*) FROM purchase_order_item WHERE product_id=?")).isZero();
        assertThat(count("SELECT COUNT(*) FROM inventory_batch WHERE product_id=?")).isZero();
    }
    @Test void allRejectedHasNoOrderOrInventory(){
        approve(draft(line("A",0,4)));
        assertThat(count("SELECT COUNT(*) FROM purchase_order_item WHERE product_id=?")).isZero();
        assertThat(count("SELECT COUNT(*) FROM inventory_batch WHERE product_id=?")).isZero();
        assertThat(db.queryForObject("SELECT rejected_qty FROM procurement_dispatch WHERE reference_no=?",Long.class,code)).isEqualTo(4);
    }
    @Test void oversizedRejectionRollsBackQualifiedStockAndDispatch(){
        assertThatThrownBy(()->approve(draft(line("A",2,3)))).hasMessageContaining("剩余数量");
        assertThat(count("SELECT COUNT(*) FROM inventory_batch WHERE product_id=?")).isZero();
        assertThat(count("SELECT received FROM procurement_clearance WHERE product_id=?")).isZero();
        approve(draft(line("A",2,0)));
        approve(draft(line("B",2,0)));
        assertThat(count("SELECT SUM(received_quantity) FROM purchase_order_item WHERE product_id=?")).isEqualTo(4);
    }
}
