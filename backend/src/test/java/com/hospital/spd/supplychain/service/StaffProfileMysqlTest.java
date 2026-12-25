package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.*;
import com.hospital.spd.common.AuthController;
import com.hospital.spd.common.LoginRequest;
import com.hospital.spd.foundation.service.StaffProfileService;
import com.hospital.spd.foundation.service.StaffProfileService.Input;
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
class StaffProfileMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database!=null) database.close(); }
    @Autowired StaffProfileService staff;
    @Autowired JdbcTemplate db;
    @Autowired AuthController auth;

    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }

    @Test void assignJobWithoutLoginThenBindAndUnbindExistingAccount() {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        var request=new MockHttpServletRequest();
        request.setAttribute("currentUserId",1L);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        String no = UUID.randomUUID().toString().replace("-","");
        db.update("INSERT INTO sys_dept(dept_code,dept_name) VALUES (?,?)",no,no);
        long dept = db.queryForObject("SELECT dept_id FROM sys_dept WHERE dept_code=?",Long.class,no);
        Long before = db.queryForObject("SELECT COUNT(*) FROM sys_user",Long.class);
        var input = new Input(no,"人员测试",dept,"库管员",null,0);
        long id = staff.save(null,input);
        assertThat(staff.list(Map.of("keyword",no)).get("total")).isEqualTo(1L);
        assertThat(db.queryForObject("SELECT job_title FROM staff_profile WHERE staff_id=? AND user_id IS NULL",String.class,id)).isEqualTo("库管员");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM sys_user",Long.class)).isEqualTo(before);
        assertThat(auth.login(new LoginRequest(no,"unused"),request).code()).isEqualTo(401);
        assertThatThrownBy(() -> staff.save(null,input)).isInstanceOf(IllegalArgumentException.class);

        String account = no + "U";
        db.update("INSERT INTO sys_user(username,password,dept_id,status) VALUES (?,'unused',?,1)",account,dept);
        var bind = new Input(no,"人员测试",dept,"拣货员",account,1);
        staff.save(id, bind);
        assertThatThrownBy(() -> staff.save(id, bind)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> staff.save(null,new Input(no+"B","乙",dept,"库管员",account,0))).isInstanceOf(IllegalArgumentException.class);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM sys_user_role JOIN sys_user USING(user_id) WHERE username=?",Long.class,account)).isZero();
        assertThat(staff.list(Map.of("keyword",account)).get("total")).isEqualTo(1L);
        staff.save(id,new Input(no,"人员测试",dept,"拣货员",null,2));
        assertThat(staff.list(Map.of("keyword",account)).get("total")).isEqualTo(0L);
        assertThat(db.queryForObject("SELECT status FROM sys_user WHERE username=?",Integer.class,account)).isEqualTo(1);
    }
}
