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
class SystemConfigReviewMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database!=null) database.close(); }
    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }
    @Autowired com.hospital.spd.system.service.SystemConfigReviewService reviews;
    @Autowired JdbcTemplate db;

    private void actor(long id) {
        var request=new MockHttpServletRequest();
        request.setAttribute("currentUserId",id);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }


    private com.hospital.spd.system.SystemConfigRequest request(String key,String level) {
        return new com.hospital.spd.system.SystemConfigRequest("parameter","global","default",key,"true","realtime",null,level,1);
    }

    @Test void separateApprovalForCreateDowngradeAndDisable() {
        actor(1);
        String key="test."+UUID.randomUUID();
        var high=request(key,"high");
        var low=request(key,"low");
        long review=((Number)reviews.submit(null,high,null).get("reviewId")).longValue();
        assertThat(reviews.pending()).isNotEmpty();
        assertThatThrownBy(()->reviews.submit(null,low,null)).hasMessageContaining("待审");
        assertThatThrownBy(()->reviews.decide(review,true)).hasMessageContaining("其他");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM system_config WHERE config_key=?",Integer.class,key)).isZero();
        actor(2);
        reviews.decide(review,true);
        assertThatThrownBy(()->reviews.decide(review,true)).hasMessageContaining("已处理");
        long id=db.queryForObject("SELECT config_id FROM system_config WHERE config_key=?",Long.class,key);
        long downgrade=((Number)reviews.submit(id,low,null).get("reviewId")).longValue();
        actor(1);
        reviews.decide(downgrade,false);
        long disable=((Number)reviews.submit(id,null,0).get("reviewId")).longValue();
        assertThat(db.queryForObject("SELECT status FROM system_config WHERE config_id=?",Integer.class,id)).isOne();
        actor(2);
        reviews.decide(disable,true);
        assertThat(db.queryForObject("SELECT status FROM system_config WHERE config_id=?",Integer.class,id)).isZero();
        String account="config-"+UUID.randomUUID();
        db.update("INSERT INTO sys_user(username,password,status) VALUES(?,'disabled',1)",account);
        long applicant=db.queryForObject("SELECT user_id FROM sys_user WHERE username=?",Long.class,account);
        actor(applicant);
        reviews.submit(null,request(key+".normal","low"),null);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM system_notice WHERE content LIKE ? AND recipient_id=?",Integer.class,"%"+key+".normal%",applicant)).isPositive();
    }

    @Autowired com.hospital.spd.system.service.SystemConfigScheduleJob job;

    @Test void scheduledChangePreservesLiveValueAndRequiresIndependentApproval() {
        actor(1);
        String key="time."+UUID.randomUUID();
        reviews.submit(null,request(key,"low"),null);
        long id=db.queryForObject("SELECT config_id FROM system_config WHERE config_key=?",Long.class,key);
        String query="SELECT JSON_UNQUOTE(config_value) FROM system_config WHERE config_id=?";
        String future=db.queryForObject("SELECT DATE_FORMAT(NOW()+INTERVAL 1 DAY,'%Y-%m-%d %H:%i:%s')",String.class);
        var high=new com.hospital.spd.system.SystemConfigRequest("parameter","global","default",key,
                "false","scheduled",null,"high",1,future);
        assertThat(reviews.preview(id,high)).containsEntry("approval",true).containsEntry("blocked",false);
        long review=((Number)reviews.submit(id,high,null).get("reviewId")).longValue();
        assertThat(reviews.preview(id,high)).containsEntry("blocked",true);
        assertThatThrownBy(()->reviews.decide(review,true)).hasMessageContaining("其他");
        actor(2);
        reviews.decide(review,true);
        job.runDue();
        assertThat(db.queryForObject(query,String.class,id)).isEqualTo("true");
        assertThatThrownBy(()->reviews.submit(id,null,0)).hasMessageContaining("待生效");
        db.update("UPDATE system_config_review SET scheduled_at=NOW()-INTERVAL 1 SECOND WHERE review_id=?",review);
        job.runDue();
        job.runDue();
        assertThat(db.queryForObject(query,String.class,id)).isEqualTo("false");
        assertThat(db.queryForObject("SELECT state FROM system_config_review WHERE review_id=?",String.class,review)).isEqualTo("applied");
    }

    @Test void scheduledOrdinaryChangeRejectsStaleVersion() {
        actor(1);
        String key="time."+UUID.randomUUID();
        reviews.submit(null,request(key,"low"),null);
        long id=db.queryForObject("SELECT config_id FROM system_config WHERE config_key=?",Long.class,key);
        var invalid=new com.hospital.spd.system.SystemConfigRequest("parameter","global","default",key,
                "false","scheduled",null,"low",1,"2001-01-01 00:00:00");
        assertThatThrownBy(()->reviews.submit(id,invalid,null)).hasMessageContaining("时间");
        String future=db.queryForObject("SELECT DATE_FORMAT(NOW()+INTERVAL 1 DAY,'%Y-%m-%d %H:%i:%s')",String.class);
        var low=new com.hospital.spd.system.SystemConfigRequest("parameter","global","default",key,
                "false","scheduled",null,"low",1,future);
        var result=reviews.submit(id,low,null);
        assertThat(result).containsEntry("scheduled",true).containsEntry("pending",false);
        db.update("UPDATE system_config SET status=0 WHERE config_id=?",id);
        db.update("UPDATE system_config_review SET scheduled_at=NOW()-INTERVAL 1 SECOND WHERE review_id=?",result.get("reviewId"));
        job.runDue();
        assertThat(db.queryForObject("SELECT state FROM system_config_review WHERE review_id=?",String.class,result.get("reviewId"))).isEqualTo("failed");
        assertThat(db.queryForObject("SELECT status FROM system_config WHERE config_id=?",Integer.class,id)).isZero();
    }
}
