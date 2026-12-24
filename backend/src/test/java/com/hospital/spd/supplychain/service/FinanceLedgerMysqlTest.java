package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import java.math.BigDecimal;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class FinanceLedgerMysqlTest {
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
    private Map<String,Object> action(String period,String action) {
        return ledger.execute(action,new FinanceLedgerService.Command(period,"estimate",code,null,null,"测试申请"));
    }
    private void pay(String period,int amount,String reference) {
        ledger.execute("pay",new FinanceLedgerService.Command(period,null,code,BigDecimal.valueOf(amount),reference,null));
    }

    @Test void paymentIsIdempotentAndCappedAtVerifiedAmount() {
        String period="2025-02";
        fixture(period);
        db.update("UPDATE supplier_invoice SET status='pending_verification' WHERE invoice_no=?",code);
        assertThatThrownBy(()->pay(period,60,"A")).hasMessageContaining("已核验");
        db.update("UPDATE supplier_invoice SET status='verified' WHERE invoice_no=?",code);
        pay(period,60,"A");
        pay(period,60,"A");
        assertThatThrownBy(()->pay(period,30,"A")).hasMessageContaining("凭证");
        assertThatThrownBy(()->pay(period,41,"B")).hasMessageContaining("超出");
        pay(period,40,"B");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM spd_payment_record WHERE period_code=?",Long.class,period)).isEqualTo(2L);
        action(period,"close");
        assertThatThrownBy(()->action(period,"request-reopen")).hasMessageContaining("付款");
    }

    @Test void repeatedPostingOffsetsEstimateOnlyOnce() {
        String period="2025-03";
        fixture(period);
        action(period,"configure");
        action(period,"post");
        action(period,"post");
        assertThat(db.queryForList("SELECT kind FROM spd_finance_entry WHERE period_code=?",String.class,period))
                .containsExactlyInAnyOrder("estimate","offset","invoice");
        assertThat(db.queryForObject("SELECT SUM(amount) FROM spd_finance_entry WHERE period_code=?",BigDecimal.class,period))
                .isEqualByComparingTo("100");
        action(period,"close");
        assertThatThrownBy(()->action(period,"request-reopen")).hasMessageContaining("记账");
    }

    @Test void reopeningNeedsIndependentApprovalAndFinanceCloseIsFinal() {
        String period="2025-04";
        actor(1L,2);
        assertThatThrownBy(()->ledger.detail(period)).isInstanceOf(AccessDeniedException.class);
        actor(1L,1);
        action(period,"close");
        action(period,"request-reopen");
        assertThatThrownBy(()->action(period,"approve-reopen")).isInstanceOf(AccessDeniedException.class);
        actor(2L,1);
        assertThat(action(period,"approve-reopen")).containsEntry("status","open");
        action(period,"close");
        action(period,"finance-close");
        assertThatThrownBy(()->action(period,"request-reopen")).hasMessageContaining("财务已关账");
    }
}
