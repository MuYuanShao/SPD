package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.*;
import com.hospital.spd.common.service.*;
import com.hospital.spd.supplychain.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Verifies migrations, direct supplier orders, rollback and concurrent final approval in disposable MySQL. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named="SPD_PHASE3_REVIEW_TESTS",matches="true")
class PurchaseDemandOrderMysqlTest {
    JdbcTemplate db; TransactionTemplate tx; PurchaseOrderService service; SupplyChainSupport support;
    long a,b,legacy; String low,high;
    @BeforeAll void database() {
        String url=System.getenv("SPD_PHASE3_REVIEW_URL");assertTrue(url.contains("/spd_phase3_review?"));
        var ds=new DriverManagerDataSource(url,"root",System.getenv("SPD_PHASE3_REVIEW_PASSWORD"));db=new JdbcTemplate(ds);
        tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        Flyway.configure().dataSource(ds).target("106").load().migrate();
        a=db.queryForObject("SELECT MIN(supplier_id) FROM supplier WHERE status=1 AND deleted=0",Long.class);
        b=db.queryForObject("SELECT MAX(supplier_id) FROM supplier WHERE status=1 AND deleted=0",Long.class);assertNotEquals(a,b);
        long product=db.queryForObject("SELECT MIN(product_id) FROM product",Long.class);
        db.update("INSERT INTO purchase_plan(plan_no,plan_status,supplier_id,product_id,planned_quantity,converted_order_no) VALUES('MIX-LEGACY','executed',?,?,1,'MIX-LEGACY-ORDER')",a,product);
        legacy=db.queryForObject("SELECT plan_id FROM purchase_plan WHERE plan_no='MIX-LEGACY'",Long.class);
        db.update("INSERT INTO purchase_order(order_no,supplier_id,order_source,order_status,total_amount) VALUES('MIX-LEGACY-ORDER',?,'plan','approved',1)",a);
        long order=db.queryForObject("SELECT purchase_order_id FROM purchase_order WHERE order_no='MIX-LEGACY-ORDER'",Long.class);
        db.update("INSERT INTO purchase_order_item(purchase_order_id,product_id,quantity,unit,estimated_unit_price,amount,received_quantity) VALUES(?,?,1,'支',1,1,0)",order,product);
        Flyway.configure().dataSource(ds).load().migrate();
        var numbers=new DocumentNumberService(db);var audit=new AuditLogService(db,OperatorContext::system);
        support=new SupplyChainSupport(numbers,audit,new InventoryMovementService(db,new InventoryEventService(db,numbers,OperatorContext::system)));
        service=new PurchaseOrderService(db,support,OperatorContext::system);
    }
    @BeforeEach void products() {
        String id=UUID.randomUUID().toString().substring(0,12);low="MIX-L-"+id;high="MIX-H-"+id;
        for(String c:List.of(low,high))db.update("INSERT INTO product(product_code,product_name,spec_model,category_id,supplier_id,unit,purchase_price,min_purchase_qty,is_high_value,is_quota_managed) VALUES(?,?,'mix',(SELECT MIN(category_id) FROM product_category),?,'支',?,1,?,?)",c,c,c.equals(low)?a:b,new BigDecimal(c.equals(low)?"2.5000":"100.0000"),c.equals(high)?1:0,c.equals(low)?1:0);
    }
    String demand() {
        String no=tx.execute(t->service.createDemand(Map.of("items",List.of(Map.of("productCode",low,"quantity",20),Map.of("productCode",high,"quantity",4))))).get("demandNo").toString();
        tx.execute(t->service.performDemandAction(no,new PurchaseOrderActionRequest("submit",null)));
        return no;
    }
    Map<String,Object> approve(String no) {
        return tx.execute(t -> service.performDemandAction(no,new PurchaseOrderActionRequest("approve",null)));
    }
    @Test void migrationPreservesLegacyIdentityAndOrder() {
        assertEquals(legacy,db.queryForObject("SELECT projection_id FROM purchase_plan_supplier WHERE plan_id=?",Long.class,legacy));
        assertEquals(legacy,db.queryForObject("SELECT plan_item_id FROM purchase_plan_item WHERE plan_id=?",Long.class,legacy));
        assertNull(db.queryForObject("SELECT estimated_unit_price FROM purchase_plan_item WHERE plan_id=?",BigDecimal.class,legacy));
        assertEquals(legacy,db.queryForObject("SELECT source_plan_id FROM purchase_order WHERE order_no='MIX-LEGACY-ORDER'",Long.class));
    }
    long warehouse() {
        String code = "W-" + UUID.randomUUID().toString().substring(0,12);
        db.update("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,receiving_enabled,campus_name) VALUES(?,?,'一级库',1,'验收院区')",code,code);
        return db.queryForObject("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",Long.class,code);
    }

    PurchaseDemandConversion line(String no, String code, long supplier, long wh, int qty, int converted) {
        long id = db.queryForObject("SELECT demand_id FROM purchase_demand JOIN product USING(product_id) WHERE demand_no=? AND product_code=?", Long.class,no,code);
        return new PurchaseDemandConversion(id,wh,supplier,BigDecimal.valueOf(qty),BigDecimal.valueOf(converted));
    }

