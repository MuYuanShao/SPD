package com.hospital.spd.system.service;

import com.hospital.spd.common.RbacAuthorizationService;
import com.hospital.spd.common.service.AuditLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.List;
import java.util.Map;

@Service
public class SupplierPerformanceService {
    private final JdbcTemplate db;
    private final AuditLogService audit;
    private final RbacAuthorizationService auth;
    private static final String MENU = "supplier-performance";
    private static final String AUDIENCE = """
        SELECT DISTINCT u.user_id id, CONCAT(u.username,' · ',COALESCE(u.real_name,'')) name
          FROM sys_user u JOIN sys_user_role_effective g ON g.user_id=u.user_id
          JOIN sys_role r ON r.role_id=g.role_id AND r.status=1 AND r.deleted=0
          JOIN sys_role_perm rp ON rp.role_id=r.role_id
          JOIN sys_permission p ON p.perm_id=rp.perm_id AND p.status=1 AND p.deleted=0
         WHERE u.status=1 AND u.deleted=0 AND p.perm_code='supplier-performance'
           AND NOT EXISTS (
               SELECT 1 FROM sys_user_role_effective x
               JOIN sys_role y ON y.role_id=x.role_id AND y.status=1 AND y.deleted=0
               LEFT JOIN sys_role_perm z ON z.role_id=y.role_id
               LEFT JOIN sys_permission perm ON perm.perm_id=z.perm_id AND perm.deleted=0 AND perm.status=1
               WHERE x.user_id=u.user_id AND (y.role_code='admin' OR perm.perm_code IN
                     ('supplier-performance:write','supplier-performance:review')))
        """;

    public SupplierPerformanceService(JdbcTemplate db, AuditLogService audit, RbacAuthorizationService auth) {
        this.db=db;
        this.audit=audit;
        this.auth=auth;
    }

    public record Draft(long supplierId,String period,Integer score,String explanation,
                        String audience,Long recipientId,boolean appealEnabled) {}

    private long actor() {
        var op=audit.currentOperator();
        if (op.userId()==null || op.roles().contains("ROLE_SYSTEM")) throw new AccessDeniedException("请登录");
        return op.userId();
    }

    private boolean allowed(String code) {
        var op=audit.currentOperator();
        return op.roles().contains("ROLE_ADMIN") || auth.permissionCodes(actor()).contains(code);
    }

    private void requireStaff(String action) {
        if (!allowed(MENU+":"+action) || !audit.currentOperator().canViewAllData())
            throw new AccessDeniedException("需要相应的全院绩效管理权限");
    }

    public Map<String,Object> list() {
        long user=actor();
        if (!allowed(MENU)) throw new AccessDeniedException("无绩效查看权限");
        boolean write=allowed(MENU+":write") && audit.currentOperator().canViewAllData();
        boolean review=allowed(MENU+":review") && audit.currentOperator().canViewAllData();
        boolean staff=write || review;
        var rows=db.queryForList("""
            SELECT x.id,s.supplier_name supplierName,x.period_key period,x.score,x.explanation,x.audience,
                   x.state,x.appeal_enabled appealEnabled,x.appeal_text appealText,x.reviewed_at reviewedAt,
                   IF(?,u.username,NULL) recipient,IF(?,x.creator_id<>?,0) canReview
            FROM supplier_performance x JOIN supplier s ON s.supplier_id=x.supplier_id
            LEFT JOIN sys_user u ON u.user_id=x.recipient_id
            WHERE ? OR (x.state='published' AND x.audience='supplier' AND x.recipient_id=?
                  AND s.status=1 AND s.deleted=0 AND u.status=1 AND u.deleted=0)
            ORDER BY x.state='pending' DESC,x.id DESC LIMIT 300
            """,staff,review,user,staff,user);
        return Map.of("rows",rows,"write",write,"staff",staff,
                "suppliers",write?db.queryForList("SELECT supplier_id id,supplier_name name FROM supplier WHERE deleted=0 AND status=1 ORDER BY supplier_name"):List.of(),
                "recipients",write?db.queryForList(AUDIENCE+" ORDER BY name"):List.of());
    }

