package com.hospital.spd.system.service;

import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.service.AuditLogService;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;

@Service
public class ReportSubscriptionService {
    private static final Set<String> CODES=Set.of("supplier-delivery-ledger","centralized-procurement-progress","inventory-movement-summary");
    private final JdbcTemplate db;
    private final AuditLogService audit;
    private final TransactionTemplate tx;

    public ReportSubscriptionService(JdbcTemplate db,AuditLogService audit,PlatformTransactionManager manager) {
        this.db=db;
        this.audit=audit;
        tx=new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private long user() {
        var op=audit.currentOperator();
        if (op.userId()==null || op.roles().contains("ROLE_SYSTEM")) throw new AccessDeniedException("请登录");
        return op.userId();
    }

    private record Receiver(DataScopeService scope,String key) {}

    // 后台调度没有请求上下文。与手动生成共用接收人的当前有效角色及本报表的数据范围。
    private Receiver receiver(long id,String code) {
        if (!CODES.contains(code)) throw new IllegalArgumentException("报表不支持订阅");
        var users=db.queryForList("SELECT username,dept_id FROM sys_user WHERE user_id=? AND deleted=0 AND status=1",id);
        if (users.isEmpty()) throw new AccessDeniedException("接收账号不可用");
        var grants=db.query("""
            SELECT DISTINCT r.role_id,r.data_scope FROM sys_user_role_effective g
              JOIN sys_role r ON r.role_id=g.role_id AND r.status=1 AND r.deleted=0
              JOIN sys_role_perm rp ON rp.role_id=r.role_id
              JOIN sys_permission p ON p.perm_id=rp.perm_id AND p.status=1 AND p.deleted=0
             WHERE g.user_id=? AND p.perm_code=? ORDER BY r.role_id
            """,(rs,n)->new OperatorContext.RoleScope(rs.getLong(1),rs.getInt(2)),id,code+"-report");
        if (grants.isEmpty()) throw new AccessDeniedException("接收人无该报表权限");
        var row=users.get(0);
        Long dept=row.get("dept_id") instanceof Number n?n.longValue():null;
        var op=new OperatorContext(id,row.get("username").toString(),null,java.util.List.of(),dept,null,grants);
        var scope=new DataScopeService(()->op);
        String key=dept+"/"+grants;
        if (!op.canViewAllData()) {
            var where=new StringBuilder("SELECT dept_id FROM sys_dept WHERE status=1 AND deleted=0");
            var args=new ArrayList<>();
            scope.appendScope(where,args,"dept_id",null);
            key+="/"+db.queryForList(where+" ORDER BY dept_id",Long.class,args.toArray());
        }
        return new Receiver(scope,key);
    }

    public Map<String,Object> status(String code) {
        long id=user();
        String scope=receiver(id,code).key;
        var rows=db.queryForList("""
            SELECT enabled,generated_on generatedOn,(enabled=1 AND scope_key=? AND workbook IS NOT NULL) ready
            FROM report_subscription WHERE user_id=? AND report_code=?
            """,scope,id,code);
        return rows.isEmpty()?Map.of("enabled",false,"ready",false):rows.get(0);
    }

    public void configure(String code,boolean enabled) {
        long id=user();
        tx.executeWithoutResult(s->{
            receiver(id,code);
            db.update("""
                INSERT INTO report_subscription(user_id,report_code,enabled) VALUES (?,?,?)
                ON DUPLICATE KEY UPDATE enabled=VALUES(enabled)
                """,id,code,enabled);
            audit.record("report_subscription",enabled?"enable":"disable",id,code,"本人订阅");
        });
    }

    public void generate(String code) {
        generate(user(),code,false);
    }

    private void generate(long id,String code,boolean scheduled) {
        LocalDate today=LocalDate.now(ZoneId.of("Asia/Shanghai"));
        tx.executeWithoutResult(s->{
            var rows=db.queryForList("""
                SELECT generated_on FROM report_subscription WHERE user_id=? AND report_code=? AND enabled=1 FOR UPDATE
                """,id,code);
            if (rows.isEmpty()) throw new IllegalArgumentException("请先开启该报表订阅");
            if (scheduled && today.toString().equals(String.valueOf(rows.get(0).get("generated_on")))) return;
            Receiver current=receiver(id,code);
            var reports=new RegulatoryReportCenterService(db,current.scope,audit);
            var params=Map.of("dateFrom",today.minusDays(30).toString(),"dateTo",today.minusDays(1).toString());
            byte[] bytes=switch(code) {
                case "supplier-delivery-ledger" -> reports.exportSupplierDeliveryLedger(params);
                case "centralized-procurement-progress" -> reports.exportCentralizedProcurementProgress(params);
                case "inventory-movement-summary" -> reports.exportInventoryMovementSummary(params);
                default -> throw new IllegalArgumentException("报表不支持订阅");
            };
            if (!current.key.equals(receiver(id,code).key)) throw new AccessDeniedException("接收人权限已变化");
            db.update("""
                UPDATE report_subscription SET generated_on=?,scope_key=?,workbook=? WHERE user_id=? AND report_code=?
                """,today,current.key,bytes,id,code);
            audit.record("report_subscription","generate",id,code,"按接收人权限生成");
        });
    }

    public byte[] download(String code) {
        long id=user();
        String scope=receiver(id,code).key;
        var rows=db.queryForList("""
            SELECT workbook FROM report_subscription WHERE user_id=? AND report_code=? AND enabled=1
              AND BINARY scope_key=BINARY ? AND workbook IS NOT NULL
            """,byte[].class,id,code,scope);
        if (rows.isEmpty()) throw new AccessDeniedException("没有可下载的订阅文件或数据权限已变化，请重新生成");
        audit.record("report_subscription","download",id,code,"下载本人订阅报表");
        return rows.get(0);
    }

    @Scheduled(cron="0 30 6 * * *",zone="Asia/Shanghai")
    public void daily() {
        for (var row:db.queryForList("SELECT user_id,report_code FROM report_subscription WHERE enabled=1")) {
            long id=((Number)row.get("user_id")).longValue();
            String code=row.get("report_code").toString();
            try {
                generate(id,code,true);
            } catch (RuntimeException e) {
                LoggerFactory.getLogger(getClass()).warn("订阅生成失败 user={} report={} reason={}",id,code,e.getClass().getSimpleName());
            }
        }
    }
}
