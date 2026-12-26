package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.system.service.AuditLogQueryService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "SPD_MYSQL_INTEGRATION_TESTS", matches = "true")
class AuditScopeMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database != null) database.close(); }
    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }
    @Autowired JdbcTemplate db;
    @Autowired AuditLogQueryService audit;

    private long department() {
        String code = "qa-" + UUID.randomUUID();
        db.update("INSERT INTO sys_dept(dept_code,dept_name) VALUES (?,?)", code, code);
        return db.queryForObject("SELECT dept_id FROM sys_dept WHERE dept_code=?", Long.class, code);
    }

    private long user(long dept) {
        String name = "qa-" + UUID.randomUUID();
        db.update("INSERT INTO sys_user(username,password,dept_id,status) VALUES (?,'disabled',?,1)", name, dept);
        return db.queryForObject("SELECT user_id FROM sys_user WHERE username=?", Long.class, name);
    }

    private long event(long user, String action, String business) {
        db.update("INSERT INTO audit_log(operator_id,operation_type,biz_type,operation_time) VALUES (?,?,?,?)",
                user, action, business, LocalDate.now().atStartOfDay());
        return db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void checkScope(int expected, long own, long colleague, long other) {
        var page = audit.list(Map.of());
        assertThat(page.get("total")).isEqualTo((long) expected);
        assertThat(page.get("summary")).isEqualTo(Map.of("total",(long) expected,"today",(long) expected,
                "distinctOperators",(long) expected,"distinctBizTypes",1L));
        var rows = (List<?>) page.get("rows");
        assertThat(rows).hasSize(expected);
        assertThat(rows.stream().map(row -> ((Map<?, ?>) row).get("bizType")).toList()).allMatch("receipt"::equals);
        assertThat(audit.operationTypes().get("operationTypes"))
                .isEqualTo(List.of(Map.of("operationType","accept","total",(long) expected)));
        assertThat(audit.bizTypes().get("bizTypes"))
                .isEqualTo(List.of(Map.of("bizType","receipt","total",(long) expected)));
        assertThat(audit.list(Map.of("bizType","outside")).get("total")).isEqualTo(0L);
        assertThat(((Map<?, ?>) audit.detail(own).get("audit")).get("auditId")).isEqualTo(own);
        assertThat(audit.detail(colleague).get("audit") != null).isEqualTo(expected == 2);
        assertThat(audit.detail(other)).containsEntry("audit", null);
    }

    @Test void departmentAndSelfCoverListSummaryFacetsAndDetail() {
        long dept = department();
        long viewer = user(dept);
        long own = event(viewer, "accept", "receipt");
        long colleague = event(user(dept), "accept", "receipt");
        long other = event(user(department()), "reject", "outside");
        var request = new MockHttpServletRequest();
        request.setAttribute("currentUserId", viewer);
        request.setAttribute("currentUsername", "audit-reader");
        request.setAttribute("currentDeptId", dept);
        request.setAttribute("currentDataScope", OperatorContext.DATA_SCOPE_DEPT);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        checkScope(2, own, colleague, other);
        request.setAttribute("currentDataScope", OperatorContext.DATA_SCOPE_SELF);
        checkScope(1, own, colleague, other);
    }
}
