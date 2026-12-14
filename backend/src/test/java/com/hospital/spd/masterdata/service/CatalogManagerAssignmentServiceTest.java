package com.hospital.spd.masterdata.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.service.AuditLogService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.sql.ResultSet;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class CatalogManagerAssignmentServiceTest {
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final AuditLogService audit = mock(AuditLogService.class);
    final CatalogApprovalRouteService routes = mock(CatalogApprovalRouteService.class);

    private CatalogManagerAssignmentService service(String role) {
        return new CatalogManagerAssignmentService(jdbc,routes,
                () -> new OperatorContext(9L,"test","127.0.0.1",List.of(role),20L,1),audit);
    }

    @Test void onlyAdminCanRepair() {
        assertThatThrownBy(() -> service("ROLE_APPROVER").preview(1L)).hasMessageContaining("管理员");
        assertThatThrownBy(() -> service("ROLE_APPROVER").apply(1L,"v")).hasMessageContaining("管理员");
        verifyNoInteractions(jdbc,audit);
    }

    @Test void previewDoesNotWriteAndStaleChangesAreRejected() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong(1)).thenReturn(2L);
        when(row.getString(2)).thenReturn("A");
        when(row.getInt(3)).thenReturn(1);
        when(row.getInt(4)).thenReturn(3);
        when(row.getLong(5)).thenReturn(20L);
        when(row.getLong(6)).thenReturn(15L);
        when(row.getLong(7)).thenReturn(99L);
        when(row.getString(8)).thenReturn("pending");
        when(row.getString(9)).thenReturn("科室负责人");
        when(jdbc.query(contains("s.user_id IS NULL"), any(RowMapper.class), eq(1L))).thenAnswer(call ->
                List.of(((RowMapper<?>)call.getArgument(1)).mapRow(row,0)));
        when(routes.eligibleManager(15L,20L)).thenReturn(true);
        var service = service("ROLE_ADMIN");
        var plan = service.preview(1L);
        assertThat(plan.pending()).isOne();
        assertThatThrownBy(() -> service.apply(1L,"old")).hasMessageContaining("重新预览");
        verifyNoInteractions(audit);
        verify(jdbc,never()).update(anyString(),any(Object[].class));
        when(jdbc.update(contains("SET user_id=?"),eq(15L),eq(2L),eq(1),eq(3),eq(1L),eq(20L),eq("pending"))).thenReturn(1);
        service.apply(1L,plan.version());
        verify(audit).record(eq("pending_product_application"),eq("assign_manager"),eq(2L),eq("A"),contains("15"));
        when(routes.eligibleManager(15L,20L)).thenReturn(false);
        assertThat(service.preview(1L).skipped()).isOne();
    }
}
