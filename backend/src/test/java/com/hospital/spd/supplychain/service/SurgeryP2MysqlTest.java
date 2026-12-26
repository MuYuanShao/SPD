package com.hospital.spd.supplychain.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.request.RequestContextHolder;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@org.springframework.transaction.annotation.Transactional
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class SurgeryP2MysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database!=null) database.close(); }
    @Autowired JdbcTemplate db;
    @Autowired SurgeryService service;
    @Autowired OperationalHighValueModule billing;
    String code;
    long wh,supplier,category,dept;
    long id(String sql,Object...args) { return db.queryForObject(sql,Long.class,args); }

    @BeforeEach void setup() {
        var request=new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute("currentUserId",1L);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(request));
        code="GT"+UUID.randomUUID().toString().substring(0,12);
        db.update("INSERT INTO campus(campus_code,campus_name) VALUES(?,?)",code,code);
        db.update("INSERT INTO sys_dept(dept_code,dept_name,campus_name) VALUES(?,?,?)",code,code,code);
        dept=id("SELECT dept_id FROM sys_dept WHERE dept_code=?",code);
        db.update("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name,dept_id) VALUES(?,?,'科室库',?,?)",code,code,code,dept);
        wh=id("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",code);
        supplier=id("SELECT MIN(supplier_id) FROM supplier WHERE status=1 AND deleted=0");
        db.update("INSERT INTO product_category(category_code,category_name,level) VALUES(?,?,1)",code,code);
        category=id("SELECT category_id FROM product_category WHERE category_code=?",code);
    }
    @AfterEach void clear() { RequestContextHolder.resetRequestAttributes(); }

    SurgeryService.Request request(Long key,String patient,String surgery,int unit,boolean temp) {
        return new SurgeryService.Request(key,patient,surgery,wh,LocalDate.now().plusDays(5),temp,code,code,"M",category,
                supplier,"件",BigDecimal.TEN,code+"-"+unit,"L1",LocalDate.now().plusDays(30),false);
    }
    long act(String action,Long key,int unit) {
        return service.act(action,request(key,"P",code,unit,true));
    }

    @Test void correctedUdiCannotReenterThroughSurgery() {
        long key=act("admit",null,0);
        db.update("INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,current_location,current_status,risk_level,last_event_time) VALUES (?,?,'high_value',?,?,?,'in_stock','normal',NOW())",code+"-2",code,code,code,code);
        db.update("INSERT INTO low_unit_correction(trace_code_id,old_code,proposed_code,reason,applicant,reviewer,state) SELECT trace_code_id,?,udi_code,'修正',1,2,'approved' FROM udi_trace_code WHERE unique_code=?",code+"-1",code);
        assertThatThrownBy(()->act("prepare",key,1)).hasMessageContaining("已修正");
    }

    @Test void twentyPreparedThreeUsedSeventeenReturned() {
        long key=act("admit",null,0);
        for(int i=1;i<=20;i++) act(i==20?"add":"prepare",key,i);
        assertThat(id("SELECT COUNT(*) FROM product WHERE category_id=?",category)).isZero();
        assertThatThrownBy(()->act("close",key,0)).hasMessageContaining("未核对");
        for(int i=1;i<=20;i++) act(i<=3?"use":"return",key,i);
        act("close",key,0);
        assertThat(id("SELECT COUNT(*) FROM surgery_unit WHERE admission_id=? AND state='returned' AND trace_code_id IS NULL",key)).isEqualTo(17);
        assertThat(id("SELECT COUNT(*) FROM surgery_unit u JOIN department_consumption_item i ON i.trace_code_id=u.trace_code_id AND i.consumption_id=u.consumption_id JOIN settlement_bill_item b ON b.source_biz_id=i.item_id AND b.source_biz_type='department_consumption_item' WHERE u.admission_id=?",key)).isEqualTo(3);
        assertThat(id("SELECT COUNT(*) FROM inventory_batch b JOIN product p ON p.product_id=b.product_id WHERE p.category_id=?",category)).isEqualTo(3);
        assertThat(id("SELECT COUNT(*) FROM product WHERE category_id=? AND deleted=0",category)).isZero();
        assertThat(id("SELECT COALESCE(SUM(available_qty+locked_qty),0) FROM inventory_balance WHERE warehouse_id=?",wh)).isZero();
        assertThat((List<?>)service.list(key,code).get("units")).hasSize(20);
    }

    @Test void departmentScopeAppliesToListDetailsAndWrites() {
        long key=act("admit",null,0);
        var request=((org.springframework.web.context.request.ServletRequestAttributes)
                RequestContextHolder.currentRequestAttributes()).getRequest();
        request.setAttribute("currentDataScope",2);
        request.setAttribute("currentDeptId",dept+100000L);
        assertThat((List<?>)service.list(null,code).get("rows")).isEmpty();
        assertThatThrownBy(()->service.list(key,code)).hasMessageContaining("无权");
        assertThatThrownBy(()->act("prepare",key,1)).hasMessageContaining("无权");
    }

    @Test void rejectsMisuseButAllowsExpiredReturn() {
        long key=act("admit",null,0);
        act("prepare",key,1);
        assertThatThrownBy(()->service.act("use",request(key,"X",code,1,true))).hasMessageContaining("患者");
        assertThatThrownBy(()->service.act("use",request(key,"P","X",1,true))).hasMessageContaining("手术");
        db.update("UPDATE surgery_admission SET valid_until=CURRENT_DATE-INTERVAL 1 DAY WHERE admission_id=?",key);
        assertThatThrownBy(()->act("use",key,1)).hasMessageContaining("过期");
        act("return",key,1);
        db.update("UPDATE surgery_admission SET valid_until=CURRENT_DATE+INTERVAL 1 DAY WHERE admission_id=?",key);
        assertThatThrownBy(()->act("prepare",key,1)).hasMessageContaining("不可复用");
        act("close",key,0);
    }

    @Test void signedStockIsOnlyReservedAndNeverReceivedTwice() {
        db.update("INSERT INTO product(product_code,product_name,spec_model,category_id,supplier_id,unit,purchase_price,is_high_value,is_chargeable) VALUES(?,?,'M',?,?,'件',10,1,1)",code,code,category,supplier);
        long product=id("SELECT product_id FROM product WHERE product_code=?",code);
        db.update("INSERT INTO inventory_batch(system_batch_no,product_id,supplier_id,batch_unit_price,ownership_type,settlement_mode) VALUES(?,?,?,10,'consignment','actual_sale')",code,product,supplier);
        long batch=id("SELECT batch_id FROM inventory_batch WHERE system_batch_no=?",code);
        db.update("INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,available_qty) VALUES(?,?,?,1)",wh,product,batch);
        db.update("INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,current_location,current_status,risk_level,last_event_time) VALUES(?,?,'high_value',?,?,?,'signed','normal',NOW())",code+"-1",code+"-1",code,code,code);
        long trace=id("SELECT trace_code_id FROM udi_trace_code WHERE unique_code=?",code+"-1");
        db.update("INSERT INTO inventory_batch_trace_code(batch_id,trace_code_id,receiving_item_id,current_warehouse_id,lifecycle_status) VALUES(?,?,0,?,'signed')",batch,trace,wh);
        long key=service.act("admit",request(null,"P",code,1,false));
        db.update("INSERT INTO inventory_batch(system_batch_no,product_id,supplier_id,batch_unit_price) VALUES(?,?,?,10)",code+"-old",product,supplier);
        long old=id("SELECT batch_id FROM inventory_batch WHERE system_batch_no=?",code+"-old");
        db.update("""
                INSERT INTO free_exchange(request_key,warehouse_id,original_batch_id,replacement_batch_id,quantity,operator_id,original_udi)
                VALUES(?,?,?,?,1,1,?)
                """,code,wh,old,batch,code+"-2");
        assertThatThrownBy(()->act("prepare",key,2)).hasMessageContaining("换货历史");
        db.update("UPDATE udi_trace_code SET current_status='isolated' WHERE trace_code_id=?",trace);
        assertThatThrownBy(()->act("prepare",key,1)).isInstanceOf(IllegalArgumentException.class);
        db.update("UPDATE udi_trace_code SET current_status='signed',patient_no='other' WHERE trace_code_id=?",trace);
        assertThatThrownBy(()->act("prepare",key,1)).isInstanceOf(IllegalArgumentException.class);
        db.update("UPDATE udi_trace_code SET patient_no=NULL WHERE trace_code_id=?",trace);
        db.update("UPDATE udi_trace_code SET risk_level='high' WHERE trace_code_id=?",trace);
        assertThatThrownBy(()->act("prepare",key,1)).isInstanceOf(IllegalArgumentException.class);
        db.update("UPDATE udi_trace_code SET risk_level='normal' WHERE trace_code_id=?",trace);
        act("prepare",key,1);
        assertThat(id("SELECT locked_qty FROM inventory_balance WHERE batch_id=?",batch)).isOne();
        act("return",key,1);
        assertThat(id("SELECT available_qty FROM inventory_balance WHERE batch_id=?",batch)).isOne();
        act("add",key,1);
        db.update("UPDATE inventory_batch SET status=0 WHERE batch_id=?",batch);
        assertThatThrownBy(()->act("use",key,1)).isInstanceOf(IllegalArgumentException.class);
        db.update("UPDATE inventory_batch SET status=1 WHERE batch_id=?",batch);
        act("use",key,1);
        assertThat(id("SELECT locked_qty FROM inventory_balance WHERE batch_id=?",batch)).isOne();
        assertThat(id("SELECT COUNT(*) FROM department_consumption_item WHERE trace_code_id=?",trace)).isZero();
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=?",trace)).isZero();
        callback(key);
        assertThat(id("SELECT COUNT(*) FROM inventory_batch WHERE product_id=?",product)).isEqualTo(2);
        assertThat(id("SELECT COUNT(*) FROM settlement_bill_item WHERE trace_code_id=?",trace)).isOne();
    }

    @Test void temporaryChargeableRequiresActualBillingBeforeReceiving() {
        long key=act("admit",null,0);
        db.update("UPDATE surgery_admission SET chargeable=1 WHERE admission_id=?",key);
        act("prepare",key,1);
        act("use",key,1);
        assertThat(id("SELECT COUNT(*) FROM product WHERE category_id=?",category)).isZero();
        callback(key);
        assertThat(id("SELECT COUNT(*) FROM product WHERE category_id=? AND deleted=1 AND status=0",category)).isOne();
    }

    private void callback(long key) {
        Map<String,Object> payload=new HashMap<>(Map.of("sourceSystem","AIMS","externalChargeNo",code,"uniqueCode",code+"-1",
                "patientNo","P","operationNo","wrong","quantity",1,"amount",10,"deptName",code));
        assertThatThrownBy(()->billing.receiveBillingCallback(payload)).hasMessageContaining("手术");
        payload.put("operationNo",code);
        assertThat(billing.receiveBillingCallback(payload)).containsEntry("status","charged");
        assertThat(billing.receiveBillingCallback(payload)).containsEntry("idempotent",true);
        assertThat(id("SELECT COUNT(*) FROM surgery_unit WHERE admission_id=? AND state='used' AND charge_id IS NOT NULL",key)).isOne();
        assertThat(id("SELECT COALESCE(SUM(available_qty+locked_qty),0) FROM inventory_balance WHERE warehouse_id=?",wh)).isZero();
        act("close",key,0);
    }
}
