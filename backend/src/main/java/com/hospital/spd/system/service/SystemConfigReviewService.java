package com.hospital.spd.system.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.supplychain.service.DepartmentRequisitionAccessService;
import com.hospital.spd.system.SystemConfigRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
@Transactional
public class SystemConfigReviewService {
    private final JdbcTemplate db;
    private final SystemConfigService configs;
    private final AuditLogService audit;
    private final DepartmentRequisitionAccessService access;
    private final ObjectMapper json = new ObjectMapper();

    public SystemConfigReviewService(JdbcTemplate db,SystemConfigService configs,AuditLogService audit,
                                     DepartmentRequisitionAccessService access) {
        this.db=db; this.configs=configs; this.audit=audit; this.access=access;
    }

    private long operator(boolean review) {
        access.requirePermission("system-config:write");
        if(review) access.requirePermission("system-config:approve");
        return Objects.requireNonNull(audit.currentOperator().userId());
    }

    private Map<String,Object> current(Long id) {
        if(id==null) return Map.of();
        var rows=db.queryForList("""
            SELECT config_key,risk_level,SHA2(JSON_ARRAY(config_type,scope_type,scope_id,config_key,
                   config_value,effective_mode,effective_time,expire_time,risk_level,status),256) fingerprint
              FROM system_config WHERE config_id=? AND deleted=0 FOR UPDATE
            """,id);
        if(rows.isEmpty()) throw new IllegalArgumentException("配置不存在");
        return rows.get(0);
    }

    private String schedule(SystemConfigRequest request) {
        if(request==null || !"scheduled".equals(request.effectiveMode())) return null;
        String time=request.scheduledAt();
        try {
            var parsed=java.time.LocalDateTime.parse(time.replace(' ','T'));
            if(time.length()!=19 || !Boolean.TRUE.equals(db.queryForObject(
                    "SELECT CAST(? AS DATETIME)>NOW()",Boolean.class,time))
                    || (request.expireTime()!=null && !request.expireTime().isBlank()
                        && parsed.toLocalDate().isAfter(java.time.LocalDate.parse(request.expireTime()))))
                throw new IllegalArgumentException("生效时间须晚于当前时间且不晚于失效日期");
        } catch(java.time.DateTimeException | NullPointerException ex) {
            throw new IllegalArgumentException("请指定有效的定时生效时间");
        }
        return time;
    }

    public Map<String,Object> preview(Long id,SystemConfigRequest request) {
        operator(false);
        SystemConfigService.validate(request);
        SystemConfigService.validateMcpConnection(request);
        String due=schedule(request);
        var old=current(id);
        var result=new LinkedHashMap<String,Object>();
        String key=request.configKey().trim();
        var scopes=db.queryForList("""
            SELECT config_id,scope_type,scope_id,risk_level,status FROM system_config
             WHERE config_key=? AND config_type=? AND deleted=0 ORDER BY config_id
            """,key,request.configType().trim());
        result.put("original",id==null?Map.of():db.queryForMap("""
            SELECT config_key,scope_type,scope_id,risk_level,status FROM system_config WHERE config_id=?
            """,id));
        result.put("scopes",scopes);
        result.put("approval",high(request,old,key));
        result.put("due",due==null?"实时":due);
        result.put("blocked",!db.queryForList("""
            SELECT review_id FROM system_config_review WHERE state IN ('pending','scheduled')
              AND (config_id=? OR config_key=?)
            """,id,key).isEmpty());
        return result;
    }

    private boolean high(SystemConfigRequest request,Map<String,Object> old,String key) {
        String risk=request==null?"":Objects.toString(request.riskLevel(),"").strip().toLowerCase(Locale.ROOT);
        if(!List.of("","low","medium","high").contains(risk)) throw new IllegalArgumentException("风险等级无效");
        return "high".equals(risk) || "high".equalsIgnoreCase(Objects.toString(old.get("risk_level"),"").strip())
                || !db.queryForList("SELECT config_id FROM system_config WHERE config_key=? AND risk_level='high' AND deleted=0 FOR UPDATE",key).isEmpty();
    }

