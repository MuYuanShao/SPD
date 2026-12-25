package com.hospital.spd.foundation.service;

import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.supplychain.service.DepartmentRequisitionAccessService;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StaffProfileService {
    public record Input(String staffNo, String staffName, long deptId, String jobTitle, String username, int version) {}

    private final JdbcTemplate db;
    private final DepartmentRequisitionAccessService access;
    private final DataScopeService scope;
    private final AuditLogService audit;

    public StaffProfileService(JdbcTemplate db, DepartmentRequisitionAccessService access,
                               DataScopeService scope, AuditLogService audit) {
        this.db = db;
        this.access = access;
        this.scope = scope;
        this.audit = audit;
    }

    public Map<String,Object> list(Map<String,String> params) {
        access.requirePermission("user-management");
        var page = PageRequest.from(params);
        var args = new ArrayList<Object>();
        var sql = new StringBuilder("""
                FROM staff_profile p JOIN sys_dept d ON p.dept_id=d.dept_id
                LEFT JOIN sys_user u ON u.user_id=p.user_id AND u.deleted=0
                WHERE 1=1
                """);
        scope.appendScope(sql, args, "p.dept_id", null);
        if (!access.isUnrestricted()) sql.append(" AND (p.user_id IS NULL OR u.dept_id=p.dept_id)");
        String key = params.getOrDefault("keyword","").trim();
        if (!key.isEmpty()) {
            sql.append(" AND INSTR(CONCAT_WS(' ',p.staff_no,p.staff_name,p.job_title,d.dept_name,u.username),?)>0");
            args.add(key);
        }
        Long count = db.queryForObject("SELECT COUNT(*) " + sql,Long.class,args.toArray());
        args.add(page.size());
        args.add(page.offset());
        var rows = db.queryForList("""
                SELECT p.staff_id AS staffId,p.staff_no AS staffNo,p.staff_name AS staffName,
                       p.dept_id AS deptId,d.dept_name AS deptName,p.job_title AS jobTitle,
                       u.username,p.version
                """ + sql + " ORDER BY p.updated_at DESC,p.staff_id DESC LIMIT ? OFFSET ?",args.toArray());
        return PageResponse.of(rows, count == null ? 0 : count, page);
    }

    private static String field(String text, int max, String label) {
        String value = text == null ? "" : text.strip();
        if (value.isEmpty() || value.length() > max || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException(label + "不能为空、包含控制字符或超过" + max + "字");
        return value;
    }

    @Transactional
    public long save(Long id, Input input) {
        access.requirePermission(id == null ? "user:create" : "user:update");
        String no = field(input.staffNo(),50,"工号");
        String name = field(input.staffName(),50,"姓名");
        String job = field(input.jobTitle(),100,"岗位");
        var depts = new StringBuilder("SELECT dept_id FROM sys_dept WHERE deleted=0 AND status=1 AND dept_id=?");
        var args = new ArrayList<Object>();
        args.add(input.deptId());
        scope.appendScope(depts,args,"dept_id",null);
        if (db.queryForList(depts + " FOR SHARE",args.toArray()).isEmpty())
            throw new IllegalArgumentException("科室不可用或超出管理范围");
        Long account = null;
        if (input.username() != null && !input.username().isBlank()) {
            String username = field(input.username(),50,"账号");
            var ids = db.queryForList("""
                    SELECT user_id FROM sys_user WHERE deleted=0 AND status=1 AND username=?
                      AND (dept_id=? OR ?) FOR UPDATE
                    """,Long.class,username,input.deptId(),access.isUnrestricted());
            if (ids.size()!=1) throw new IllegalArgumentException("账号不存在、不可用或超出管理范围");
            account = ids.get(0);
        }
        try {
            if (id == null) {
                db.update("INSERT INTO staff_profile(staff_no,staff_name,dept_id,job_title,user_id) VALUES (?,?,?,?,?)",
                        no,name,input.deptId(),job,account);
                long created = db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
                audit.record("staff_profile","create",created,no,"人员建档，关联账号ID " + account);
                return created;
            }
            var update = new StringBuilder("""
                    UPDATE staff_profile SET staff_name=?,dept_id=?,job_title=?,user_id=?,version=version+1
                    WHERE staff_id=? AND version=? AND staff_no=?
                    """);
            var values = new ArrayList<Object>(Arrays.asList(name,input.deptId(),job,account,id,input.version(),no));
            scope.appendScope(update,values,"dept_id",null);
            if (!access.isUnrestricted()) {
                update.append(" AND (user_id IS NULL OR EXISTS (SELECT 1 FROM sys_user u WHERE u.user_id=staff_profile.user_id AND u.dept_id=staff_profile.dept_id AND u.deleted=0))");
            }
            if (db.update(update.toString(),values.toArray()) != 1)
                throw new IllegalArgumentException("人员档案已变更或超出管理范围，请刷新后重试");
            audit.record("staff_profile","update",id,no,"更新人员档案，关联账号ID " + account);
            return id;
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("工号已存在或该账号已关联其他人员");
        }
    }
}