    private void validateRecipient(Long recipient) {
        if (recipient==null || db.queryForList(AUDIENCE+" AND u.user_id=?",recipient).isEmpty())
            throw new IllegalArgumentException("请选择已授权的绩效接收账号");
    }

    private static String text(String value) {
        if (value==null || value.isBlank() || value.length()>500) throw new IllegalArgumentException("请输入不超过500字的说明");
        return value.trim();
    }

    @Transactional
    public void draft(Draft d) {
        requireStaff("write");
        if (d.period==null || !d.period.matches("[0-9]{4}-(0[1-9]|1[0-2])") || YearMonth.parse(d.period).isAfter(YearMonth.now())
                || d.score==null || d.score<0 || d.score>100)
            throw new IllegalArgumentException("请填写有效考核月份和0至100分的评分");
        if ("supplier".equals(d.audience)) validateRecipient(d.recipientId);
        else if (!"internal".equals(d.audience) || d.appealEnabled || d.recipientId!=null)
            throw new IllegalArgumentException("院内范围不允许指定外部账号或开启申诉");
        int added=db.update("""
            INSERT INTO supplier_performance(supplier_id,period_key,score,explanation,audience,recipient_id,appeal_enabled,creator_id)
            SELECT supplier_id,?,?,?,?,?,?,? FROM supplier WHERE supplier_id=? AND status=1 AND deleted=0
            """,d.period,d.score,text(d.explanation),d.audience,d.recipientId,d.appealEnabled,actor(),d.supplierId);
        if (added!=1) throw new IllegalArgumentException("供应商不可用");
        audit.record("supplier_performance","submit",db.queryForObject("SELECT LAST_INSERT_ID()",Long.class),d.period,d.audience);
    }

    @Transactional
    public void review(long id,boolean publish) {
        requireStaff("review");
        var rows=db.queryForList("""
            SELECT supplier_id,recipient_id FROM supplier_performance WHERE id=? AND state='pending' AND creator_id<>? FOR UPDATE
            """,id,actor());
        if (rows.size()!=1) throw new IllegalArgumentException("仅可审核其他人提交的待审结果");
        var row=rows.get(0);
        if (publish && row.get("recipient_id") instanceof Number n) {
            validateRecipient(n.longValue());
            // 同一接收账号不能跨供应商接收已发布结果。
            db.queryForObject("SELECT user_id FROM sys_user WHERE user_id=? FOR UPDATE",Long.class,n.longValue());
            if (!db.queryForList("""
                    SELECT id FROM supplier_performance WHERE recipient_id=? AND state='published' AND supplier_id<>? FOR UPDATE
                    """,n.longValue(),row.get("supplier_id")).isEmpty())
                throw new IllegalArgumentException("该接收账号已关联其他供应商");
        }
        String state=publish?"published":"rejected";
        db.update("UPDATE supplier_performance SET state=?,reviewer_id=?,reviewed_at=NOW() WHERE id=?",state,actor(),id);
        audit.record("supplier_performance",state,id,String.valueOf(id),"绩效审核");
    }

    @Transactional
    public void appeal(long id,String reason) {
        if (!allowed(MENU) || db.update("""
            UPDATE supplier_performance x JOIN supplier s ON s.supplier_id=x.supplier_id
            JOIN sys_user u ON u.user_id=x.recipient_id SET x.appeal_text=?,x.appealed_at=NOW()
            WHERE x.id=? AND x.recipient_id=? AND x.state='published' AND x.audience='supplier'
              AND x.appeal_enabled=1 AND x.appeal_text IS NULL AND s.status=1 AND s.deleted=0 AND u.status=1 AND u.deleted=0
            """,text(reason),id,actor())!=1)
            throw new AccessDeniedException("无申诉权限或该结果已申诉");
        audit.record("supplier_performance","appeal",id,String.valueOf(id),"提交绩效申诉");
    }
}
