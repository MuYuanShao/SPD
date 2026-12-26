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
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class JobWatchMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database!=null) database.close(); }
    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }
    @Autowired com.hospital.spd.system.service.JobWatch watch;
    @Autowired ExpiryLossService losses;
    @Autowired JdbcTemplate db;

    private void actor(long id) {
        var request=new MockHttpServletRequest();
        request.setAttribute("currentUserId",id);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @Test void firstHeartbeatPreservesOutageAndReportsRecoveryOnlyOnce() {
        actor(1);
        db.update("UPDATE spd_job_watch SET heartbeat=NOW()-INTERVAL 6 MINUTE WHERE job_key='scheduler'");
        watch.heartbeat();
        watch.heartbeat();
        assertThat(db.queryForList("SELECT kind FROM spd_job_message WHERE job_key='scheduler' ORDER BY id",String.class))
            .containsExactly("alarm","recovery");
    }

    private void configureExpiryRecipient() {
        String account="watch-"+UUID.randomUUID();
        db.update("INSERT INTO sys_user(username,password,status) VALUES(?,'disabled',1)",account);
        Long user=db.queryForObject("SELECT user_id FROM sys_user WHERE username=?",Long.class,account);
        watch.configure("expiry",user,user);
    }

    @Test void failedTaskHasEvidenceEscalatesAndRecoversOnce() {
        actor(1);
        configureExpiryRecipient();
        String period="2026-01-03";
        assertThatThrownBy(()->watch.run("expiry",period,()->{throw new IllegalArgumentException("private-data");}))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(db.queryForObject("SELECT error_text FROM spd_job_run WHERE job_key='expiry' AND period_key=? AND error_at IS NOT NULL",String.class,period))
            .contains("IllegalArgumentException").doesNotContain("private-data");
        watch.inspect();
        db.update("UPDATE spd_job_watch SET alarm_at=NOW()-INTERVAL 20 MINUTE WHERE job_key='expiry'");
        watch.inspect();
        watch.inspect();
        watch.retry("expiry",period);
        watch.run("expiry",period,()->{throw new AssertionError("重复补偿");});
        assertThat(db.queryForList("SELECT kind FROM spd_job_message WHERE job_key='expiry' AND kind<>'expiry' AND notice_id IS NOT NULL ORDER BY id",String.class))
            .containsExactly("failure","alarm","escalation","recovery");
        assertThat(watch.dashboard()).containsKeys("messages","tasks","runs");
    }

    private long fixture() {
        actor(1);
        String code=UUID.randomUUID().toString().replace("-","");
        db.update("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,'中心库','测试院区')",code,code);
        long wh=db.queryForObject("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",Long.class,code);
        db.update("INSERT INTO product_category(category_code,category_name,level) VALUES (?,?,1)",code,code);
        db.update("INSERT INTO product(product_code,product_name,spec_model,category_id,unit,is_high_value) SELECT ?,?,'测试',category_id,'支',0 FROM product_category WHERE category_code=?",code,code,code);
        db.update("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price,expire_date) SELECT ?,product_id,10,CURRENT_DATE-INTERVAL 1 DAY FROM product WHERE product_code=?",code,code);
        db.update("INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,available_qty) SELECT ?,product_id,batch_id,5 FROM inventory_batch WHERE system_batch_no=?",wh,code);
        return wh;
    }

    @Test void previousDayRetryUsesOriginalExpiryHorizon() {
        long included=fixture(),excluded=fixture();
        configureExpiryRecipient();
        db.update("""
            UPDATE inventory_batch b JOIN inventory_balance i USING(batch_id)
            SET b.expire_date=IF(i.warehouse_id=?,CURRENT_DATE+INTERVAL 29 DAY,CURRENT_DATE+INTERVAL 30 DAY)
            WHERE i.warehouse_id IN (?,?)
            """,included,included,excluded);
        String period=db.queryForObject("SELECT DATE_FORMAT(CURRENT_DATE-INTERVAL 1 DAY,'%Y-%m-%d')",String.class);
        db.update("INSERT INTO spd_job_run(job_key,period_key,state) VALUES ('expiry',?,'failed')",period);
        watch.retry("expiry",period);
        assertThat(db.queryForList("""
            SELECT warehouse_id FROM spd_job_message WHERE kind='expiry' AND period_key=?
              AND warehouse_id IN (?,?) AND notice_id IS NOT NULL
            """,Long.class,period,included,excluded)).containsExactly(included);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,0","true,0","true,3"})
    void twoReadDaysMakeSettledLossHospitalResponsibilityWithoutReversingBill(boolean located,int locked) {
        long wh=fixture();
        if(located) {
            db.update("INSERT INTO warehouse_location(warehouse_id,location_code,location_type) VALUES (?,'B','散货位')",wh);
            db.update("UPDATE inventory_balance b JOIN warehouse_location l USING(warehouse_id) SET b.location_id=l.location_id WHERE b.warehouse_id=?",wh);
        }
        String code=UUID.randomUUID().toString().replace("-","");
        db.update("INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone,approval_status,status) VALUES (?,?,?,'配送商','测试','00000000000','approved',1)",code,code,code.substring(0,18));
        db.update("""
            INSERT INTO inventory_event(event_no,event_type,source_biz_type,source_biz_id,warehouse_id,product_id,batch_id,location_id,qty_change,qty_after,event_time)
            SELECT ?,'delivery_sign_in','spd_delivery_order',1,warehouse_id,product_id,batch_id,location_id,5,5,CURRENT_DATE-INTERVAL 7 DAY
              FROM inventory_balance WHERE warehouse_id=?
            """,code,wh);
        db.update("""
            INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status)
            SELECT ?,supplier_id,'2026-01','department_receipt',50,'confirmed' FROM supplier WHERE supplier_code=?
            """,code,code);
        db.update("""
            INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,quantity,unit_price,amount,goods_type)
            SELECT b.settlement_id,'department_receipt',e.event_id,e.product_id,e.batch_id,5,10,50,'loose'
              FROM settlement_bill b JOIN inventory_event e ON e.event_no=b.settlement_no WHERE b.settlement_no=?
            """,code);
        for (int day : List.of(3,2)) {
            String title=code+day;
            db.update("INSERT INTO system_notice(title,content,published_by,recipient_id) VALUES (?,'到期提醒',0,1)",title);
            db.update("""
                INSERT INTO spd_job_message(job_key,period_key,kind,message,recipient_id,notice_id,warehouse_id,batch_id,created_at)
                SELECT 'expiry',DATE_FORMAT(CURRENT_DATE-INTERVAL ? DAY,'%Y-%m-%d'),'expiry',n.content,1,n.notice_id,i.warehouse_id,i.batch_id,CURRENT_DATE-INTERVAL ? DAY
                FROM system_notice n CROSS JOIN inventory_balance i WHERE n.title=? AND i.warehouse_id=?
                """,day,day,title,wh);
            db.update("INSERT INTO system_notice_read(user_id,notice_id,read_at) SELECT 1,notice_id,CURRENT_DATE-INTERVAL ? DAY FROM system_notice WHERE title=?",day,title);
        }
        long balance=db.queryForObject("SELECT balance_id FROM inventory_balance WHERE warehouse_id=?",Long.class,wh);
        if(located) {
            db.update("INSERT INTO warehouse_location(warehouse_id,location_code,location_type) VALUES (?,'A','散货位')",wh);
            db.update("""
                INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,location_id,available_qty)
                SELECT i.warehouse_id,i.product_id,i.batch_id,l.location_id,3 FROM inventory_balance i
                  JOIN warehouse_location l ON l.warehouse_id=i.warehouse_id AND l.location_code='A'
                 WHERE i.warehouse_id=?
                """,wh);
            assertThat((List<?>)losses.list().get("stock")).anyMatch(r -> ((Map<?,?>)r).get("balance_id").toString().equals(""+balance)
                    && "B".equals(((Map<?,?>)r).get("location_code")));
        }
        db.update("UPDATE inventory_balance SET locked_qty=? WHERE balance_id=?",locked,balance);
        var request=new ExpiryLossService.Request(balance,"过期",null,java.math.BigDecimal.valueOf(5));
        losses.report(request);
        assertThatThrownBy(()->losses.report(request)).isInstanceOf(IllegalArgumentException.class);
        assertThat(db.queryForObject("SELECT responsibility FROM spd_expiry_loss WHERE warehouse_id=? AND evidence_count=2",String.class,wh)).isEqualTo(locked==0?"hospital":"investigation");
        assertThat(db.queryForObject("SELECT SUM(qty) FROM loose_settled_delta WHERE warehouse_id=?",Integer.class,wh)).isEqualTo(locked);
        assertThat(db.queryForObject("SELECT COALESCE(SUM(available_qty),0) FROM inventory_balance WHERE warehouse_id=?",Integer.class,wh)).isEqualTo(located?3:0);
        if(located) {
            assertThat(db.queryForObject("""
                    SELECT e.qty_change FROM inventory_event e JOIN warehouse_location l USING(location_id)
                     WHERE e.warehouse_id=? AND e.source_biz_type='expiry_loss' AND l.location_code='B'
                    """,Integer.class,wh)).isEqualTo(-5);
            assertThat((List<?>)losses.list().get("losses")).anyMatch(r -> ((Map<?,?>)r).get("warehouse_id").toString().equals(""+wh)
                    && "B".equals(((Map<?,?>)r).get("location_code")));
        }
        assertThat(db.queryForObject("SELECT SUM(amount) FROM settlement_bill_item JOIN settlement_bill USING(settlement_id) WHERE settlement_no=? AND status='confirmed'",Integer.class,code)).isEqualTo(50);
    }

    @Test void expiredLossWithoutEvidenceRequiresIndependentInvestigation() {
        long wh=fixture();
        long balance=db.queryForObject("SELECT balance_id FROM inventory_balance WHERE warehouse_id=?",Long.class,wh);
        var request=new ExpiryLossService.Request(balance,"过期",null,java.math.BigDecimal.valueOf(5));
        losses.report(request);
        assertThat(db.queryForObject("SELECT settled_qty FROM loose_settled_issue JOIN inventory_event USING(event_id) WHERE warehouse_id=? AND source_biz_type='expiry_loss'",Integer.class,wh)).isZero();
        assertThatThrownBy(()->losses.report(request)).isInstanceOf(IllegalArgumentException.class);
        long loss=db.queryForObject("SELECT loss_id FROM spd_expiry_loss WHERE warehouse_id=? AND responsibility='investigation'",Long.class,wh);
        var conclusion=new ExpiryLossService.Request(loss,"未送达，已核实",null,null);
        assertThatThrownBy(()->losses.conclude(conclusion)).isInstanceOf(IllegalArgumentException.class);
        actor(2);
        losses.conclude(conclusion);
        assertThat(db.queryForObject("SELECT SUM(qty_change) FROM inventory_event WHERE warehouse_id=? AND source_biz_type='expiry_loss'",Integer.class,wh)).isEqualTo(-5);
        assertThat(losses.list()).containsKeys("stock","losses");
    }
}
