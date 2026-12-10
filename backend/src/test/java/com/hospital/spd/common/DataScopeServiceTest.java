package com.hospital.spd.common;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DataScopeServiceTest {

    @Test
    void custom_department_scope_uses_persisted_role_department_assignments() {
        OperatorContext operator = new OperatorContext(
                42L, "rbac-user", "127.0.0.1", List.of("ROLE_RBAC_CUSTOM"), 7L,
                OperatorContext.DATA_SCOPE_CUSTOM);
        DataScopeService service = new DataScopeService(() -> operator);
        StringBuilder where = new StringBuilder(" WHERE business.deleted = 0");
        List<Object> args = new ArrayList<>();

        service.appendScope(where, args, "business.dept_id", "business.create_by");

        assertThat(where.toString()).contains("sys_role_dept", "sys_user_role", "business.dept_id");
        assertThat(args).containsExactly(42L);
    }
    @Test
    void combinesCurrentOperationGrantsAndUsesOnlyItsCustomRoleIds() {
        var operator = new OperatorContext(42L, "department-user", "127.0.0.1",
                List.of("ROLE_DEPT", "ROLE_CUSTOM"), 7L, OperatorContext.DATA_SCOPE_ALL,
                List.of(new OperatorContext.RoleScope(80L, OperatorContext.DATA_SCOPE_DEPT_AND_CHILDREN),
                        new OperatorContext.RoleScope(81L, OperatorContext.DATA_SCOPE_CUSTOM),
                        new OperatorContext.RoleScope(82L, OperatorContext.DATA_SCOPE_SELF)));
        var where = new StringBuilder(" WHERE 1 = 1");
        var args = new ArrayList<Object>();
        new DataScopeService(() -> operator).appendScope(where, args, "w.dept_id", "w.owner_id");

        assertThat(operator.canViewAllData()).isFalse();
        assertThat(where.toString()).contains("WITH RECURSIVE", "child.status = 1", "UNION DISTINCT",
                "OR w.owner_id = ?", "OR w.dept_id IN (SELECT rd.dept_id", "rd.role_id IN (?)");
        assertThat(args).containsExactly(7L, 42L, 81L);
    }

    @Test
    void emptyOperationGrantsDenyDataEvenWithUnrestrictedLegacyScope() {
        var operator = new OperatorContext(42L, "department-user", "127.0.0.1", List.of(),
                7L, OperatorContext.DATA_SCOPE_ALL, List.of());
        var where = new StringBuilder();
        new DataScopeService(() -> operator).appendScope(where, new ArrayList<>(), "w.dept_id", null);
        assertThat(where.toString()).isEqualTo(" AND 1 = 0");
    }

}
