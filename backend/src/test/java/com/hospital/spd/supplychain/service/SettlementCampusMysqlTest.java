package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class SettlementCampusMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void close() { if (database!=null) database.close(); }
    @Autowired JdbcTemplate db;
    @Autowired SettlementPointService settlements;

    long insert(String sql,Object... args) {
        db.update(sql,args);
        return db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
    }

    @Test @Transactional
    void distinctCampusSourcesSplitMergeAndFreezeHistory() {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        String key=UUID.randomUUID().toString().replace("-","");
        long supplier=insert("INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone) VALUES (?,?,?,'配送商','测试','00000000000')",key,key,key.substring(0,18));
        long category=insert("INSERT INTO product_category(category_code,category_name,level) VALUES (?,?,1)",key,key);
        long product=insert("INSERT INTO product(product_code,product_name,spec_model,category_id,unit) VALUES (?,?,'常规',?,'件')",key,key,category);
        long dept=insert("INSERT INTO sys_dept(dept_code,dept_name,campus_name) VALUES (?,?,'采购区')",key,key);
        long order=insert("INSERT INTO purchase_order(order_no,supplier_id,dept_id,total_amount) VALUES (?,?,?,20)",key,supplier,dept);
        long trigger=insert("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,'科室库','触发区')",key,key);
        var batches=new ArrayList<Long>();
        for (String name : List.of("东","西")) {
            String no=key+name;
            long wh=insert("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,'中心库',?)",no,no,name);
            long receipt=insert("INSERT INTO receiving_order(receiving_no,supplier_id,warehouse_id,purchase_order_id) VALUES (?,?,?,?)",no,supplier,wh,order);
            batches.add(insert("""
                    INSERT INTO inventory_batch(system_batch_no,product_id,receiving_order_id,supplier_id,batch_unit_price,
                    ownership_type,settlement_mode) VALUES (?,?,?,?,10,'hospital_owned','department_consumption')
                    """,no,product,receipt,supplier));
        }
        int index=0;
        for (String basis : List.of("receipt","receipt","purchase","trigger")) {
            String mode=index++==0?"combined":"campus";
            db.update("UPDATE system_config SET config_value=JSON_QUOTE(?) WHERE config_key='settlement.campus_basis'",basis);
            db.update("UPDATE system_config SET config_value=JSON_QUOTE(?) WHERE config_key='settlement.campus_grouping'",mode);
            long consumption=insert("""
                    INSERT INTO department_consumption(consumption_no,dept_id,warehouse_id,consumption_type,status)
                    VALUES (?,?,?,'manual','confirmed')
                    """,key+index,dept,trigger);
            for(long batch:batches) insert("""
                    INSERT INTO department_consumption_item(consumption_id,product_id,batch_id,quantity,unit_price,amount)
                    VALUES (?,?,?,1,10,10)
                    """,consumption,product,batch);
            var bills=settlements.generateForConsumption(consumption);
            assertThat(bills).hasSize(index==2?2:1);
            assertThat(settlements.generateForConsumption(consumption)).isEmpty();
            var campuses=db.queryForList("""
                    SELECT i.settlement_campus FROM settlement_bill_item i JOIN department_consumption_item c
                      ON c.item_id=i.source_biz_id WHERE c.consumption_id=? AND i.attribution_basis=?
                       AND i.source_biz_type='department_consumption_item'
                    """,String.class,consumption,basis);
            if (basis.equals("receipt")) assertThat(campuses).containsExactlyInAnyOrder("东","西");
            else assertThat(campuses).hasSize(2).containsOnly(basis.equals("purchase")?"采购区":"触发区");
        }
        assertThat(db.queryForList("SELECT campus_name FROM invoice_campus_payable WHERE supplier_id=?",String.class,supplier))
                .containsExactlyInAnyOrder("东","西","东","西","采购区","触发区");
    }
}
