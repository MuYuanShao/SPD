package com.hospital.spd.common;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Appends fail-closed data-scope predicates for department-owned or user-owned queries.
 */
@Service
public class DataScopeService {

    private final OperatorContextProvider operatorContextProvider;

    public DataScopeService(OperatorContextProvider operatorContextProvider) {
        this.operatorContextProvider = operatorContextProvider;
    }

    public void appendScope(StringBuilder where, List<Object> args, String deptColumn, String ownerColumn) {
        appendScope(where, args, deptColumn, ownerColumn, false, false);
    }

    /** Retains the existing owner and department rules of callers that require them. */
    public void appendScope(StringBuilder where, List<Object> args, String deptColumn, String ownerColumn,
                            boolean selfUsesDepartment, boolean ownerRequiresDepartment) {
        OperatorContext operator = operatorContextProvider.current();
        if (operator.canViewAllData()) return;

        List<OperatorContext.RoleScope> grants = operator.operationScopes();
        List<String> predicates = new ArrayList<>();
        if (grants == null) {
            addPredicate(predicates, args, operator, operator.dataScope(), deptColumn, ownerColumn,
                    selfUsesDepartment, ownerRequiresDepartment);
        } else {
            grants.stream().map(OperatorContext.RoleScope::scope).filter(s -> s != OperatorContext.DATA_SCOPE_CUSTOM)
                    .distinct().forEach(scope -> addPredicate(predicates, args, operator, scope,
                            deptColumn, ownerColumn, selfUsesDepartment, ownerRequiresDepartment));
            List<Long> customRoles = grants.stream().filter(grant -> grant.scope() == OperatorContext.DATA_SCOPE_CUSTOM)
                    .map(OperatorContext.RoleScope::roleId).distinct().toList();
            if (!customRoles.isEmpty() && hasText(deptColumn)) {
                predicates.add(deptColumn + " IN (SELECT rd.dept_id FROM sys_role_dept rd "
                        + "JOIN sys_dept d ON d.dept_id = rd.dept_id AND d.deleted = 0 AND d.status = 1 "
                        + "WHERE rd.role_id IN (" + String.join(",", java.util.Collections.nCopies(customRoles.size(), "?")) + "))");
                args.addAll(customRoles);
            }
        }
        if (predicates.isEmpty()) {
            where.append(" AND 1 = 0");
        } else if (predicates.size() == 1) {
            where.append(" AND ").append(predicates.get(0));
        } else {
            where.append(" AND (").append(String.join(" OR ", predicates)).append(")");
        }
    }

    /**
     * Adds a fail-closed scope predicate for legacy tables that only store a department name.
     * A null or unknown department is hidden from restricted operators.
     */
    public void appendDepartmentNameScope(StringBuilder where, List<Object> args, String deptNameColumn) {
        OperatorContext operator = operatorContextProvider.current();
        if (operator.canViewAllData()) return;
        StringBuilder exists = new StringBuilder("""
                 AND EXISTS (SELECT 1 FROM sys_dept scope_d
                              WHERE scope_d.deleted = 0 AND scope_d.status = 1
                                AND scope_d.dept_name = """).append(deptNameColumn);
        List<Object> scopeArgs = new ArrayList<>();
        appendScope(exists, scopeArgs, "scope_d.dept_id", null, true, false);
        exists.append(")");
        where.append(exists);
        args.addAll(scopeArgs);
    }

    private static void addPredicate(List<String> predicates, List<Object> args, OperatorContext operator,
                                     int scope, String deptColumn, String ownerColumn,
                                     boolean selfUsesDepartment, boolean ownerRequiresDepartment) {
        if (scope == OperatorContext.DATA_SCOPE_SELF && hasText(ownerColumn) && operator.userId() != null) {
            if (ownerRequiresDepartment) {
                if (!hasText(deptColumn) || operator.deptId() == null) return;
                predicates.add("(" + deptColumn + " = ? AND " + ownerColumn + " = ?)");
                args.add(operator.deptId());
            } else {
                predicates.add(ownerColumn + " = ?");
            }
            args.add(operator.userId());
        } else if ((scope == OperatorContext.DATA_SCOPE_DEPT
                || (scope == OperatorContext.DATA_SCOPE_SELF && selfUsesDepartment))
                && hasText(deptColumn) && operator.deptId() != null) {
            predicates.add(deptColumn + " = ?");
            args.add(operator.deptId());
        } else if (scope == OperatorContext.DATA_SCOPE_DEPT_AND_CHILDREN && hasText(deptColumn)
                && operator.deptId() != null) {
            predicates.add(deptColumn + " IN (" + EFFECTIVE_DEPARTMENT_TREE + ")");
            args.add(operator.deptId());
        } else if (scope == OperatorContext.DATA_SCOPE_CUSTOM && hasText(deptColumn) && operator.userId() != null) {
            predicates.add(deptColumn + " IN (SELECT rd.dept_id FROM sys_role_dept rd "
                    + "JOIN sys_user_role_effective ur ON ur.role_id = rd.role_id "
                    + "JOIN sys_role r ON r.role_id = rd.role_id AND r.status = 1 AND r.deleted = 0 AND r.data_scope = 5 "
                    + "JOIN sys_dept d ON d.dept_id = rd.dept_id AND d.deleted = 0 AND d.status = 1 WHERE ur.user_id = ?)");
            args.add(operator.userId());
        }
    }

    private static final String EFFECTIVE_DEPARTMENT_TREE = """
            WITH RECURSIVE scope_departments (dept_id) AS (
                SELECT dept_id FROM sys_dept WHERE dept_id = ? AND deleted = 0 AND status = 1
                UNION DISTINCT
                SELECT child.dept_id FROM sys_dept child
                  JOIN scope_departments parent ON child.parent_id = parent.dept_id
                 WHERE child.deleted = 0 AND child.status = 1
            )
            SELECT dept_id FROM scope_departments
            """;

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
