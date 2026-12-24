package com.hospital.spd.system.service;

import com.hospital.spd.common.service.AuditLogService;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@Service
public class JobWatch {
    private final JdbcTemplate db;
    private final AuditLogService audit;
    private final TransactionTemplate tx;
    private final ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r,"spd-job-health");
        t.setDaemon(true);
        return t;
    });
    public JobWatch(JdbcTemplate db,AuditLogService audit,PlatformTransactionManager manager) {
        this.db=db;
        this.audit=audit;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
    }

    @org.springframework.beans.factory.annotation.Autowired private org.springframework.beans.factory.BeanFactory jobs;

    @Scheduled(cron="0 */10 * * * *",zone="Asia/Shanghai")
    public void picking() {
        var now=LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
        run("picking",now.withMinute(now.getMinute()/10*10).withSecond(0).withNano(0).toString(),this::checkPicking);
    }
    private void checkPicking() {
        jobs.getBean(com.hospital.spd.supplychain.service.DepartmentPolicyService.class).checkPickingTimeouts();
    }

    @Scheduled(fixedDelay=60000)
    public void heartbeat() {
        boolean recovered=Boolean.TRUE.equals(tx.execute(status -> {
            // A process outage stops both threads. Preserve the gap before the first new heartbeat.
            var gap=db.queryForMap("""
                    SELECT TIMESTAMPDIFF(SECOND,heartbeat,NOW()) seconds_down,alarm_at
                    FROM spd_job_watch WHERE job_key='scheduler' FOR UPDATE
                    """);
            boolean stale=gap.get("seconds_down") instanceof Number n && n.longValue()>180;
            if(stale && gap.get("alarm_at")==null) {
                db.update("UPDATE spd_job_watch SET alarm_at=NOW() WHERE job_key='scheduler'");
                message("scheduler","health","alarm","检测到调度心跳中断 "+gap.get("seconds_down")+" 秒",null,null,null);
            }
            db.update("UPDATE spd_job_watch SET heartbeat=NOW() WHERE job_key='scheduler'");
            return stale || gap.get("alarm_at")!=null;
        }));
        if(recovered) inspect();
    }

    @EventListener
    public void start(ApplicationReadyEvent event) {
        if (!event.getApplicationContext().getEnvironment().getProperty("spd.jobs.enabled", Boolean.class, true)) return;
        monitor.scheduleWithFixedDelay(()->{
            try { inspect(); }
            catch(RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(JobWatch.class).error("健康检查失败 {}",e.getClass().getSimpleName());
            }
        },90,60,TimeUnit.SECONDS);
    }
    @PreDestroy public void stop() { monitor.shutdownNow(); }

    public void inspect() {
        tx.executeWithoutResult(s->{
            var rows=db.queryForList("""
                SELECT job_key,alarm_at,last_escalation,
                 TIMESTAMPDIFF(MINUTE,alarm_at,NOW()) age,
                 CASE WHEN job_key='scheduler' THEN TIMESTAMPDIFF(SECOND,COALESCE(heartbeat,enabled_at),NOW())>180
                  ELSE EXISTS(SELECT 1 FROM spd_job_run r WHERE r.job_key=w.job_key
                      AND (r.state='failed' OR (r.state='running' AND r.started_at<NOW()-INTERVAL 30 MINUTE)))
                 END unhealthy FROM spd_job_watch w ORDER BY job_key FOR UPDATE
                """);
            for(var row:rows) {
                String key=row.get("job_key").toString();
                boolean unhealthy="1".equals(row.get("unhealthy").toString());
                if(unhealthy && row.get("alarm_at")==null) {
                    db.update("UPDATE spd_job_watch SET alarm_at=NOW() WHERE job_key=?",key);
                    message(key,"health","alarm","任务异常，请检查执行记录与调度心跳",null,null,null);
                } else if(unhealthy && row.get("last_escalation")==null && ((Number)row.get("age")).longValue()>=15) {
                    db.update("UPDATE spd_job_watch SET last_escalation=NOW() WHERE job_key=?",key);
                    message(key,"health","escalation","异常持续超过15分钟，请升级处理",null,null,null);
                } else if(!unhealthy && row.get("alarm_at")!=null) {
                    db.update("UPDATE spd_job_watch SET alarm_at=NULL,last_escalation=NULL WHERE job_key=?",key);
                    message(key,"health","recovery","任务已恢复",null,null,null);
                    audit.record("job_watch","recovery",null,key,"恢复正常");
                }
            }
        });
    }

    public void run(String key,LocalDate date,Runnable work) { run(key,date.toString(),work); }
    public void run(String key,String period,Runnable work) {
        boolean acquired=Boolean.TRUE.equals(tx.execute(s->{
            db.queryForObject("SELECT job_key FROM spd_job_watch WHERE job_key=? FOR UPDATE",String.class,key);
            var states=db.queryForList("SELECT state FROM spd_job_run WHERE job_key=? AND period_key=? FOR UPDATE",String.class,key,period);
            if(states.isEmpty()) db.update("INSERT INTO spd_job_run(job_key,period_key,state) VALUES (?,?,'running')",key,period);
            else if(db.update("""
                    UPDATE spd_job_run SET state='running',started_at=NOW(),ended_at=NULL,attempts=attempts+1
                     WHERE job_key=? AND period_key=? AND state='failed'
                    """,key,period)==0) return false;
            return true;
        }));
        if(!acquired) return;
        try {
            work.run();
        } catch(RuntimeException e) {
            String reason=safeReason(e);
            tx.executeWithoutResult(s->db.update("""
                UPDATE spd_job_run SET state='failed',ended_at=NOW(),error_at=NOW(),error_text=?
                 WHERE job_key=? AND period_key=?
                """,reason,key,period));
            tx.executeWithoutResult(s->message(key,period,"failure",reason,null,null,null));
            throw e;
        }
        tx.executeWithoutResult(s->{
            db.update("UPDATE spd_job_run SET state='success',ended_at=NOW() WHERE job_key=? AND period_key=?",key,period);
            db.update("UPDATE spd_job_watch SET heartbeat=NOW() WHERE job_key=?",key);
        });
    }

    static String safeReason(RuntimeException e) {
        Throwable root=e;
        while(root.getCause()!=null && root.getCause()!=root) root=root.getCause();
        String hint=root instanceof java.sql.SQLException sql ? "数据库错误，SQLState "+sql.getSQLState()+"，错误码 "+sql.getErrorCode()
                : root instanceof java.net.SocketTimeoutException ? "外部请求超时"
                : root instanceof java.net.ConnectException ? "依赖服务连接失败"
                : e instanceof IllegalArgumentException ? "参数或业务规则校验失败"
                : "任务执行异常，请按时间核对服务日志";
        return root.getClass().getSimpleName()+" · "+hint;
    }

    void message(String key,String period,String kind,String body,Long warehouse,Long batch,Long manager) {
        var config=db.queryForMap("SELECT label,recipient_id,escalation_id FROM spd_job_watch WHERE job_key=?",key);
        Object user=manager!=null?manager:config.get("escalation".equals(kind)?"escalation_id":"recipient_id");
        if(user==null) user=db.queryForObject("SELECT MIN(user_id) FROM sys_user WHERE username='admin' AND deleted=0 AND status=1",Long.class);
        Long notice=null;
        if(user!=null && db.update("""
            INSERT INTO system_notice(title,content,published_by,recipient_id)
            SELECT ?,?,0,user_id FROM sys_user WHERE user_id=? AND deleted=0 AND status=1
            ""","SPD · "+config.get("label"),period+" "+body,user)==1)
            notice=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        db.update("""
            INSERT INTO spd_job_message(job_key,period_key,kind,message,recipient_id,notice_id,warehouse_id,batch_id)
            VALUES (?,?,?,?,?,?,?,?)
            """,key,period,kind,body,user,notice,warehouse,batch);
    }

    @Scheduled(cron="0 0 8 * * *",zone="Asia/Shanghai")
    public void expiry() {
        LocalDate today=LocalDate.now(ZoneId.of("Asia/Shanghai"));
        run("expiry",today,()->sendExpiry(today));
    }
    private void sendExpiry(LocalDate today) {
        tx.executeWithoutResult(s->{
            for(var row:db.queryForList("""
                    SELECT DISTINCT w.warehouse_id,w.warehouse_name,w.manager_user_id,b.batch_id,b.system_batch_no,
                        b.expire_date,p.product_name
                    FROM inventory_balance i JOIN inventory_batch b USING(batch_id)
                    JOIN product p ON p.product_id=i.product_id JOIN warehouse w USING(warehouse_id)
                    WHERE i.available_qty>0 AND w.status=1 AND w.deleted=0
                      AND b.expire_date BETWEEN CURRENT_DATE AND DATE_ADD(?,INTERVAL 30 DAY)
                    """,today)) {
                Long manager=row.get("manager_user_id") instanceof Number n?n.longValue():null;
                message("expiry",today.toString(),"expiry",row.get("warehouse_name")+" "+row.get("product_name")
                        +" 批次 "+row.get("system_batch_no")+" 有效期至 "+row.get("expire_date"),
                        ((Number)row.get("warehouse_id")).longValue(),((Number)row.get("batch_id")).longValue(),manager);
            }
        });
    }

    public Map<String,Object> dashboard() {
        return Map.of("tasks",db.queryForList("""
            SELECT w.*,u.real_name recipient,v.real_name escalation FROM spd_job_watch w
            LEFT JOIN sys_user u ON u.user_id=w.recipient_id LEFT JOIN sys_user v ON v.user_id=w.escalation_id
            ORDER BY w.job_key
            """),"runs",db.queryForList("""
            SELECT r.*,w.label FROM spd_job_run r JOIN spd_job_watch w USING(job_key)
            ORDER BY state='failed' DESC,started_at DESC LIMIT 200
            """),"messages",db.queryForList("""
            SELECT m.*,w.label,u.real_name recipient,r.read_at FROM spd_job_message m JOIN spd_job_watch w USING(job_key)
            LEFT JOIN sys_user u ON u.user_id=m.recipient_id
            LEFT JOIN system_notice_read r ON r.notice_id=m.notice_id AND r.user_id=m.recipient_id
            ORDER BY m.id DESC LIMIT 200
            """),"users",db.queryForList("SELECT user_id,username,real_name FROM sys_user WHERE status=1 AND deleted=0 ORDER BY username"));
    }
    public void configure(String key,long recipient,long escalation) {
        tx.executeWithoutResult(s->{
            for(long id : new long[]{recipient,escalation})
                if(db.queryForList("SELECT user_id FROM sys_user WHERE user_id=? AND status=1 AND deleted=0 FOR SHARE",Long.class,id).isEmpty())
                    throw new IllegalArgumentException("请选择有效的通知接收人");
            if(db.update("UPDATE spd_job_watch SET recipient_id=?,escalation_id=? WHERE job_key=?",recipient,escalation,key)!=1)
                throw new IllegalArgumentException("任务不存在");
            audit.record("job_watch","configure",null,key,"通知人 "+recipient+" 升级通知人 "+escalation);
        });
    }
    public void retry(String key,String period) {
        if(db.queryForList("SELECT state FROM spd_job_run WHERE job_key=? AND period_key=? AND state='failed'",String.class,key,period).isEmpty())
            throw new IllegalArgumentException("仅可补偿失败任务");
        LocalDate date=LocalDate.parse(period.substring(0,10));
        Runnable work=switch(key) {
            case "summary" -> ()->jobs.getBean(DailyInventorySummaryJob.class).execute(date);
            case "quota" -> ()->jobs.getBean(DailyQuotaStatisticsJob.class).execute(date);
            case "purchase" -> ()->jobs.getBean(com.hospital.spd.supplychain.service.ProcurementControlService.class).scan(date);
            case "picking" -> this::checkPicking;
            case "expiry" -> ()->sendExpiry(date);
            default -> throw new IllegalArgumentException("该任务不支持补偿");
        };
        audit.record("job_watch","retry",null,key,period);
        run(key,period,work);
        inspect();
    }
}
