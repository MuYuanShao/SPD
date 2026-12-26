package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.LowValueRefundRequest;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.*;

import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"SPD_REFUND_TEST_ENABLED=true","SPD_INTERNAL_BILLING_ENABLED=true"})
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class LowValueBillingConflictMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup(){if(database!=null)database.close();}
    @AfterEach void reset(){RequestContextHolder.resetRequestAttributes();}
    @Autowired OperationalConsumptionModule service;
    @Autowired JdbcTemplate db;

    private long value(String sql,Object... args){return db.queryForObject(sql,Long.class,args);}
    @Autowired BillingConflictReviewService review;
    @Autowired OperationalClosureReadModel model;

    @Test void replayIsScopedToTheBoundConsumptionAndReviewIsVersioned() {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        var request=new MockHttpServletRequest();
        request.setAttribute("currentUserId",1L);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        String code=UUID.randomUUID().toString().replace("-","");
        db.update("INSERT INTO sys_dept(dept_code,dept_name,campus_name) VALUES (?,?,'验收院区')",code,code);
        long dept=value("SELECT dept_id FROM sys_dept WHERE dept_code=?",code);
        db.update("INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone) VALUES (?,?,?,'配送商','测试','00000000000')",code,code,code.substring(0,18));
        long supplier=value("SELECT supplier_id FROM supplier WHERE supplier_code=?",code);
        db.update("INSERT INTO product_category(category_code,category_name,level) VALUES (?, ?,1)",code,code);
        db.update("INSERT INTO product(product_code,product_name,spec_model,category_id,unit,supplier_id,is_high_value,is_chargeable) SELECT ?,?,'常规',category_id,'件',?,0,1 FROM product_category WHERE category_code=?",code,code,supplier,code);
        long product=value("SELECT product_id FROM product WHERE product_code=?",code);
        db.update("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name,dept_id) VALUES (?,?,'二级库','验收院区',?)",code,code,dept);
        long warehouse=value("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",code);
        db.update("INSERT INTO department_consumption(consumption_no,warehouse_id,dept_id,consumption_type,related_biz_type,status,consume_by) VALUES (?,?,?,'manual','inventory','confirmed',1)",code,warehouse,dept);
        long consumption=value("SELECT consumption_id FROM department_consumption WHERE consumption_no=?",code);
        db.update("INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status) VALUES (?,?,'2025-01','department_consumption',50,'pending_confirm')",code,supplier);
        long bill=value("SELECT settlement_id FROM settlement_bill WHERE settlement_no=?",code);
        long[] items=new long[2],batches=new long[2];
        db.update("INSERT INTO warehouse_location(warehouse_id,location_code,location_type) VALUES (?,?,'普通')",warehouse,code);
        long location=value("SELECT location_id FROM warehouse_location WHERE location_code=?",code);
        for(int i=0;i<2;i++){
            String batchNo=code+i;
            int price=10+5*i;
            db.update("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price,supplier_id) VALUES (?,?,99,?)",batchNo,product,supplier);
            long batch=batches[i]=value("SELECT batch_id FROM inventory_batch WHERE system_batch_no=?",batchNo);
            Long loc=i==1 ? location : null;
            db.update("INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,available_qty,location_id) VALUES (?,?,?,0,?)",warehouse,product,batch,loc);
            db.update("INSERT INTO inventory_event(event_no,event_type,source_biz_type,source_biz_id,warehouse_id,product_id,batch_id,qty_change,qty_after,event_time,location_id) VALUES (?,'department_consumption_out','department_consumption',?,?,?,?,-2,0,NOW(),?)",batchNo,consumption,warehouse,product,batch,loc);
            db.update("INSERT INTO department_consumption_item(consumption_id,product_id,batch_id,quantity,unit_price,amount,inventory_issue_event_id) SELECT ?,?,?,2,?,?,event_id FROM inventory_event WHERE event_no=?",consumption,product,batch,price,price*2,batchNo);
            long item=items[i]=value("SELECT item_id FROM department_consumption_item WHERE batch_id=?",batch);
            db.update("INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,quantity,unit_price,amount,goods_type) VALUES (?,'department_consumption_item',?,?,?,2,?,?,'loose')",bill,item,product,batch,price,price*2);
        }
        db.update("UPDATE product SET retail_price=12 WHERE product_id=?",product);
        var original=service.chargeLoose(code,"fixture");
        db.update("UPDATE product SET retail_price=99 WHERE product_id=?",product);
        assertThat(service.chargeLoose(code,"fixture")).isEqualTo(original);
        assertThat(value("SELECT COUNT(*) FROM low_value_billing_conflict")).isZero();
        assertThatThrownBy(()->service.chargeLoose(code,"other")).hasMessageContaining("差异");
        long item=value("SELECT MIN(item_id) FROM settlement_bill_item WHERE settlement_id=?",bill);
        var rules=new OperationalRules(db);
        rules.guardBill(bill);
        db.update("UPDATE system_config SET config_value=JSON_ARRAY('amount') WHERE config_key='billing.block_conflicts'");
        rules.guardBill(bill);
        db.update("UPDATE system_config SET config_value=JSON_ARRAY('patientNo') WHERE config_key='billing.block_conflicts'");
        assertThatThrownBy(()->rules.guardBill(bill)).hasMessageContaining("计费差异");
        var page=model.list("settlement",Map.of("productKeyword",code));
        var details=(List<?>)page.get("rows");
        assertThat(details).hasSize(2);
        for(var detail:details){
            var row=(Map<?,?>)detail;
            assertThat(row.get("billingConflicts")).isEqualTo("patientNo");
            assertThat(((Number)row.get("conflictVersion")).longValue()).isEqualTo(1);
        }
        db.update("INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status) VALUES (?,?, '2025-02','department_consumption',1,'pending_confirm')",code+"X",supplier);
        long other=value("SELECT settlement_id FROM settlement_bill WHERE settlement_no=?",code+"X");
        db.update("INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,quantity,unit_price,amount,goods_type) VALUES (?,'high_value_charge',?,?,?,1,1,1,'high_value')",
                other,items[0],product,batches[0]);
        rules.guardBill(other);
        assertThatThrownBy(()->review.review(item,1,"   ")).hasMessageContaining("依据");
        assertThatThrownBy(()->review.review(item,2,"旧版本")).hasMessageContaining("变更");
        review.review(item,1,"核验原记录无误");
        rules.guardBill(bill);
        assertThatThrownBy(()->review.review(item,1,"重复复核")).hasMessageContaining("复核");
        assertThatThrownBy(()->service.chargeLoose(code,"different")).hasMessageContaining("已计费");
        assertThatThrownBy(()->rules.guardBill(bill)).hasMessageContaining("差异");
        assertThatThrownBy(()->review.review(item,1,"旧版本")).hasMessageContaining("变更");
        review.review(item,2,"第二次核对");
        db.update("INSERT INTO his_charge_detail(external_charge_no,dept_name,patient_no,product_code,product_name,quantity,amount,charge_time) VALUES (?,?,'fixture',?,'低值',3,36,NOW())",code,code,code);
        assertThatThrownBy(()->service.lowValueRefund(new LowValueRefundRequest(code,code,null,null),"bind")).hasMessageContaining("差异");
        rules.guardBill(bill);
        for (var kind:List.of("sourceSystem","externalChargeNo","quantity","amount")) {
            db.update("UPDATE system_config SET config_value=JSON_ARRAY(?) WHERE config_key='billing.block_conflicts'",kind);
            assertThatThrownBy(()->rules.guardBill(bill)).hasMessageContaining("差异");
        }
        assertThat(value("SELECT COUNT(*) FROM inventory_event WHERE product_id=?",product)).isEqualTo(2);
        assertThat(value("SELECT COUNT(*) FROM low_value_binding_line")).isEqualTo(2);
        assertThat(value("SELECT SUM(available_qty) FROM inventory_balance WHERE product_id=?",product)).isZero();
        assertThat(value("SELECT SUM(amount) FROM his_charge_detail WHERE source_system='SPD_INTERNAL' AND product_code=?",code)).isEqualTo(48);
    }
}
