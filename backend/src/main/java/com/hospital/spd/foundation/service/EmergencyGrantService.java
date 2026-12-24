package com.hospital.spd.foundation.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.supplychain.service.DepartmentRequisitionAccessService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class EmergencyGrantService {
    public record Request(long userId,long roleId,int minutes,String reason) {}
    private final JdbcTemplate db;
    private final OperatorContextProvider actors;
    private final DepartmentRequisitionAccessService access;
    private final AuditLogService audit;
    public EmergencyGrantService(JdbcTemplate db,OperatorContextProvider actors,DepartmentRequisitionAccessService access,AuditLogService audit) {
        this.db=db; this.actors=actors; this.access=access; this.audit=audit;
    }
    private long actor() {
        access.requirePermission("user:assign-role");
        Long id=actors.current().userId();
        if (id==null || !access.isUnrestricted()) throw new AccessDeniedException("请使用全院角色分配权限");
        return id;
    }

    public Map<String,Object> list() {
        actor();
        return Map.of("conflicts",db.queryForList("""
                SELECT u.user_id AS userId,u.username,GROUP_CONCAT(d.role_name ORDER BY d.role_id) AS roleNames
                  FROM sys_user u JOIN sys_user_role ur ON ur.user_id=u.user_id
                  JOIN sys_role_duty d ON d.role_id=ur.role_id
                 WHERE u.deleted=0 GROUP BY u.user_id,u.username HAVING COUNT(DISTINCT d.duty)>1
                """),"grants",db.queryForList("""
                SELECT g.grant_id AS grantId,u.username,g.user_id AS userId,r.role_name AS roleName,
                       IF(g.status='active' AND g.expires_at<=NOW(6),'expired',g.status) AS status,
                       g.reason,g.requested_minutes AS minutes,g.expires_at AS expiresAt,
                       g.requester_id AS requesterId,a.username AS requesterName
                  FROM sys_emergency_grant g JOIN sys_user u ON u.user_id=g.user_id
                  JOIN sys_role r ON r.role_id=g.role_id LEFT JOIN sys_user a ON a.user_id=g.requester_id
                 ORDER BY g.grant_id DESC
                """),"roles",db.queryForList("""
                SELECT d.role_id AS roleId,d.role_name AS roleName,d.duty FROM sys_role_duty d
                  JOIN sys_role r ON r.role_id=d.role_id WHERE r.status=1 ORDER BY d.role_id
                """),"users",db.queryForList("SELECT user_id AS userId,username FROM sys_user WHERE deleted=0 AND status=1 ORDER BY username"));
    }

    static void checkAssignment(JdbcTemplate db,long user,List<Long> ids) {
        db.queryForList("SELECT user_id FROM sys_user WHERE user_id=? FOR UPDATE",user);
        Set<Long> proposed=new HashSet<>(ids==null?List.of():ids);
        var old=db.queryForList("SELECT role_id FROM sys_user_role WHERE user_id=? FOR UPDATE",Long.class,user);
        if (old.containsAll(proposed)) return;
        proposed.addAll(db.queryForList("SELECT role_id FROM sys_emergency_grant WHERE user_id=? AND status='active' AND expires_at>NOW(6) FOR UPDATE",Long.class,user));
        String marks=String.join(",",Collections.nCopies(proposed.size(),"?"));
        var duties=db.queryForList("SELECT duty FROM sys_role_duty WHERE role_id IN ("+marks+") FOR SHARE",String.class,proposed.toArray());
        if (new HashSet<>(duties).size()>1) throw new IllegalArgumentException("系统、业务和审计岗位互斥，请调整角色分配");
    }

    private void eligible(long user,long role) {
        if (db.queryForList("SELECT user_id FROM sys_user WHERE user_id=? AND status=1 AND deleted=0 FOR UPDATE",user).isEmpty())
            throw new IllegalArgumentException("用户不可用");
        if (db.queryForList("""
                SELECT r.role_id FROM sys_role r JOIN sys_role_duty d ON d.role_id=r.role_id
                 WHERE r.role_id=? AND r.status=1 AND d.duty='business' FOR SHARE
                """,role).isEmpty()) throw new IllegalArgumentException("仅可紧急授权启用的业务角色");
        var roles=db.queryForList("SELECT role_id FROM sys_user_role_effective WHERE user_id=?",Long.class,user);
        if (roles.contains(role)) throw new IllegalArgumentException("用户已拥有该角色");
        var next=new ArrayList<>(roles);
        next.add(role);
        checkAssignment(db,user,next);
    }

    @Transactional
    public Map<String,Object> apply(Request request) {
        long operator=actor();
        if (request.minutes()<1 || request.minutes()>1440 || request.reason()==null || request.reason().isBlank() || request.reason().length()>500)
            throw new IllegalArgumentException("请填写500字内的申请理由及1至1440分钟授权时长");
        eligible(request.userId(),request.roleId());
        db.update("INSERT INTO sys_emergency_grant(user_id,role_id,requester_id,requested_minutes,reason) VALUES(?,?,?,?,?)",
                request.userId(),request.roleId(),operator,request.minutes(),request.reason().trim());
        Long id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        audit.record("emergency_grant","apply",id,id.toString(),request.reason());
        return list();
    }

    @Transactional
    public Map<String,Object> decide(long id,String action) {
        long operator=actor();
        var rows=db.queryForList("SELECT * FROM sys_emergency_grant WHERE grant_id=? FOR UPDATE",id);
        if (rows.isEmpty()) throw new IllegalArgumentException("授权申请不存在");
        var row=rows.get(0);
        long user=((Number)row.get("user_id")).longValue();
        int changed;
        if ("revoke".equals(action)) {
            changed=db.update("UPDATE sys_emergency_grant SET status='revoked',revoked_at=NOW(6) WHERE grant_id=? AND status='active' AND expires_at>NOW(6)",id);
        } else {
            if (!List.of("approve","reject").contains(action) || !"pending".equals(row.get("status"))) throw new IllegalArgumentException("申请状态或操作无效");
            if (operator==user || operator==((Number)row.get("requester_id")).longValue()) throw new AccessDeniedException("申请人及受益人不能审批");
            boolean approve="approve".equals(action);
            if (approve) eligible(user,((Number)row.get("role_id")).longValue());
            changed=db.update("""
                    UPDATE sys_emergency_grant SET status=?,reviewer_id=?,reviewed_at=NOW(6),
                           expires_at=IF(?,DATE_ADD(NOW(6),INTERVAL requested_minutes MINUTE),NULL)
                     WHERE grant_id=? AND status='pending'
                    """,approve?"active":"rejected",operator,approve,id);
        }
        if (changed!=1) throw new IllegalArgumentException("授权状态已变更");
        audit.record("emergency_grant",action,id,Long.toString(id),"紧急授权操作");
        return list();
    }
}
