package com.hospital.spd.system.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.mockito.ArgumentCaptor;
import com.hospital.spd.common.DataScopeService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuditLogQueryServiceTest {
    @Test
    void summaryAndBothFacetsHaveOnlyOneWhereClause() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
        var service = new AuditLogQueryService(jdbc);
        service.list(Map.of());
        service.operationTypes();
        service.bizTypes();
        var counts = ArgumentCaptor.forClass(String.class);
        var facets = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(5)).queryForObject(counts.capture(), eq(Long.class), any(Object[].class));
        verify(jdbc, times(2)).queryForList(facets.capture(), any(Object[].class));
        for (var sql : counts.getAllValues()) assertThat(sql).containsOnlyOnce("WHERE 1=1");
        for (var sql : facets.getAllValues()) assertThat(sql).containsOnlyOnce("WHERE 1=1");
    }

    @Test
    void keywordFiltersRemarksOrIpAndPaginationKeepsBoundParameters() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(7L);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(7L);
        var result = new AuditLogQueryService(jdbc).list(Map.of("keyword", " 业务 ", "page", "2", "size", "10"));
        var sql = ArgumentCaptor.forClass(String.class);
        var args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(), args.capture());
        assertThat(sql.getValue()).contains("AND (a.remark LIKE ? OR a.ip_address LIKE ?)", "LIMIT ? OFFSET ?");
        assertThat(args.getValue()).containsExactly("%业务%", "%业务%", 10, 10);
        assertThat(result).containsEntry("total", 7L).containsEntry("page", 2).containsEntry("size", 10);
    }

    @Test
    void facetFiltersUseExactMatch() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
        new AuditLogQueryService(jdbc).list(Map.of("operationType", "create", "bizType", "quota_package"));
        var sql = ArgumentCaptor.forClass(String.class);
        var args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(), args.capture());
        assertThat(sql.getValue()).contains("a.operation_type = ?", "a.biz_type = ?");
        assertThat(args.getValue()).contains("create", "quota_package");
    }

    @Test
    void missingDetailReturnsNullAuditWithoutThrowing() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(), eq(999L)))
                .thenReturn(java.util.List.of());
        var result = new AuditLogQueryService(jdbc).detail(999L);
        assertThat(result).containsKey("audit").containsEntry("audit", null);
    }

    @Test
    void masksSensitiveFieldsRecursivelyBeforeReturningAuditPayload() {
        Object masked = AuditLogQueryService.maskSensitive(Map.of(
                "username", "nurse",
                "Password", "p@ss",
                "nested", List.of(Map.of("access_token", "abc", "safe", "ok")),
                "salt", "random"));

        assertThat((Map<Object, Object>) masked)
                .containsEntry("username", "nurse")
                .containsEntry("Password", "***")
                .containsEntry("salt", "***");
        Map<Object, Object> nested = (Map<Object, Object>) ((List<?>) ((Map<?, ?>) masked).get("nested")).get(0);
        assertThat(nested).containsEntry("access_token", "***").containsEntry("safe", "ok");
    }

    @Test
    @SuppressWarnings("unchecked")
    void detailAppliesOperatorDataScope() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DataScopeService scope = mock(DataScopeService.class);
        doAnswer(invocation -> {
            ((StringBuilder) invocation.getArgument(0)).append(" AND u.dept_id = ?");
            ((List<Object>) invocation.getArgument(1)).add(8L);
            return null;
        }).when(scope).appendScope(any(StringBuilder.class), anyList(), eq("u.dept_id"), eq("u.user_id"));
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(), any(Object[].class)))
                .thenReturn(List.of());

        new AuditLogQueryService(jdbc, scope).detail(1L);

        var sql = ArgumentCaptor.forClass(String.class);
        var args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), org.mockito.ArgumentMatchers.<RowMapper<Map<String, Object>>>any(), args.capture());
        assertThat(sql.getValue()).contains("LEFT JOIN sys_user u", "AND u.dept_id = ?", "AND a.audit_id = ?");
        assertThat(args.getValue()).containsExactly(8L, 1L);
    }
}
