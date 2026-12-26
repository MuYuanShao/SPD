package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS", matches="true")
class LocatedSupplierReturnMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database != null) database.close(); }
    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }
    @Autowired JdbcTemplate jdbc;
    @Autowired StockReturnService returns;

    private long id(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }
    private String key() { return UUID.randomUUID().toString().replace("-", ""); }

    private void checkBalance(long balance, int available, int locked) {
        assertThat(id("SELECT COUNT(*) FROM inventory_balance WHERE balance_id=? AND available_qty=? AND locked_qty=?",
                balance, available, locked)).isOne();
    }

    @Test void expiredSupplierReturnCancelsAndHandsOffOnlySelectedBinOnce() {
        var actor = new MockHttpServletRequest();
        actor.setAttribute("currentUserId",1L);
        actor.setAttribute("currentUsername","fixture");
        actor.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        actor.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(actor));
        String code = key();
        jdbc.update("INSERT INTO campus(campus_code,campus_name) VALUES ('RETURN-TEST','退货院区')");
        jdbc.update("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,'中心库','退货院区')",code,code);
        long warehouse=id("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",code);
        jdbc.update("INSERT INTO product_category(category_code,category_name,level) VALUES (?,'测试',1)",code);
        long category=id("SELECT category_id FROM product_category WHERE category_code=?",code);
        jdbc.update("INSERT INTO product(product_code,product_name,spec_model,category_id,unit) VALUES (?,'测试','规格',?,'支')",code,category);
        long product=id("SELECT product_id FROM product WHERE product_code=?",code);
        jdbc.update("""
                INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone)
                VALUES (?,?,?,'配送商','验收联系人','13000000000')
                """,code,code,code.substring(0,18));
        long supplier=id("SELECT supplier_id FROM supplier WHERE supplier_code=?",code);
        jdbc.update("""
                INSERT INTO inventory_batch(system_batch_no,product_id,supplier_id,batch_unit_price,ownership_type,settlement_mode,expire_date)
                VALUES (?,?,?,10,'consignment','department_consumption',CURRENT_DATE-INTERVAL 1 DAY)
                """,code,product,supplier);
        long batch=id("SELECT batch_id FROM inventory_batch WHERE system_batch_no=?",code);
        for (String slot : List.of("A","B")) {
            jdbc.update("INSERT INTO warehouse_location(warehouse_id,location_code,location_type) VALUES (?,?,'散货位')",warehouse,slot);
            jdbc.update("""
                    INSERT INTO inventory_balance(warehouse_id,location_id,product_id,batch_id,available_qty)
                    SELECT warehouse_id,location_id,?,?,5 FROM warehouse_location WHERE warehouse_id=? AND location_code=?
                    """,product,batch,warehouse,slot);
        }
        var rows=returns.candidates(warehouse,"batch",supplier,"",code);
        assertThat(rows).extracting(row -> row.get("locationCode")).containsExactly("A","B");
        long a=((Number)rows.get(0).get("id")).longValue(), b=((Number)rows.get(1).get("id")).longValue();
        var items=List.of(new StockReturnService.Selection(b,BigDecimal.valueOf(2)));
        String first=returns.submit(new StockReturnService.ReturnRequest("supplier",warehouse,null,supplier,"batch","退货",items,key()))
                .get("returnNo").toString();
        checkBalance(a,5,0);
        checkBalance(b,3,2);
        returns.cancelWarehouseReturn(first);
        checkBalance(b,5,0);
        var request=new StockReturnService.ReturnRequest("supplier",warehouse,null,supplier,"batch","退货",items,key());
        String no=returns.submit(request).get("returnNo").toString();
        assertThat(returns.submit(request)).containsEntry("returnNo",no);
        assertThat(returns.handoffItems(no).toString()).contains("B × 2");
        assertThatThrownBy(()->returns.handoff(no,List.of(new StockReturnService.Scan(code,BigDecimal.ONE))))
                .isInstanceOf(IllegalArgumentException.class);
        checkBalance(b,3,2);
        var scans=List.of(new StockReturnService.Scan(code,BigDecimal.valueOf(2)));
        returns.handoff(no,scans);
        returns.handoff(no,scans);
        checkBalance(a,5,0);
        checkBalance(b,3,0);
        assertThat(id("""
                SELECT COUNT(*) FROM inventory_event e JOIN warehouse_location l ON l.location_id=e.location_id
                WHERE e.batch_id=? AND l.location_code='B' AND e.event_type='supplier_return_out' AND e.qty_change=-2
                """,batch)).isOne();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE batch_id=?",batch)).isZero();
    }
}