    int convert(PurchaseDemandConversion... lines) {
        var result = tx.execute(status -> service.convertDemands(List.of(lines)));
        return ((List<?>)result.get("orderNos")).size();
    }

    @Test void approvalWaitsForManualConversionAndSplitsBySupplier() {
        String no = demand();
        long wh = warehouse();
        assertThrows(IllegalArgumentException.class, () -> convert(line(no,low,a,wh,20,0)));
        assertEquals("approved", approve(no).get("status"));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM purchase_order WHERE source_demand_no=?", Long.class,no));
        assertEquals(2,convert(line(no,low,a,wh,20,0),line(no,high,b,wh,4,0)));
        assertEquals(2L,db.queryForObject("SELECT COUNT(*) FROM purchase_order WHERE source_demand_no=? AND receiving_warehouse_id=? AND order_status='approved'",Long.class,no,wh));
        assertEquals("ordered",db.queryForObject("SELECT DISTINCT demand_status FROM purchase_demand WHERE demand_no=?",String.class,no));
    }

    @Test void mergesByProductAndSplitsByWarehouseAndPreservesRemainder() {
        String first=demand(), second=demand(), third=demand();
        approve(first); approve(second); approve(third);
        long one=warehouse(), two=warehouse();
        var partial=line(first,low,a,one,5,0);
        assertEquals(2,convert(partial,line(second,low,a,one,10,0),line(third,low,a,two,15,0)));
        assertEquals(List.of(first,second),db.queryForList("""
                SELECT d.demand_no FROM purchase_demand_conversion c
                JOIN purchase_demand d USING(demand_id) JOIN purchase_order o USING(purchase_order_id)
                WHERE o.receiving_warehouse_id=? ORDER BY c.quantity
                """,String.class,one));
        assertEquals(List.of(third),db.queryForList("""
                SELECT d.demand_no FROM purchase_demand_conversion c
                JOIN purchase_demand d USING(demand_id) JOIN purchase_order o USING(purchase_order_id)
                WHERE o.receiving_warehouse_id=?
                """,String.class,two));
        assertEquals(2L,db.queryForObject("SELECT COUNT(*) FROM purchase_order_item JOIN purchase_order USING(purchase_order_id) WHERE receiving_warehouse_id IN (?,?) AND quantity=15 AND amount=37.5",Long.class,one,two));
        assertThrows(IllegalArgumentException.class, () -> convert(partial));
        assertThrows(IllegalArgumentException.class, () -> convert(line(first,low,a,one,16,5)));
        assertEquals(1,convert(line(first,low,a,two,15,5)));
        assertEquals("approved",db.queryForObject("SELECT DISTINCT demand_status FROM purchase_demand WHERE demand_no=?",String.class,first));
        assertEquals(2L,((Number)service.listOrders(Map.of("demandNo",first)).get("total")).longValue());
    }

    @Test void missingSupplierDoesNotUndoApprovalOrCreatePartialOrders() {
        String no=demand();
        approve(no);
        db.update("UPDATE product SET supplier_id=NULL WHERE product_code=?",high);
        long wh=warehouse();
        assertThrows(IllegalArgumentException.class, () -> convert(line(no,low,a,wh,20,0),line(no,high,b,wh,4,0)));
        assertEquals("approved",db.queryForObject("SELECT DISTINCT demand_status FROM purchase_demand WHERE demand_no=?",String.class,no));
        assertEquals(0L,db.queryForObject("SELECT COUNT(*) FROM purchase_order WHERE source_demand_no=?",Long.class,no));
    }

    @Test void rejectsDuplicateSourceOrDisabledWarehouseWithoutConsumingApproval() {
        String no=demand();
        approve(no);
        long one=warehouse(), two=warehouse();
        var first=line(no,low,a,one,5,0);
        assertThrows(IllegalArgumentException.class, () -> convert(first,line(no,low,a,two,5,0)));
        db.update("UPDATE warehouse SET receiving_enabled=0 WHERE warehouse_id=?",two);
        assertThrows(IllegalArgumentException.class, () -> convert(first,line(no,high,b,two,4,0)));
        assertEquals(0L,db.queryForObject("SELECT SUM(converted_qty) FROM purchase_demand WHERE demand_no=?",Long.class,no));
        assertEquals(0L,db.queryForObject("SELECT COUNT(*) FROM purchase_order WHERE source_demand_no=?",Long.class,no));
        assertEquals(1,convert(first));
    }

    @Test void competingConversionsCannotDoubleOrder() throws Exception {
        String no=demand();
        approve(no);
        var partial=line(no,low,a,warehouse(),5,0);
        Callable<Integer> attempt = () -> {
            try { return convert(partial); }
            catch (IllegalArgumentException stale) { return 0; }
        };
        var pool=Executors.newFixedThreadPool(2);
        try {
            var first=pool.submit(attempt);
            var second=pool.submit(attempt);
            assertEquals(1,first.get(20,TimeUnit.SECONDS)+second.get(20,TimeUnit.SECONDS));
        } finally { pool.shutdownNow(); }
        assertEquals(5L,db.queryForObject("SELECT SUM(quantity) FROM purchase_demand_conversion WHERE demand_id=?",Long.class,partial.demandId()));
    }
}
