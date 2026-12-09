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
    @Test void finalApprovalSplitsBySupplierAndRetainsDemandLink() {
        String no = demand();
        var result = approve(no);
        assertEquals("ordered", result.get("status"));
        assertEquals(2, ((List<?>) result.get("orderNos")).size());
        assertEquals(2L, db.queryForObject("SELECT COUNT(*) FROM purchase_order WHERE source_demand_no=? AND order_status='approved' AND source_plan_id IS NULL", Long.class, no));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM purchase_plan_demand l JOIN purchase_demand d ON d.demand_id=l.demand_id WHERE d.demand_no=?", Long.class, no));
    }

    @Test void missingSupplierRollsBackApprovalAndAllOrders() {
        db.update("UPDATE product SET supplier_id=NULL WHERE product_code=?", high);
        String no = demand();
        assertThrows(IllegalArgumentException.class, () -> approve(no));
        assertEquals("pending_review", db.queryForObject("SELECT DISTINCT demand_status FROM purchase_demand WHERE demand_no=?", String.class, no));
        assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM purchase_order WHERE source_demand_no=?", Long.class, no));
    }

    @Test void concurrentApprovalsReturnTheSameOrders() throws Exception {
        String no = demand();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> approve(no));
            var second = pool.submit(() -> approve(no));
            assertEquals(first.get(20, TimeUnit.SECONDS).get("orderNos"), second.get(20, TimeUnit.SECONDS).get("orderNos"));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(2L, db.queryForObject("SELECT COUNT(*) FROM purchase_order WHERE source_demand_no=?", Long.class, no));
    }
}
