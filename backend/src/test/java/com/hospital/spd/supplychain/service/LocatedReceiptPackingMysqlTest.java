package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
@Transactional
class LocatedReceiptPackingMysqlTest {
    static IsolatedMysqlDatabase db;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        db = new IsolatedMysqlDatabase();
        db.register(registry);
    }
    @AfterAll static void cleanup() { if (db!=null) db.close(); }
    @Autowired JdbcTemplate jdbc;
    @Autowired PackingTaskService packing;
    private final String code=UUID.randomUUID().toString().replace("-","");
    private long batch,warehouse,product,template;

    private long number(String sql,Object... args) {
        return jdbc.queryForObject(sql,Long.class,args);
    }
    private long insert(String sql,Object... args) {
        jdbc.update(sql,args);
        return number("SELECT LAST_INSERT_ID()");
    }
    private void prepare() {
        long category=insert("INSERT INTO product_category(category_code,category_name,level) VALUES (?, '加工测试',1)",code);
        product=insert("""
                INSERT INTO product(product_code,product_name,spec_model,category_id,unit,purchase_price,is_chargeable,is_quota_managed)
                VALUES (?, '分货位加工','测试',?,'个',10,0,1)
                """,code,category);
        warehouse=insert("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,'中心库','加工测试院区')",code,code);
        long supplier=insert("""
                INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone,approval_status,status)
                VALUES (?,?,?,'配送商','测试','00000000000','approved',1)
                """,code,code,code.substring(0,18));
        long receipt=insert("INSERT INTO receiving_order(receiving_no,supplier_id,warehouse_id,receiving_status) VALUES (?,?,?,'approved')",code,supplier,warehouse);
        long item=insert("""
                INSERT INTO receiving_order_item(receiving_order_id,product_id,production_batch_no,quantity,unit_price,amount,qualified_quantity)
                VALUES (?,?,'LOT-A',10,10,100,10)
                """,receipt,product);
        batch=insert("""
                INSERT INTO inventory_batch(system_batch_no,product_id,production_batch_no,batch_unit_price,receiving_item_id,supplier_id)
                VALUES (?,?,'LOT-A',10,?,?)
                """,code,product,item,supplier);
        for(String slot:new String[]{"A","B"}) {
            long location=insert("INSERT INTO warehouse_location(warehouse_id,location_code,location_type) VALUES (?,?,'散货位')",warehouse,slot);
            jdbc.update("INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,location_id,available_qty) VALUES (?,?,?,?,?)",
                    warehouse,product,batch,location,slot.equals("A")?4:6);
        }
        template=insert("INSERT INTO quota_package_template(template_code,template_name) VALUES (?,'测试定数包')",code);
        jdbc.update("INSERT INTO quota_package_template_item(template_id,product_id,quantity,unit) VALUES (?,?,5,'个')",template,product);
    }

    private long task(String task) {
        return insert("""
                INSERT INTO quota_packing_task(task_no,template_id,warehouse_id,product_id,package_count,package_quantity,
                    planned_loose_qty,reserved_loose_qty,status,planning_source)
                VALUES(?,?,?,?,2,5,10,0,'need_recalculate','requisition')
                """,task,template,warehouse,product);
    }

    private void check(String slot,int available,int locked) {
        assertThat(number("""
                SELECT COUNT(*) FROM inventory_balance i JOIN warehouse_location l USING(location_id)
                 WHERE i.batch_id=? AND l.location_code=? AND i.available_qty=? AND i.locked_qty=?
                """,batch,slot,available,locked)).as(slot).isOne();
    }

    @Test void cancelThenReallocateSameReceiptAcrossTwoSlots() {
        prepare();
        String first=code+"A",second=code+"B";
        task(first);
        assertThat(packing.receivingLooseStock(code)).extracting(r->r.get("locationCode")).containsExactlyInAnyOrder("A","B");
        packing.allocateFromReceiving(first,code,BigDecimal.TEN);
        check("A",0,4);
        check("B",0,6);
        packing.cancelTask(first,null);
        check("A",4,0);
        check("B",6,0);
        assertThat(number("SELECT COUNT(*) FROM inventory_event WHERE batch_id=?",batch)).isZero();
        long task=task(second);
        packing.allocateFromReceiving(second,code,null);
        check("A",0,4);
        check("B",0,6);
        packing.confirmTask(second);
        assertThat(number("SELECT COALESCE(SUM(available_qty+locked_qty+isolated_qty+in_transit_qty),0) FROM inventory_balance WHERE batch_id=?",batch)).isZero();
        assertThat(number("SELECT COUNT(*) FROM quota_package_label WHERE product_id=? AND status='pending_print' AND package_quantity=5",product)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT SUM(source_qty) FROM quota_package_label_source WHERE batch_id=? GROUP BY label_id",Integer.class,batch)).containsExactly(5,5);
        assertThat(jdbc.queryForList("""
                SELECT e.qty_change FROM inventory_event e JOIN warehouse_location l USING(location_id)
                WHERE e.batch_id=? AND e.source_biz_id=? AND e.source_biz_type='quota_packing_task'
                  AND e.event_type='quota_pack_out' ORDER BY l.location_code
                """,Integer.class,batch,task)).containsExactly(-4,-6);
    }
}
