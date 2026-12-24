package com.hospital.spd.supplychain.service;

import com.hospital.spd.foundation.service.EmergencyGrantService;
import com.hospital.spd.foundation.service.FoundationService;
import com.hospital.spd.foundation.UserRoleAssignRequest;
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
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class EmergencyGrantMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database!=null) database.close(); }
    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }
    @Autowired EmergencyGrantService grants;
    @Autowired FoundationService foundation;
    @Autowired JdbcTemplate db;

    private void actor(long id) {
        var request=new MockHttpServletRequest();
        request.setAttribute("currentUserId",id);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
    @Test void conflictIsPreservedAndTemporaryRoleExpiresWithoutChangingPermanentMembership() {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        actor(1L);
        String key=UUID.randomUUID().toString().replace("-","");
        db.update("INSERT INTO sys_user(username,password,real_name,status) VALUES (?,?,'测试',1)",key,key);
        long user=db.queryForObject("SELECT user_id FROM sys_user WHERE username=?",Long.class,key);
        db.update("INSERT INTO sys_role(role_code,role_name,data_scope,status) VALUES (?, '测试业务岗',4,1)",key);
        long role=db.queryForObject("SELECT role_id FROM sys_role WHERE role_code=?",Long.class,key);
        long admin=db.queryForObject("SELECT role_id FROM sys_role WHERE role_code='admin'",Long.class);
        var assignment=new UserRoleAssignRequest(user,List.of(role,admin));
        assertThatThrownBy(()->foundation.updateUserRoles(assignment)).hasMessageContaining("互斥");
        db.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?),(?,?)",user,role,user,admin);
        assertThat(grants.list().get("conflicts").toString()).contains(key);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM sys_user_role WHERE user_id=?",Long.class,user)).isEqualTo(2L);
        foundation.updateUserRoles(new UserRoleAssignRequest(user,List.of()));
        grants.apply(new EmergencyGrantService.Request(user,role,10,"临时业务处理"));
        long id=db.queryForObject("SELECT grant_id FROM sys_emergency_grant WHERE user_id=?",Long.class,user);
        assertThatThrownBy(()->grants.decide(id,"approve")).isInstanceOf(AccessDeniedException.class);
        actor(user);
        assertThatThrownBy(()->grants.decide(id,"approve")).isInstanceOf(AccessDeniedException.class);
        actor(2L);
        grants.decide(id,"approve");
        String count="SELECT COUNT(*) FROM sys_user_role_effective WHERE user_id=?";
        assertThat(db.queryForObject(count,Long.class,user)).isEqualTo(1L);
        db.update("UPDATE sys_emergency_grant SET expires_at=NOW()-INTERVAL 1 SECOND WHERE grant_id=?",id);
        assertThat(db.queryForObject(count,Long.class,user)).isZero();
        assertThat(grants.list().get("grants").toString()).contains("expired");
    }
}
