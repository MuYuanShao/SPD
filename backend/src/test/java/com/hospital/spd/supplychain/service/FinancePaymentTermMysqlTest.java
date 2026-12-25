package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.*;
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
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class FinancePaymentTermMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database!=null) database.close(); }
    @Autowired FinanceLedgerService ledger;
    @Autowired JdbcTemplate db;
    String code;

    @BeforeEach void setup() {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        actor(1L,1);
        code=UUID.randomUUID().toString().replace("-","");
    }
    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }
    private void actor(long id,int scope) {
        var request=new MockHttpServletRequest();
        request.setAttribute("currentUserId",id);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",scope);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
    private void fixture(String period) {
        db.update("INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone,approval_status,status) VALUES (?,?,?,'配送商','测试','00000000000','approved',1)",code,code,code.substring(0,18));
        db.update("""
                INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status)
                SELECT ?,supplier_id,?,'department_consumption',100,'confirmed' FROM supplier WHERE supplier_code=?
                """,code,period,code);
        db.update("""
                INSERT INTO supplier_invoice(invoice_no,supplier_id,invoice_code,invoice_number,invoice_date,amount,settlement_id,status)
                SELECT ?,supplier_id,'C',?,?,100,settlement_id,'verified' FROM settlement_bill WHERE settlement_no=?
                """,code,code,period+"-01",code);
    }
    @Test void verifiedInvoiceWithoutTermAllowsPartialAndFinalPayment() {
        String period="2025-08";
        // No catalog extension, due date or payment term is set for this supplier and invoice.
        fixture(period);
        var first=new FinanceLedgerService.Command(period,null,code,new BigDecimal("35.50"),code+"-1",null);
        var last=new FinanceLedgerService.Command(period,null,code,new BigDecimal("64.50"),code+"-2",null);
        ledger.execute("pay",first);
        assertThat(paid()).isEqualByComparingTo("35.50");
        ledger.execute("pay",last);
        ledger.execute("pay",last);
        assertThat(paid()).isEqualByComparingTo("100.00");
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM spd_payment_record r JOIN supplier_invoice i ON i.invoice_id=r.invoice_id
                WHERE i.invoice_no=? AND r.period_code=?
                """,Long.class,code,period)).isEqualTo(2L);
    }

    @Test void dueAcrossPeriodsUntilPaidAndOptionalClear() {
        String period="2024-01";
        fixture(period);
        var due=new FinanceLedgerService.Command(period,null,code,null,"2024-01-31",null);
        ledger.execute("due-date",due);
        assertThat(ledger.detail("2024-03").get("dueInvoices").toString()).contains(code);
        ledger.execute("due-date",new FinanceLedgerService.Command(period,null,code,null,null,null));
        assertThat(ledger.detail(period).get("dueInvoices").toString()).doesNotContain(code);
        ledger.execute("due-date",due);
        ledger.execute("pay",new FinanceLedgerService.Command(period,null,code,new BigDecimal("100"),code,null));
        assertThat(ledger.detail(period).get("dueInvoices").toString()).doesNotContain(code);
    }

    private BigDecimal paid() {
        return db.queryForObject("""
                SELECT SUM(r.amount) FROM spd_payment_record r JOIN supplier_invoice i ON i.invoice_id=r.invoice_id
                WHERE i.invoice_no=?
                """,BigDecimal.class,code);
    }
}
