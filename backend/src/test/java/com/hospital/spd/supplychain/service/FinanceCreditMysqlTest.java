package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.supplychain.SupplyChainSupport;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class FinanceCreditMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if(database!=null) database.close(); }
    @Autowired JdbcTemplate db;
    @Autowired SupplyChainSupport support;
    @Autowired PlatformTransactionManager manager;
    long supplier, bill, item;
    String key = UUID.randomUUID().toString().replace("-","");
    private long last(){return db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);}
    private FinanceCreditService as(long id) {
        OperatorContextProvider op=()->new OperatorContext(id,"fixture",null,List.of("ROLE_ADMIN"),null,1);
        return new FinanceCreditService(db,support,new DepartmentRequisitionAccessService(db,op),op);
    }

    @BeforeEach void setup() {
        db.update("""
                INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone,approval_status,status)
                VALUES (?,?,?,'配送商','测试','00000000000','approved',1)
                """,key,key,key.substring(0,18));
        supplier=last();
        db.update("""
                INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status)
                VALUES (?,?,'2020-01','purchase_in',10,'confirmed')
                """,key,supplier);
        bill=last();
        db.update("INSERT INTO product_category(category_code,category_name,level) VALUES (?,?,1)",key,key);
        db.update("INSERT INTO product(product_code,product_name,spec_model,category_id,unit) VALUES (?,?,'常规',?,'件')",
                key,key,last());
        db.update("""
                INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,quantity,unit_price,amount)
                VALUES (?,'receiving_order_item',?,?,3,3.333333,10)
                """,bill,bill,last());
        item=last();
    }

    private long apply() {
        as(1).apply(item,BigDecimal.ONE,"数量纠正");
        return db.queryForObject("SELECT id FROM finance_credit WHERE pending_item=?",Long.class,item);
    }

    @Test void independentReviewAndCumulativeCap() {
        int events=db.queryForObject("SELECT COUNT(*) FROM inventory_event",Integer.class);
        long id=apply();
        assertThat(as(1).list(PageRequest.from(Map.of())).rows())
                .filteredOn(row -> ((Number)row.get("id")).longValue()==id).hasSize(1);
        assertThatThrownBy(this::apply).hasMessageContaining("待审批");
        assertThatThrownBy(()->as(1).review(id,true,"通过")).isInstanceOf(AccessDeniedException.class);
        as(2).review(id,true,"通过");
        assertThatThrownBy(()->as(2).review(id,true,"重复")).hasMessageContaining("已审批");
        assertThat(db.queryForObject("""
                SELECT b.total_amount FROM finance_credit c JOIN settlement_bill b ON b.settlement_id=c.credit_bill_id
                 WHERE c.id=? AND b.status='confirmed' AND b.settlement_period=DATE_FORMAT(CURRENT_DATE,'%Y-%m')
                """,BigDecimal.class,id)).isEqualByComparingTo("-3.33");
        assertThat(db.queryForObject("SELECT payable FROM invoice_campus_payable WHERE settlement_id=?",BigDecimal.class,bill))
                .isEqualByComparingTo("6.67");
        assertThatThrownBy(()->InvoiceService.requireNetPayable(db,bill,new BigDecimal("6.68"))).hasMessageContaining("超出");
        assertThatThrownBy(()->as(1).apply(item,BigDecimal.valueOf(3),"超额")).hasMessageContaining("超过");
        as(1).apply(item,BigDecimal.valueOf(2),"剩余");
        as(2).review(db.queryForObject("SELECT id FROM finance_credit WHERE pending_item=?",Long.class,item),true,"同意");
        assertThat(db.queryForObject("SELECT SUM(amount) FROM finance_credit WHERE original_item_id=?",BigDecimal.class,item))
                .isEqualByComparingTo("10");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM inventory_event",Integer.class)).isEqualTo(events);
    }

    private boolean invoiceLinked() {
        var page = new OperationalClosureReadModel(db).list("settlement", Map.of());
        var row = ((List<?>)page.get("rows")).stream().map(r -> (Map<?,?>)r)
                .filter(r -> ((Number)r.get("settlementItemId")).longValue()==item).findFirst().orElseThrow();
        Object flag = row.get("creditInvoiceLinked");
        return flag instanceof Boolean value ? value : ((Number)flag).intValue()==1;
    }

    @Test void recheckInvoiceBeforeApproval() {
        assertThat(invoiceLinked()).isFalse();
        long id=apply();
        db.update("""
                INSERT INTO supplier_invoice(invoice_no,supplier_id,invoice_code,invoice_number,invoice_date,amount,settlement_id)
                VALUES (?,?,?,?,CURRENT_DATE,10,?)
                """,key,supplier,key,key,bill);
        assertThat(invoiceLinked()).isTrue();
        assertThatThrownBy(()->as(2).review(id,true,"通过")).hasMessageContaining("发票");
        as(2).review(id,false,"已关联发票");
        assertThatThrownBy(this::apply).hasMessageContaining("发票");
        assertThat(db.queryForObject("SELECT status FROM finance_credit WHERE id=? AND credit_bill_id IS NULL",String.class,id))
                .isEqualTo("rejected");
    }

    @Test void allocatedInvoiceBlocksApprovalWithoutDirectLink() {
        long id=apply();
        db.update("""
                INSERT INTO supplier_invoice(invoice_no,supplier_id,invoice_code,invoice_number,invoice_date,amount)
                VALUES (?,?,?,?,CURRENT_DATE,10)
                """,key,supplier,key,key);
        db.update("""
                INSERT INTO invoice_settlement_allocation(invoice_id,settlement_id,campus_name,amount,
                   supplier_confirmation,confirmation_date,grouping_mode)
                VALUES (?,?,'北院区',10,?,CURRENT_DATE,'combined')
                """,last(),bill,key);
        assertThat(invoiceLinked()).isTrue();
        assertThatThrownBy(()->as(2).review(id,true,"通过")).hasMessageContaining("发票");
        assertThatThrownBy(this::apply).hasMessageContaining("发票");
    }

    @Test void approvalSeesConcurrentSupplierCredit() throws Exception { competingPosting(false); }
    @Test void approvalSeesConcurrentHisRefund() throws Exception { competingPosting(true); }

    // Establish an approval snapshot before the competing transaction commits.
    // Only simulate the posting boundary here; no warehouse or HIS gateway is invoked.
    private void competingPosting(boolean refund) throws Exception {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        long id=apply();
        TestTransaction.flagForCommit();
        TestTransaction.end();
        TestTransaction.start();
        var locked=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var pool=Executors.newSingleThreadExecutor();
        try {
            var posted=pool.submit(()->new TransactionTemplate(manager).executeWithoutResult(tx->{
                long product=db.queryForObject("SELECT product_id FROM settlement_bill_item WHERE item_id=? FOR UPDATE",Long.class,item);
                if(refund){
                    db.update("""
                            INSERT INTO high_value_charge(charge_no,dept_name,patient_no,product_code,product_name,quantity,amount,status,charge_time)
                            VALUES (?,?,'TEST',?,?,3,10,'charged',NOW())
                            """,key,key,key,key);
                    db.update("INSERT INTO his_refund(charge_id,refund_no,original_item_id,amount) VALUES (?,?,?,10)",last(),key,item);
                }else{
                    db.update("""
                            INSERT INTO stock_return_order(return_no,return_kind,source_warehouse_id,supplier_id,request_key,reason,status)
                            VALUES (?,'supplier',1,?,?,'测试退货','pending_handoff')
                            """,key,supplier,key);
                    db.update("INSERT INTO stock_return_item(return_id,product_id,batch_id,quantity) VALUES (?,?,1,3)",last(),product);
                    db.update("INSERT INTO supplier_return_credit_line(return_item_id,original_item_id,quantity,amount) VALUES (?,?,3,10)",last(),item);
                }
                locked.countDown();
                try {
                    if(!release.await(10,TimeUnit.SECONDS)) throw new AssertionError("等待审批快照超时");
                }catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}
            }));
            if(!locked.await(10,TimeUnit.SECONDS)) posted.get(2,TimeUnit.SECONDS);
            String count=refund ? "SELECT COUNT(*) FROM his_refund WHERE original_item_id=?"
                                : "SELECT COUNT(*) FROM supplier_return_credit_line WHERE original_item_id=?";
            assertThat(db.queryForObject(count,Integer.class,item)).isZero();
            release.countDown();
            posted.get(10,TimeUnit.SECONDS);
            assertThatThrownBy(()->as(2).review(id,true,"通过")).hasMessageContaining(refund?"已退费":"超过原结算");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM finance_credit WHERE id=? AND status='pending' AND credit_bill_id IS NULL FOR UPDATE",Integer.class,id)).isOne();
        }finally{
            release.countDown();
            pool.shutdownNow();
            pool.awaitTermination(10,TimeUnit.SECONDS);
        }
    }

    @Test void closedPeriodBlocksPosting() {
        long id=apply();
        db.update("""
                INSERT INTO spd_finance_period(period_code,status) VALUES (DATE_FORMAT(CURRENT_DATE,'%Y-%m'),'closed')
                ON DUPLICATE KEY UPDATE status='closed'
                """);
        assertThatThrownBy(()->as(2).review(id,true,"通过")).hasMessageContaining("本期已关闭");
    }
}