    public List<Map<String,Object>> schedules() {
        operator(false);
        return db.queryForList("""
            SELECT review_id,config_key,applicant,reviewer,state,scheduled_at,applied_at
              FROM system_config_review WHERE scheduled_at IS NOT NULL
             ORDER BY state IN ('pending','scheduled') DESC,scheduled_at DESC LIMIT 300
            """);
    }

    public Map<String,Object> submit(Long id,SystemConfigRequest request,Integer status) {
        long actor=operator(false);
        if(status==null) {
            if(request==null) throw new IllegalArgumentException("请填写配置");
            SystemConfigService.validate(request);
            SystemConfigService.validateMcpConnection(request);
        } else if(id==null || status<0 || status>1) throw new IllegalArgumentException("状态无效");
        // Serialize proposal checks with decisions, including new keys without a live row.
        lockQueue();
        var old=current(id);
        String key=status!=null?old.get("config_key").toString():request.configKey().trim();
        String action=status!=null?"status":id==null?"create":"update";
        if(!db.queryForList("""
                SELECT review_id FROM system_config_review WHERE state IN ('pending','scheduled')
                 AND (config_id=? OR config_key=?) FOR UPDATE
                """,id,key).isEmpty()) throw new IllegalArgumentException("此参数有待审申请或待生效计划，请先处理");
        boolean high=high(request,old,key);
        String due=schedule(request);
        if(high || due!=null) {
            String payload;
            try {payload=json.writeValueAsString(status==null?request:status);}
            catch(Exception ex){throw new IllegalArgumentException("参数内容无效");}
            db.update("""
                INSERT INTO system_config_review(config_id,config_key,action_kind,proposed,before_hash,applicant,state,scheduled_at)
                VALUES(?,?,?,CAST(? AS JSON),?,?,?,?)
                """,id,key,action,payload,old.get("fingerprint"),actor,high?"pending":"scheduled",due);
            long review=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            notifyChange(review,key,high?"高风险参数待审批":"参数已排期",actor,actor);
            return Map.of("pending",high,"scheduled",due!=null,"reviewId",review);
        }
        var result=apply(id,request,status);
        notifyChange(id,key,"系统参数已变更",actor,actor);
        return result;
    }

    private void lockQueue() {
        if(db.queryForList("SELECT perm_id FROM sys_permission WHERE perm_code='system-config:approve' FOR UPDATE").isEmpty())
            throw new IllegalArgumentException("未部署参数审批权限");
    }

    public List<Map<String,Object>> pending() {
        operator(true);
        return db.queryForList("""
            SELECT r.review_id,r.config_key,r.action_kind,r.applicant,r.created_at,r.proposed,
                   c.config_key old_key,c.scope_type,c.scope_id,c.config_value,c.risk_level,c.status
              FROM system_config_review r LEFT JOIN system_config c ON c.config_id=r.config_id
             WHERE r.state='pending' ORDER BY r.review_id
            """);
    }

    public void decide(long review,boolean approve) {
        long actor=operator(true);
        lockQueue();
        var rows=db.queryForList("SELECT * FROM system_config_review WHERE review_id=? AND state='pending' FOR UPDATE",review);
        if(rows.isEmpty()) throw new IllegalArgumentException("申请不存在或已处理");
        var row=rows.get(0);
        long applicant=((Number)row.get("applicant")).longValue();
        if(actor==applicant) throw new IllegalArgumentException("须由其他有权限人员审批");
        Long id=row.get("config_id") instanceof Number n?n.longValue():null;
        boolean later=approve && row.get("scheduled_at")!=null && Boolean.TRUE.equals(db.queryForObject(
                "SELECT scheduled_at>NOW() FROM system_config_review WHERE review_id=?",Boolean.class,review));
        if(approve && !later) applyProposal(row,id);
        db.update("""
                UPDATE system_config_review SET state=?,reviewer=?,reviewed_at=NOW(),applied_at=IF(?,NOW(),NULL)
                 WHERE review_id=?
                """,later?"scheduled":approve?"approved":"rejected",actor,approve&&!later,review);
        notifyChange(review,row.get("config_key").toString(),later?"参数审批通过已排期":approve?"参数审批通过":"参数审批驳回",actor,applicant);
    }

