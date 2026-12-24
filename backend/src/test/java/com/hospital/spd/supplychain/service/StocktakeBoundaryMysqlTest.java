package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.StocktakingItemsUpdateRequest;
import com.hospital.spd.supplychain.StocktakingSheetRequest;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Each service invocation owns its transaction so failed inventory writes must really roll back. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS", matches="true")
class StocktakeBoundaryMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database != null) database.close(); }
    @Autowired JdbcTemplate db;
    @Autowired InventoryService inventory;
    @Autowired InventoryMovementService movement;
    @Autowired OperationalHighValueModule billing;
    record Stock(long warehouse,long product,long batch) {}
    String key,no;
    long category,item;
    Stock counted;

    long value(String sql,Object... args) { return db.queryForObject(sql,Long.class,args); }
    long warehouse(String code) {
        db.update("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,'中心库','盘点院区')",code,code);
        return value("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",code);
    }
    Stock stock(long warehouse,String code,boolean chargeable) {
        db.update("""
                INSERT INTO product(product_code,product_name,spec_model,category_id,unit,purchase_price,is_chargeable)
                VALUES (?,?,'测试',?,'件',10,?)
                """,code,code,category,chargeable);
        long product=value("SELECT product_id FROM product WHERE product_code=?",code);
        db.update("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price) VALUES (?,?,10)",code,product);
        return new Stock(warehouse,product,value("SELECT batch_id FROM inventory_batch WHERE system_batch_no=?",code));
    }
    void receive(Stock row,int quantity) {
        movement.receiveAvailable(row.warehouse,row.product,row.batch,BigDecimal.valueOf(quantity),
                "warehouse_transfer_in","stocktake_test",row.batch,"盘点边界测试入库");
    }
    long available(Stock row) {
        return value("SELECT SUM(available_qty) FROM inventory_balance WHERE warehouse_id=? AND batch_id=?",row.warehouse,row.batch);
    }
    @BeforeEach void fixture() {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        key=UUID.randomUUID().toString().replace("-","");
        db.update("INSERT INTO product_category(category_code,category_name,level) VALUES (?, ?,1)",key,key);
        category=value("SELECT category_id FROM product_category WHERE category_code=?",key);
        counted=stock(warehouse(key),key,false);
        db.update("""
                INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone)
                VALUES (?,?,?,'配送商','验收联系人','13000000000')
                """,key,key,key.substring(3,21));
        db.update("""
                UPDATE inventory_batch SET supplier_id=(SELECT supplier_id FROM supplier WHERE supplier_code=?),
                    ownership_type='consignment',settlement_mode='department_consumption' WHERE batch_id=?
                """,key,counted.batch);
        receive(counted,10);
    }
    void create(String scope) {
        var request=new StocktakingSheetRequest(counted.warehouse,null,List.of(scope),false,key,false);
        no=(String)inventory.createStocktakingSheet(request).get("stocktakingNo");
        assertThat(inventory.createStocktakingSheet(request).get("stocktakingNo")).isEqualTo(no);
        item=value("""
                SELECT i.item_id FROM inventory_stocktaking s JOIN inventory_stocktaking_item i USING(stocktaking_id)
                 WHERE s.stocktaking_no=? AND s.status='draft' AND i.product_id=? AND i.system_qty=10
                """,no,counted.product);
    }
    void submit(int actual,String type) { submit(actual,type,"department"); }
    void submit(int actual,String type,String owner) {
        var line=new StocktakingItemsUpdateRequest.Item(item,BigDecimal.valueOf(actual),owner,"复核实盘差异",type);
        assertThat(inventory.submitStocktaking(no,new StocktakingItemsUpdateRequest(1,List.of(line))))
                .containsEntry("status","pending");
    }
    void approve() {
        assertThat(inventory.approveStocktaking(no,1)).containsEntry("status","approved");
        assertThatThrownBy(()->inventory.approveStocktaking(no,1)).isInstanceOf(IllegalArgumentException.class);
    }
    long events(String type) {
        return value("SELECT COUNT(*) FROM inventory_event WHERE warehouse_id=? AND product_id=? AND event_type=?",
                counted.warehouse,counted.product,type);
    }
    @ParameterizedTest
    @ValueSource(ints={2,3})
    void settledPortionNotChargedAgain(int paid) {
        var origin=stock(warehouse(key+"S"),key+"S",false);
        receive(origin,paid);
        db.update("""
            INSERT INTO loose_settled_issue(event_id,settled_qty,transfer_in_event_id)
            SELECT a.event_id,?,b.event_id FROM inventory_event a CROSS JOIN inventory_event b
            WHERE a.batch_id=? AND b.batch_id=?
            """,paid,origin.batch,counted.batch);
        create("nonChargeable");
        submit(7,null,"hospital");
        approve();
        assertThat(value("SELECT COALESCE(SUM(quantity),0) FROM settlement_bill_item WHERE source_biz_type='stocktaking_loss' AND product_id=?",counted.product)).isEqualTo(3-paid);
        assertThat(value("SELECT SUM(qty) FROM loose_settled_delta WHERE batch_id=?",counted.batch)).isZero();
    }
    @ParameterizedTest
    @ValueSource(strings={"hospital","department","supplier"})
    void lossPostsOnceAndOnlyHospitalOrDepartmentCompensates(String owner) {
        create("nonChargeable");
        submit(7,null,owner);
        assertThat(available(counted)).isEqualTo(10);
        assertThat(events("stocktaking_loss")).isZero();
        approve();
        assertThat(available(counted)).isEqualTo(7);
        assertThat(events("stocktaking_loss")).isOne();
        assertThat(value("SELECT COUNT(*) FROM inventory_stocktaking_item WHERE item_id=? AND responsibility=? AND variance_reason='复核实盘差异' AND diff_qty=-3",item,owner)).isOne();
        var lines=db.queryForList("""
                SELECT i.quantity,i.amount FROM inventory_event e JOIN settlement_bill_item i ON i.source_biz_id=e.event_id
                 WHERE i.source_biz_type='stocktaking_loss' AND e.event_type='stocktaking_loss' AND e.product_id=?
                """,counted.product);
        if ("supplier".equals(owner)) assertThat(lines).isEmpty();
        else {
            assertThat(lines).hasSize(1);
            assertThat((BigDecimal)lines.get(0).get("quantity")).isEqualByComparingTo("3");
            assertThat((BigDecimal)lines.get(0).get("amount")).isEqualByComparingTo("30");
        }
    }
    @Test void sixPlacePriceRoundsOnlyTheLineAmount() {
        db.update("UPDATE inventory_batch SET batch_unit_price=0.335555 WHERE batch_id=?",counted.batch);
        create("nonChargeable");
        submit(7,null,"hospital");
        approve();
        var line=db.queryForMap("SELECT unit_price,amount FROM settlement_bill_item WHERE product_id=? AND source_biz_type='stocktaking_loss'",counted.product);
        assertThat((BigDecimal)line.get("unit_price")).isEqualByComparingTo("0.335555");
        assertThat((BigDecimal)line.get("amount")).isEqualByComparingTo("1.01");
    }

    @Test void unknownProfitQuarantinedOnce() {
        create("nonChargeable");
        submit(13,"unknown");
        assertThat(value("SELECT COUNT(*) FROM stocktaking_quarantine WHERE item_id=?",item)).isZero();
        approve();
        assertThat(value("SELECT quantity FROM stocktaking_quarantine WHERE item_id=?",item)).isEqualTo(3);
        assertThat(events("stocktaking_profit")).isZero();
        assertThat(available(counted)).isEqualTo(10);
        receive(counted,1);
        assertThat(available(counted)).isEqualTo(11);
    }
    @Test void dynamicAllowsMovementButRejectsStaleApproval() {
        create("nonChargeable");
        submit(8,null);
        receive(counted,1);
        assertThatThrownBy(()->inventory.approveStocktaking(no,1)).hasMessageContaining("库存已发生变化");
        assertThat(value("SELECT COUNT(*) FROM inventory_stocktaking WHERE stocktaking_no=? AND status='pending'",no)).isOne();
        assertThat(events("stocktaking_loss")).isZero();
        assertThat(available(counted)).isEqualTo(11);
    }
    @Test void correctionPostsOnlyAfterApproval() {
        create("nonChargeable");
        submit(12,"correction");
        assertThat(available(counted)).isEqualTo(10);
        approve();
        assertThat(events("stocktaking_profit")).isOne();
        assertThat(available(counted)).isEqualTo(12);
        assertThat(value("SELECT COUNT(*) FROM stocktaking_quarantine WHERE item_id=?",item)).isZero();
    }

    @Test void billingRemovesOnlyTheConsumedScanAndReplayCannotRemoveAnother() {
        db.update("UPDATE product SET is_high_value=1,is_chargeable=1 WHERE product_id=?",counted.product);
        db.update("UPDATE inventory_batch SET settlement_mode='actual_sale' WHERE batch_id=?",counted.batch);
        for (int n=0;n<10;n++) {
            String unique=key+n;
            db.update("""
                    INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,current_location,
                          current_status,risk_level,last_event_time)
                    VALUES (?,?,'high_value',?,'验收耗材',?,'signed','normal',NOW())
                    ""","U"+unique,unique,key,key);
            db.update("""
                    INSERT INTO inventory_batch_trace_code(batch_id,trace_code_id,receiving_item_id,current_warehouse_id,lifecycle_status)
                    SELECT ?,trace_code_id,0,?,'signed' FROM udi_trace_code WHERE unique_code=?
                    """,counted.batch,counted.warehouse,unique);
        }
        create("highValue");
        for (int n=0;n<10;n++) inventory.scanStocktaking(no,key+n,1);
        var payload=Map.<String,Object>of("externalChargeNo",key,"uniqueCode",key+"3","patientNo","fixture",
                "deptName","盘点科室","quantity",1,"sourceSystem","HIS");
        billing.receiveBillingCallback(payload);
        assertThat(billing.receiveBillingCallback(payload)).containsEntry("idempotent",true);
        assertThat(available(counted)).isEqualTo(9);
        assertThat(value("""
                SELECT COUNT(*) FROM stocktaking_consumption c JOIN udi_trace_code t USING(trace_code_id)
                  JOIN inventory_event e USING(event_id) WHERE c.item_id=? AND c.quantity=1 AND t.unique_code=?
                  AND e.event_type='high_value_billing_deduct'
                """,item,key+"3")).isOne();
        assertThat(value("SELECT COUNT(*) FROM inventory_stocktaking_scan WHERE item_id=? AND revoked_at IS NULL",item)).isEqualTo(9);
        assertThat(value("SELECT COUNT(*) FROM inventory_stocktaking_item WHERE item_id=? AND system_qty=9 AND actual_qty=9 AND diff_qty=0",item)).isOne();
        submit(9,null);
        approve();
        assertThat(events("stocktaking_loss")).isZero();
        assertThat(available(counted)).isEqualTo(9);
    }
}
