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
        String qty="SELECT available_qty FROM inventory_balance WHERE batch_id=?";
        assertThat(db.queryForObject(qty,BigDecimal.class,batch)).isZero();
        service.change(true,"complete",command(batch));
        assertThat(db.queryForObject(qty,BigDecimal.class,batch)).isEqualByComparingTo("4");
        assertThatThrownBy(()->service.change(true,"complete",command(batch))).hasMessageContaining("已完成");
    }
}