    private void applyProposal(Map<String,Object> row,Long id) {
        var old=current(id);
        if(!Objects.equals(old.get("fingerprint"),row.get("before_hash")))
            throw new IllegalArgumentException("正式配置已变化，请重新提交");
        String payload=row.get("proposed").toString();
        if("status".equals(row.get("action_kind"))) {
            apply(id,null,Integer.valueOf(payload));
            return;
        }
        SystemConfigRequest request;
        try {request=json.readValue(payload,SystemConfigRequest.class);}
        catch(Exception ex){throw new IllegalArgumentException("申请内容无法解析");}
        if(row.get("scheduled_at")!=null && request.expireTime()!=null && !request.expireTime().isBlank()
                && Boolean.TRUE.equals(db.queryForObject("SELECT CAST(? AS DATE)<CURRENT_DATE",Boolean.class,request.expireTime())))
            throw new IllegalArgumentException("计划已过期");
        apply(id,request,null);
        if(row.get("scheduled_at")!=null && id!=null)
            db.update("UPDATE system_config SET effective_time=NOW() WHERE config_id=?",id);
    }

    void activate(long review,boolean failed) {
        lockQueue();
        var rows=db.queryForList("""
            SELECT * FROM system_config_review WHERE review_id=? AND state='scheduled'
             AND scheduled_at<=NOW() FOR UPDATE
            """,review);
        if(rows.isEmpty()) return;
        var row=rows.get(0);
        long applicant=((Number)row.get("applicant")).longValue();
        String key=row.get("config_key").toString();
        if(!failed) {
            Long id=row.get("config_id") instanceof Number n?n.longValue():null;
            if(row.get("reviewer")==null && high(null,current(id),key))
                throw new IllegalArgumentException("参数风险已变化");
            applyProposal(row,id);
        }
        db.update("UPDATE system_config_review SET state=?,applied_at=IF(?,NULL,NOW()) WHERE review_id=?",
                failed?"failed":"applied",failed,review);
        notifyChange(review,key,failed?"参数定时生效失败，请核对后重新提交":"参数已定时生效",applicant,applicant);
    }

    private Map<String,Object> apply(Long id,SystemConfigRequest request,Integer status) {
        if(status!=null) return configs.updateStatus(id,status);
        return id==null?configs.create(request):configs.update(id,request);
    }

    private void notifyChange(Long id,String key,String title,long actor,long applicant) {
        audit.record("system_config",title,id,key,title);
        db.update("""
            INSERT INTO system_notice(title,content,published_by,recipient_id)
            SELECT DISTINCT ?,?, ?,u.user_id FROM sys_user u
              LEFT JOIN sys_user_role_effective ur ON ur.user_id=u.user_id
              LEFT JOIN sys_role r ON r.role_id=ur.role_id AND r.status=1 AND r.deleted=0
              LEFT JOIN sys_role_perm rp ON rp.role_id=r.role_id
              LEFT JOIN sys_permission p ON p.perm_id=rp.perm_id AND p.status=1 AND p.deleted=0
             WHERE u.status=1 AND u.deleted=0 AND (u.user_id=? OR r.role_code='ROLE_ADMIN'
                 OR p.perm_code IN ('system-config:write','system-config:approve'))
            """,title,"配置键 "+key+"，请在系统配置中核对。",actor,applicant);
    }
}
