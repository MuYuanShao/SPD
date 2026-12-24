package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.RbacAuthorizationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Enforces department-requisition permissions and department data scope at the service boundary. */
@Service
public class DepartmentRequisitionAccessService {
    private final JdbcTemplate jdbcTemplate;
    private final OperatorContextProvider operatorContextProvider;
    private final DataScopeService dataScopeService;

    @Autowired
    public DepartmentRequisitionAccessService(JdbcTemplate jdbcTemplate,
                                              OperatorContextProvider operatorContextProvider,
                                              DataScopeService dataScopeService) {
        this.jdbcTemplate = jdbcTemplate;
        this.operatorContextProvider = operatorContextProvider;
        this.dataScopeService = dataScopeService;
    }

    public DepartmentRequisitionAccessService(JdbcTemplate jdbcTemplate,
                                              OperatorContextProvider operatorContextProvider) {
        this(jdbcTemplate, operatorContextProvider, new DataScopeService(operatorContextProvider));
    }

    public void requirePermission(String permissionCode) {
        OperatorContext operator = operatorContextProvider.current();
        if (isAdministrator(operator)) return;
        List<String> grants = RbacAuthorizationService.acceptedGrants(permissionCode);
        if (grants.isEmpty()) throw new AccessDeniedException("未指定操作权限");
        List<Object> args = new java.util.ArrayList<>();
        args.add(operator.userId());
        args.addAll(grants);
        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(DISTINCT p.perm_id)
                  FROM sys_user_role_effective ur
                  JOIN sys_role r ON r.role_id = ur.role_id AND r.deleted = 0 AND r.status = 1
                  JOIN sys_role_perm rp ON rp.role_id = r.role_id
                  JOIN sys_permission p ON p.perm_id = rp.perm_id AND p.deleted = 0 AND p.status = 1
                 WHERE ur.user_id = ? AND p.perm_code IN (%s)
                """.formatted(String.join(",", java.util.Collections.nCopies(grants.size(), "?"))),
                Long.class, args.toArray());
        if (count == null || count == 0) {
            throw new AccessDeniedException("无权限执行当前科室申领操作：" + permissionCode);
        }
    }

    public Map<String, Object> resolveDepartment(String deptCode, String deptName) {
        List<Map<String, Object>> rows;
        if (hasText(deptCode)) {
            rows = jdbcTemplate.queryForList("""
                    SELECT dept_id AS deptId, dept_code AS deptCode, dept_name AS deptName
                      FROM sys_dept WHERE dept_code = ? AND deleted = 0 AND status = 1
                    """, deptCode.trim());
            if (rows.size() != 1) throw new IllegalArgumentException("科室编码不存在或已停用");
            if (hasText(deptName) && !Objects.equals(deptName.trim(), String.valueOf(rows.get(0).get("deptName")))) {
                throw new IllegalArgumentException("科室编码与科室名称不匹配");
            }
        } else {
            if (!hasText(deptName)) throw new IllegalArgumentException("deptCode is required");
            rows = jdbcTemplate.queryForList("""
                    SELECT dept_id AS deptId, dept_code AS deptCode, dept_name AS deptName
                      FROM sys_dept WHERE dept_name = ? AND deleted = 0 AND status = 1
                    """, deptName.trim());
            if (rows.isEmpty()) throw new IllegalArgumentException("科室不存在或已停用");
            if (rows.size() != 1) throw new IllegalArgumentException("科室名称不唯一，请使用科室编码");
        }
        Map<String, Object> department = rows.get(0);
        requireDepartment(((Number) department.get("deptId")).longValue());
        return department;
    }

    public void requireDepartment(Long deptId) {
        OperatorContext operator = operatorContextProvider.current();
        if (operator.canViewAllData()) return;
        StringBuilder where = new StringBuilder(" WHERE dept_id = ? AND deleted = 0 AND status = 1");
        List<Object> args = new java.util.ArrayList<>();
        args.add(deptId);
        dataScopeService.appendScope(where, args, "dept_id", null, true, false);
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sys_dept" + where, Long.class, args.toArray());
        if (count == null || count == 0) throw new AccessDeniedException("无权访问所选科室数据");
    }

    public void requireDestinationWarehouse(Long deptId, Long warehouseId) {
        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM warehouse w
                JOIN sys_dept d ON d.dept_id = w.dept_id AND d.campus_name = w.campus_name AND d.status=1 AND d.deleted=0
                 WHERE w.warehouse_id = ? AND w.dept_id = ? AND w.deleted = 0 AND w.status = 1
                   AND TRIM(w.campus_name) <> '' AND EXISTS (SELECT 1 FROM campus c WHERE c.campus_name = w.campus_name
                                AND c.deleted = 0 AND c.status = 1)
                """, Long.class, warehouseId, deptId);
        if (count == null || count != 1) {
            throw new IllegalArgumentException("请选择当前科室已关联且同属启用院区的收货库房");
        }
    }

    public void appendScope(StringBuilder where, List<Object> args, String deptColumn, String ownerColumn) {
        dataScopeService.appendScope(where, args, deptColumn, ownerColumn);
    }

    public void appendDepartmentOptionsScope(StringBuilder where, List<Object> args, String deptColumn) {
        dataScopeService.appendScope(where, args, deptColumn, null, true, false);
    }

    public boolean isUnrestricted() {
        return operatorContextProvider.current().canViewAllData();
    }

    private static boolean isAdministrator(OperatorContext operator) {
        return operator.roles().stream().anyMatch(role -> "admin".equalsIgnoreCase(role)
                || "ROLE_ADMIN".equalsIgnoreCase(role) || "ROLE_SYSTEM".equalsIgnoreCase(role));
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
