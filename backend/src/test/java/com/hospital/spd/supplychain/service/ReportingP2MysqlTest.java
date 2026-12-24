package com.hospital.spd.supplychain.service;

import com.hospital.spd.system.service.ReportSubscriptionService;
import com.hospital.spd.system.service.SupplierPerformanceService;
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

import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class ReportingP2MysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database!=null) database.close(); }
    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }
    @Autowired JdbcTemplate db;
    @Autowired SupplierPerformanceService performance;
    @Autowired ReportSubscriptionService subscriptions;

    private String key() { return UUID.randomUUID().toString().replace("-",""); }
    private void actor(long id,boolean admin) {
        var request=new MockHttpServletRequest();
        request.setAttribute("currentUserId",id);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of(admin?"ROLE_ADMIN":"ROLE_USER"));
        request.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
    private long user(String perm) {
        String key=key();
        db.update("INSERT INTO sys_user(username,password,real_name,status) VALUES (?,?,'测试',1)",key,key);
        long id=db.queryForObject("SELECT user_id FROM sys_user WHERE username=?",Long.class,key);
        db.update("INSERT INTO sys_role(role_code,role_name,data_scope,status) VALUES (?,?,1,1)",key,key);
        long role=db.queryForObject("SELECT role_id FROM sys_role WHERE role_code=?",Long.class,key);
        db.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)",id,role);
        assertThat(db.update("INSERT INTO sys_role_perm(role_id,perm_id) SELECT ?,perm_id FROM sys_permission WHERE perm_code=?",role,perm)).isOne();
        return id;
    }

    @Test void reviewRequiredAndOnlySelectedRecipientCanAppealWhenEnabled() {
        long target=user("supplier-performance"), other=user("supplier-performance");
        actor(1,true);
        String code=key();
        db.update("INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone,approval_status,status) VALUES (?,?,?,'配送商','测试','00000000000','approved',1)",code,code,code.substring(0,18));
        long supplier=db.queryForObject("SELECT supplier_id FROM supplier WHERE supplier_code=?",Long.class,code);
        performance.draft(new SupplierPerformanceService.Draft(supplier,"2025-01",95,"待确认","supplier",target,true));
        performance.draft(new SupplierPerformanceService.Draft(supplier,"2025-02",93,"结论","supplier",target,false));
        performance.draft(new SupplierPerformanceService.Draft(supplier,"2025-03",91,"内部记录","internal",null,false));
        var ids=db.queryForList("SELECT id FROM supplier_performance WHERE supplier_id=? ORDER BY id",Long.class,supplier);
        assertThatThrownBy(()->performance.review(ids.get(0),true)).isInstanceOf(IllegalArgumentException.class);
        actor(target,false);
        assertThat((List<?>)performance.list().get("rows")).isEmpty();
        assertThatThrownBy(()->performance.appeal(ids.get(0),"未发布")).isInstanceOf(AccessDeniedException.class);
        actor(2,true);
        ids.forEach(id->performance.review(id,true));
        actor(other,false);
        assertThat((List<?>)performance.list().get("rows")).isEmpty();
        assertThatThrownBy(()->performance.appeal(ids.get(0),"无权限")).isInstanceOf(AccessDeniedException.class);
        actor(target,false);
        assertThat((List<?>)performance.list().get("rows")).hasSize(2);
        assertThatThrownBy(()->performance.appeal(ids.get(1),"关闭")).isInstanceOf(AccessDeniedException.class);
        performance.appeal(ids.get(0),"请复核交付时间");
        assertThatThrownBy(()->performance.appeal(ids.get(0),"重复")).isInstanceOf(AccessDeniedException.class);
        assertThat(db.queryForObject("SELECT appeal_text FROM supplier_performance WHERE id=?",String.class,ids.get(0))).isEqualTo("请复核交付时间");
    }

    @Test void subscriptionRechecksRecipientAtGenerationAndDownload() {
        String code="supplier-delivery-ledger";
        long id=user(code+"-report");
        actor(id,false);
        assertThatThrownBy(()->subscriptions.generate(code)).isInstanceOf(IllegalArgumentException.class);
        subscriptions.configure(code,true);
        RequestContextHolder.resetRequestAttributes();
        subscriptions.daily();
        actor(id,false);
        assertThat(subscriptions.download(code)).startsWith((byte)'P',(byte)'K');
        long other=user(code+"-report");
        actor(other,false);
        assertThatThrownBy(()->subscriptions.download(code)).isInstanceOf(AccessDeniedException.class);
        actor(id,false);
        db.update("UPDATE sys_role r JOIN sys_user_role u USING(role_id) SET r.data_scope=4 WHERE u.user_id=?",id);
        assertThatThrownBy(()->subscriptions.download(code)).isInstanceOf(AccessDeniedException.class);
        subscriptions.generate(code);
        assertThat(subscriptions.download(code)).isNotEmpty();
        db.update("UPDATE sys_role r JOIN sys_user_role u USING(role_id) SET r.status=0 WHERE u.user_id=?",id);
        assertThatThrownBy(()->subscriptions.download(code)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(()->subscriptions.generate(code)).isInstanceOf(AccessDeniedException.class);
    }
}
