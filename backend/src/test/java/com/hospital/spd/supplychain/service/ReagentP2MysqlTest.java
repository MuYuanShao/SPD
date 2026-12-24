package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class ReagentP2MysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void close(){if(database!=null)database.close();}
    @Autowired JdbcTemplate db;
    @Autowired ReagentService service;
    @Autowired InventoryMovementService stock;
    @Autowired SettlementPointService settlements;
    @Autowired com.hospital.spd.supplychain.SupplyChainSupport support;
    @Autowired PlatformTransactionManager manager;
    String code,bottle;
    long warehouse,product,batch,delivery;
    private long insert(String sql,Object...args) {
        db.update(sql,args);
        return db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
    }
    @BeforeEach void fixture(){
        code=UUID.randomUUID().toString().replace("-","");
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        new TransactionTemplate(manager).executeWithoutResult(status->{
            long supplier=insert("INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone) VALUES (?,?,?,'配送商','测试','00000000000')",code,code,code.substring(0,18));
            long category=insert("INSERT INTO product_category(category_code,category_name,level) VALUES (?, ?,1)",code,code);
            product=insert("INSERT INTO product(product_code,product_name,spec_model,category_id,unit,supplier_id,first_category) VALUES (?,?,'试剂',?,'瓶',?,'试剂')",code,code,category,supplier);
            warehouse=insert("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,'二级库','北')",code,code);
            batch=insert("""
                    INSERT INTO inventory_batch(system_batch_no,product_id,supplier_id,batch_unit_price,ownership_type,settlement_mode,expire_date)
                    VALUES (?,?,?,100,'consignment','department_receipt',CURRENT_DATE+INTERVAL 3 DAY)
                    """,code,product,supplier);
            delivery=insert("""
                    INSERT INTO spd_delivery_order(delivery_no,dept_name,warehouse_name,product_code,product_name,quantity,status)
                    VALUES (?,'检验科',?,?,?,1,'signed')
                    """,code,code,code,code);
            long event=stock.receiveAvailable(warehouse,product,batch,BigDecimal.ONE,"delivery_sign_in","spd_delivery_order",delivery,"试剂签收");
            bottle="RG-"+event+"-1";
        });
    }
    private void configure(String point,boolean enabled) {
        service.execute("configure",new ReagentService.Input(code,point,BigDecimal.TEN,24,6,null,null,enabled));
        service.snapshot(batch);
        service.sign("spd_delivery_order",delivery);
    }
    private void operation(String name,String key,int amount) {
        service.execute(name,new ReagentService.Input(bottle,null,BigDecimal.valueOf(amount),0,0,"LAB01",code+key,false));
    }
    private long bills(){return db.queryForObject("SELECT COUNT(*) FROM settlement_bill_item WHERE batch_id=?",Long.class,batch);}
    @ParameterizedTest @ValueSource(strings={"sign","open","load","use"})
    void oneBillPerBottleAtSelectedPoint(String point) {
        configure(point,true);
        service.sign("spd_delivery_order",delivery);
        assertThat(bills()).isEqualTo(point.equals("sign")?1:0);
        operation("open","open",0);
        operation("open","open",0);
        assertThat(bills()).isEqualTo(point.equals("sign")||point.equals("open")?1:0);
        operation("load","load",0);
        assertThat(bills()).isEqualTo(point.equals("use")?0:1);
        operation("use","a",2);
        operation("use","a",2);
        operation("qc","b",1);
        assertThat(bills()).isOne();
        assertThat(db.queryForObject("SELECT remaining FROM reagent_bottle WHERE code=?",BigDecimal.class,bottle)).isEqualByComparingTo("7");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE batch_id=? AND qty_change<0",Long.class,batch)).isOne();
        assertThat(service.list(bottle).toString()).contains("LAB01","qcCost=10","usedCost=20");
        assertThatThrownBy(()->operation("use","c",8)).hasMessageContaining("余量不足");
        db.update("UPDATE reagent_bottle SET loaded_at=NOW()-INTERVAL 7 HOUR WHERE code=?",bottle);
        assertThatThrownBy(()->operation("use","d",1)).hasMessageContaining("过期");
    }
    @ParameterizedTest @ValueSource(strings={"sign","open"})
    void receiptConsumptionDoesNotIssueOrSettleReagentTwice(String point) {
        db.update("UPDATE product SET is_chargeable=0,is_high_value=0 WHERE product_id=?",product);
        db.update("INSERT INTO spd_warehouse_rule VALUES (?,'receipt',1,30)",warehouse);
        assertThat(DepartmentPolicyService.receipt(db,1,warehouse)).isTrue();
        configure(point,true);
        new TransactionTemplate(manager).executeWithoutResult(status->{
            assertThat(settlements.generateForSignedLooseDelivery(delivery)).isEmpty();
            DepartmentPolicyService.consumeSigned(db,support,delivery,1,warehouse,null,null,settlements);
        });
        assertThat(db.queryForObject("SELECT COUNT(*) FROM department_consumption_item WHERE batch_id=?",Long.class,batch)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE batch_id=? AND qty_change<0",Long.class,batch)).isZero();
        assertThat(bills()).isEqualTo(point.equals("sign")?1:0);
        operation("open","open",0);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE batch_id=? AND qty_change<0",Long.class,batch)).isOne();
        assertThat(bills()).isOne();
    }
    @Test void disabledLeavesOrdinaryStockAvailable() {
        configure("sign",false);
        assertThat(bills()).isZero();
        assertThat(db.queryForObject("SELECT available_qty FROM inventory_balance WHERE batch_id=?",BigDecimal.class,batch)).isEqualByComparingTo("1");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM reagent_bottle WHERE batch_id=?",Long.class,batch)).isZero();
    }
}
