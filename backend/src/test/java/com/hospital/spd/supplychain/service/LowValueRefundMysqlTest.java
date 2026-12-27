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
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"SPD_REFUND_TEST_ENABLED=true","SPD_INTERNAL_BILLING_ENABLED=true"})
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class LowValueRefundMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup(){if(database!=null)database.close();}
    @AfterEach void reset(){RequestContextHolder.resetRequestAttributes();}
    @Autowired OperationalConsumptionModule service;
    @Autowired OperationalClosureReadModel readModel;
    @Autowired ChargeCostService costs;
    @Autowired JdbcTemplate db;

    private long value(String sql,Object... args){return db.queryForObject(sql,Long.class,args);}
    private LowValueRefundRequest.Line line(long item,int qty) {
        return new LowValueRefundRequest.Line(item,BigDecimal.valueOf(qty));
    }
    @Test void confirmedConsumptionRefundsOnlySelectedBatchesAtOriginalCost() {
        verifyRefund(false, false);
    }

    @Test void verifiedInvoiceSurvivesPartialAndFullRefund() {
        verifyRefund(true, false);
    }

    @Test void paidInvoiceAndClosedPeriodSurvivePartialAndFullRefund() {
        verifyRefund(true, true);
    }

    @Test void internalLowValueReusesDeductionAndBindsEachBatchOnlyOnce() {
        verifyRefund(false,false,true);
    }
    private void verifyRefund(boolean invoiced, boolean paid) {
        verifyRefund(invoiced,paid,false);
    }
    private void verifyRefund(boolean invoiced, boolean paid, boolean internal) {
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
        db.update("INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status) VALUES (?,?,'2025-01','department_consumption',50,'confirmed')",code,supplier);
        long bill=value("SELECT settlement_id FROM settlement_bill WHERE settlement_no=?",code);
        long[] items=new long[2],batches=new long[2];
        db.update("INSERT INTO warehouse_location(warehouse_id,location_code,location_type) VALUES (?,?,'普通')",warehouse,code);
        long location=value("SELECT location_id FROM warehouse_location WHERE location_code=?",code);
        for(int i=0;i<2;i++){
            String batchNo=code+i;
            int price=10+5*i;
            db.update("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price,supplier_id) VALUES (?,?,99,?)",batchNo,product,supplier);
            long batch=batches[i]=value("SELECT batch_id FROM inventory_batch WHERE system_batch_no=?",batchNo);
            Long loc=internal && i==1 ? location : null;
            db.update("INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,available_qty,location_id) VALUES (?,?,?,0,?)",warehouse,product,batch,loc);
            db.update("INSERT INTO inventory_event(event_no,event_type,source_biz_type,source_biz_id,warehouse_id,product_id,batch_id,qty_change,qty_after,event_time,location_id) VALUES (?,'department_consumption_out','department_consumption',?,?,?,?,-2,0,NOW(),?)",batchNo,consumption,warehouse,product,batch,loc);
            db.update("INSERT INTO department_consumption_item(consumption_id,product_id,batch_id,quantity,unit_price,amount,inventory_issue_event_id) SELECT ?,?,?,2,?,?,event_id FROM inventory_event WHERE event_no=?",consumption,product,batch,price,price*2,batchNo);
            long item=items[i]=value("SELECT item_id FROM department_consumption_item WHERE batch_id=?",batch);
            db.update("INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,quantity,unit_price,amount,goods_type) VALUES (?,'department_consumption_item',?,?,?,2,?,?,'loose')",bill,item,product,batch,price,price*2);
        }
        if(internal) {
            db.update("UPDATE product SET retail_price=12.000123 WHERE product_id=?",product);
            costs.save(new ChargeCostService.Rule("low_value","ordering"));
            Map<String,Object> receipt;
            try {
                receipt=service.chargeLoose(code,"fixture");
            } finally {
                costs.save(new ChargeCostService.Rule("low_value","actual"));
            }
            assertThat(service.chargeLoose(code,"fixture")).isEqualTo(receipt);
            long charge=value("SELECT charge_detail_id FROM his_charge_detail WHERE external_charge_no=?",receipt.get("chargeNo"));
            assertThat(value("SELECT COUNT(*) FROM low_value_his_binding WHERE charge_detail_id=? AND cost_basis='ordering' AND cost_dept IS NULL",charge)).isOne();
            request.setAttribute("currentUserId",Long.MAX_VALUE);
            request.setAttribute("currentRoles",List.of("ROLE_VIEWER"));
            var firstPage = com.hospital.spd.common.PageRequest.from(Map.of("size","1"));
            assertThatThrownBy(() -> costs.pending(firstPage)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> costs.save(new ChargeCostService.Rule("low_value","actual")))
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            request.setAttribute("currentUserId",1L);
            request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
            var pending = costs.pending(firstPage);
            assertThat(pending.total()).isOne();
            assertThat(pending.rows()).anyMatch(r->("LV-"+charge).equals(r.get("chargeNo")));
            var second = costs.pending(com.hospital.spd.common.PageRequest.from(Map.of("page","2","size","1")));
            assertThat(second.rows()).isEmpty();
            assertThat(second.total()).isEqualTo(pending.total());
            assertThatThrownBy(()->costs.complete(new ChargeCostService.Completion(charge,"INVALID-"+code))).isInstanceOf(IllegalArgumentException.class);
            var completion=new ChargeCostService.Completion(charge,code);
            costs.complete(completion);
            assertThatThrownBy(()->costs.complete(completion)).isInstanceOf(IllegalArgumentException.class);
            assertThat(costs.pending(firstPage).total()).isZero();
            assertThatThrownBy(()->service.chargeLoose(code,"different")).hasMessageContaining("已计费");
            assertThat(value("SELECT SUM(available_qty) FROM inventory_balance WHERE product_id=?",product)).isZero();
            assertThat(value("SELECT SUM(amount) FROM spd_charge_detail_all WHERE product_code=? AND charge_kind='low'",code)).isEqualTo(48);
            var refund=new LowValueRefundRequest(receipt.get("chargeNo").toString(),code,code,List.of(line(items[1],1)));
            db.update("UPDATE warehouse_location SET status=0 WHERE location_id=?",location);
            assertThatThrownBy(()->service.lowValueRefund(refund,"refund")).hasMessageContaining("原扣库货位");
            assertThat(value("SELECT SUM(available_qty) FROM inventory_balance WHERE product_id=?",product)).isZero();
            db.update("UPDATE warehouse_location SET status=1 WHERE location_id=?",location);
            service.lowValueRefund(refund,"refund");
            service.lowValueRefund(refund,"refund");
            assertThat(value("SELECT COUNT(*) FROM spd_charge_detail_all WHERE product_code=? AND status='partial_refund'",code)).isOne();
            var page=readModel.list("high-value",Map.of("productCode",code,"chargeKind","low",
                    "sourceSystem","SPD_INTERNAL","chargeStatus","partial_refund"));
            assertThat(page.get("total")).isEqualTo(1L);
            var row=(Map<?,?>)((List<?>)page.get("rows")).get(0);
            assertThat(row.get("actualDept")).isEqualTo(code);
            assertThat(row.get("costDept")).isEqualTo(code);
            assertThat(row.get("orderingDept")).isEqualTo(code);
            assertThat(row.get("deductionWarehouse")).isEqualTo(code);
            assertThat(row.get("patientDept")).isNull();
            assertThat((BigDecimal) row.get("unitPrice")).isEqualByComparingTo("12.000123");
            assertThat(row.get("unitPriceSource")).isEqualTo("recorded");
            assertThat((BigDecimal) row.get("chargeAmount")).isEqualByComparingTo("48.00");
            assertThat(value("SELECT SUM(available_qty) FROM inventory_balance WHERE product_id=?",product)).isOne();
            assertThat(value("SELECT available_qty FROM inventory_balance WHERE location_id=?",location)).isOne();
            assertThat(value("SELECT COUNT(*) FROM inventory_event WHERE event_type='his_refund_in' AND location_id=?",location)).isOne();
            return;
        }
        db.update("INSERT INTO his_charge_detail(external_charge_no,dept_name,patient_no,product_code,product_name,quantity,charge_time) VALUES (?,?,'fixture',?,'低值',4,NOW())",code,code,code);
        var unbound=readModel.list("high-value",Map.of("productCode",code,"chargeKind","low"));
        var unboundRow=(Map<?,?>)((List<?>)unbound.get("rows")).get(0);
        assertThat(unboundRow.get("actualDept")).isNull();
        assertThat(unboundRow.get("costDept")).isNull();
        assertThat(unboundRow.get("deductionWarehouse")).isNull();
        assertThat(unboundRow.get("unitPriceSource")).isEqualTo("zero");
        assertThat((BigDecimal)unboundRow.get("unitPrice")).isZero();
        var bind=new LowValueRefundRequest(code,code,null,null);
        var first=new LowValueRefundRequest(code,code,code+"A",List.of(line(items[1],1)));
        assertThatThrownBy(()->service.lowValueRefund(first,"refund")).hasMessageContaining("绑定");
        if (!invoiced) {
            String other="B"+code;
            db.update("INSERT INTO sys_dept(dept_code,dept_name,campus_name) VALUES (?,?,'异地院区')",other,other);
            long otherDept=value("SELECT dept_id FROM sys_dept WHERE dept_code=?",other);
            db.update("UPDATE his_charge_detail SET dept_name=?,amount=13 WHERE external_charge_no=?",other,code);
            assertThatThrownBy(()->service.lowValueRefund(bind,"bind")).hasMessageContaining("不匹配");
            assertThat(value("SELECT COUNT(*) FROM low_value_his_binding b JOIN his_charge_detail h USING(charge_detail_id) WHERE h.external_charge_no=?",code)).isZero();
            assertThat(value("SELECT SUM(available_qty) FROM inventory_balance WHERE product_id=?",product)).isZero();
            db.update("UPDATE his_charge_detail SET dept_name=? WHERE external_charge_no=?",code,code);
            service.lowValueRefund(bind,"bind");
            request.setAttribute("currentDataScope",2);
            request.setAttribute("currentRoles",List.of("ROLE_DEPT"));
            request.setAttribute("currentDeptId",otherDept);
            var params=Map.of("productCode",code,"chargeKind","low");
            var denied=readModel.list("high-value",params);
            assertThat(denied.get("total")).isEqualTo(0L);
            assertThat((List<?>)denied.get("rows")).isEmpty();
            assertThat((BigDecimal)((Map<?,?>)denied.get("summary")).get("totalAmount")).isZero();
            request.setAttribute("currentDeptId",dept);
            var allowed=readModel.list("high-value",params);
            var row=(Map<?,?>)((List<?>)allowed.get("rows")).get(0);
            assertThat(row.get("unitPriceSource")).isEqualTo("derived");
            assertThat((BigDecimal)row.get("recordedUnitPrice")).isZero();
            assertThat((BigDecimal)row.get("unitPrice")).isEqualByComparingTo("3.25");
            assertThat(row.get("actualDept")).isEqualTo(code);
            assertThat(row.get("costDept")).isEqualTo(code);
            request.setAttribute("currentDataScope",1);
            request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        }
        if(invoiced) {
            db.update("""
                    INSERT INTO supplier_invoice(invoice_no,supplier_id,invoice_code,invoice_number,invoice_date,amount,settlement_id,status)
                    VALUES (?,?,'C',?,'2025-01-01',50,?,'verified')
                    """,code,supplier,code,bill);
        }
        if(paid) {
            db.update("INSERT INTO spd_finance_period(period_code) VALUES ('2025-01')");
            db.update("""
                    INSERT INTO spd_payment_record(period_code,invoice_id,voucher_no,amount,operator_id)
                    SELECT '2025-01',invoice_id,?,50,1 FROM supplier_invoice WHERE invoice_no=?
                    """,code,code);
            db.update("UPDATE spd_finance_period SET status='finance_closed' WHERE period_code='2025-01'");
        }
        service.lowValueRefund(bind,"bind");
        for(int i=0;i<2;i++)assertThat(service.lowValueRefund(first,"refund")).containsEntry("status","bound");
        assertThat(value("SELECT available_qty FROM inventory_balance WHERE batch_id=?",batches[0])).isZero();
        assertThat(value("SELECT available_qty FROM inventory_balance WHERE batch_id=?",batches[1])).isOne();
        assertThat(value("SELECT SUM(amount) FROM settlement_bill_item WHERE product_id=?",product)).isEqualTo(35);
        assertThat(value("SELECT SUM(payable) FROM invoice_campus_payable WHERE settlement_id=?",bill)).isEqualTo(35);
        assertThatThrownBy(()->service.lowValueRefund(new LowValueRefundRequest(code,code,code+"A",List.of(line(items[0],1))),"refund")).hasMessageContaining("不一致");
        assertThatThrownBy(()->service.lowValueRefund(new LowValueRefundRequest(code,code,code+"B",List.of(line(items[0],1),line(items[1],2))),"refund")).hasMessageContaining("超过");
        var last=new LowValueRefundRequest(code,code,code+"C",List.of(line(items[0],2),line(items[1],1)));
        assertThat(service.lowValueRefund(last,"refund")).containsEntry("status","refunded");
        assertThat(value("SELECT SUM(available_qty) FROM inventory_balance WHERE product_id=?",product)).isEqualTo(4);
        assertThat(value("SELECT SUM(amount) FROM settlement_bill_item WHERE product_id=?",product)).isZero();
        assertThat(value("SELECT SUM(amount) FROM settlement_bill_item WHERE settlement_id=?",bill)).isEqualTo(50);
        assertThat(value("SELECT SUM(payable) FROM invoice_campus_payable WHERE settlement_id=?",bill)).isZero();
        if(invoiced) {
            assertThat(value("SELECT amount FROM supplier_invoice WHERE settlement_id=? AND status='verified'",bill)).isEqualTo(50);
            assertThat(value("SELECT COUNT(*) FROM spd_payment_record WHERE voucher_no=?",code)).isEqualTo(paid ? 1 : 0);
        }
        if(paid) {
            assertThat(value("""
                    SELECT amount FROM spd_payment_record JOIN spd_finance_period USING(period_code)
                     WHERE voucher_no=? AND status='finance_closed'
                    """,code)).isEqualTo(50);
        }
        assertThat(value("SELECT COUNT(*) FROM department_consumption_item_net WHERE consumption_id=?",consumption)).isZero();
    }
}
