package com.hospital.spd.supplychain.service;

import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@org.springframework.transaction.annotation.Transactional
@EnabledIfEnvironmentVariable(named = "SPD_MYSQL_INTEGRATION_TESTS", matches = "true")
class ReplenishBoundaryMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase(); database.register(registry);
    }
    @AfterAll static void cleanup() { if (database != null) database.close(); }
    @Autowired JdbcTemplate jdbc;
    @Autowired OperationalShortageModule shortage;
    @Autowired ReplenishRuleService rules;
    String code=UUID.randomUUID().toString().replace("-","");
    long dept,owner,warehouse,product;
    long insert(String sql,Object...args){
        jdbc.update(sql,args);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
    }
    @BeforeEach void setup() {
        dept=insert("INSERT INTO sys_dept(dept_code,dept_name) VALUES (?,?)",code,code);
        owner=insert("INSERT INTO sys_dept(dept_code,dept_name) VALUES (?,?)",code+"B",code+"B");
        warehouse=insert("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name,dept_id) VALUES (?,?,'科室库','北',?)",code,code,owner);
        long category=insert("INSERT INTO product_category(category_code,category_name,level) VALUES (?,?,1)",code,code);
        product=insert("INSERT INTO product(product_code,product_name,spec_model,category_id,unit) VALUES (?,?,'普通',?,'个')",code,code,category);
        jdbc.update("INSERT INTO department_warehouse_catalog(dept_id,warehouse_id,product_id,source_type) VALUES (?,?,?,'manual')",dept,warehouse,product);
    }
    Map<String,Object> task(String name,int qty){
        Map<String,Object> body=new HashMap<>(Map.of("deptName",name,"warehouseName",code,"productCode",code,"minQty",1));
        if(qty>0)body.put("replenishQty",qty);
        return shortage.generateShortage(body);
    }
    void rule(long department,String method,String confirmation){
        rules.save(new ReplenishRuleService.Rule(department,warehouse,code,method,confirmation,5,7));
    }
    @Test void sharedWarehouseConfirmationAndLock(){
        rule(dept,"manual","manual");
        rule(owner,"manual","auto");
        var row=task(code,3);
        assertThat(row.get("status")).isEqualTo("pending_confirm");
        assertThat(task(code+"B",2).get("status")).isEqualTo("pending_replenish");
        String no=row.get("taskNo").toString();
        assertThat(jdbc.queryForObject("SELECT target_dept_id FROM shortage_replenishment_task WHERE task_no=?",Long.class,no)).isEqualTo(dept);
        rules.confirm(no);
        assertThatThrownBy(()->rules.confirm(no)).hasMessageContaining("已处理");
        assertThatThrownBy(()->task(code,0)).hasMessageContaining("人工补货");
    }
    @Test void receiptRejectsSmartAtConfigurationGenerationAndConfirmation(){
        rule(dept,"smart","manual");
        long consumption=insert("""
                INSERT INTO department_consumption(consumption_no,dept_id,warehouse_id,consumption_type,status,consume_by,consume_time)
                VALUES (?,?,?,'test','confirmed',1,NOW())
                """,code,dept,warehouse);
        jdbc.update("INSERT INTO department_consumption_item(consumption_id,product_id,quantity,unit_price,amount) VALUES (?,?,3,1,3)",consumption,product);
        var row=task(code,20);
        assertThat((BigDecimal)row.get("replenishQty")).isEqualByComparingTo("3");
        assertThatThrownBy(()->task(code,20)).hasMessageContaining("未完成补货");
        jdbc.update("UPDATE shortage_replenishment_task SET target_dept_id=NULL WHERE task_no=?",row.get("taskNo"));
        assertThatThrownBy(()->task(code,20)).hasMessageContaining("未完成补货");
        jdbc.update("UPDATE shortage_replenishment_task SET target_dept_id=? WHERE task_no=?",dept,row.get("taskNo"));
        jdbc.update("INSERT INTO spd_warehouse_rule VALUES (?,'receipt',1,30)",warehouse);
        assertThatThrownBy(()->rule(dept,"smart","auto")).hasMessageContaining("签收即消耗");
        assertThatThrownBy(()->task(code,0)).hasMessageContaining("签收即消耗");
        assertThatThrownBy(()->rules.confirm(row.get("taskNo").toString())).hasMessageContaining("签收即消耗");
        rule(dept,"fixed","auto");
        assertThat((BigDecimal)task(code,0).get("replenishQty")).isEqualByComparingTo("5");
        assertThatThrownBy(()->task(code,0)).hasMessageContaining("尚未到期");
    }
}
