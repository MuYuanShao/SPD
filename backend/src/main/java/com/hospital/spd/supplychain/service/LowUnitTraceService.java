package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class LowUnitTraceService {
    private final JdbcTemplate db;
    private final OperatorContextProvider actors;

    public LowUnitTraceService(JdbcTemplate db, OperatorContextProvider actors) {
        this.db=db;
        this.actors=actors;
    }

    private long operator() {
        var actor=actors.current();
        if (actor==OperatorContext.system() || actor.userId()==null || !actor.canViewAllData()
                || actor.roles()==null || actor.roles().isEmpty()
                || actor.roles().stream().anyMatch(r->"ROLE_SUPPLIER".equalsIgnoreCase(r)||"supplier".equalsIgnoreCase(r)))
            throw new AccessDeniedException("仅限有全院权限的院内追溯人员");
        return actor.userId();
    }

    private static String code(String value) {
        if(value==null || value.isBlank() || value.length()>120 || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("请扫描有效单件码，最多120字符");
        return value.trim();
    }

    private void unused(String value) {
        if(!db.queryForList("""
                SELECT trace_code_id FROM udi_trace_code WHERE udi_code=? OR unique_code=? OR package_label_no=? FOR UPDATE
                """,value,value,value).isEmpty() || !db.queryForList("""
                SELECT correction_id FROM low_unit_correction WHERE old_code=? AND state='approved' FOR UPDATE
                """,value).isEmpty())
            throw new IllegalArgumentException("单件码已使用或曾被修正");
    }

    @Transactional
    public Map<String,Object> register(long parent,List<String> values) {
        long actor=operator();
        if(values==null || values.isEmpty()) throw new IllegalArgumentException("请扫描包内单件码");
        var codes=values.stream().map(LowUnitTraceService::code).sorted().toList();
        if(new HashSet<>(codes).size()!=codes.size()) throw new IllegalArgumentException("扫描码重复");
        var labels=db.queryForList("""
            SELECT l.label_id,l.label_no,l.package_quantity,l.warehouse_id
              FROM quota_package_label l JOIN product p ON p.product_id=l.product_id
              JOIN udi_trace_code tc ON tc.trace_code_id=l.trace_code_id AND tc.product_code=p.product_code
             WHERE l.trace_code_id=? AND tc.trace_scope='low_value_quota_pack' AND p.is_high_value=0
               AND l.status IN ('pending_print','available') FOR UPDATE
            """,parent);
        if(labels.size()!=1) throw new IllegalArgumentException("请在打印或出库前选择有效的低值包");
        var label=labels.get(0);
        var sources=db.queryForList("""
            SELECT batch_id, SUM(source_qty) qty FROM quota_package_label_source
             WHERE label_id=? GROUP BY batch_id FOR UPDATE
            """,label.get("label_id"));
        if(sources.size()!=1 || ((Number)sources.get(0).get("qty")).longValue()!=codes.size()
                || ((Number)label.get("package_quantity")).longValue()!=codes.size())
            throw new IllegalArgumentException("限单批次整包，扫码数量应等于包内最小单位数量");
        if(!db.queryForList("SELECT child_trace_id FROM low_unit_package WHERE parent_trace_id=? FOR UPDATE",parent).isEmpty())
            throw new IllegalArgumentException("该包已经登记单件码");
        long batch=((Number)sources.get(0).get("batch_id")).longValue();
        for(String udi:codes) {
            var previous=db.queryForList("""
                SELECT tc.trace_code_id FROM udi_trace_code tc JOIN low_unit_package link
                    ON tc.trace_code_id=link.child_trace_id
                 WHERE tc.udi_code=? AND tc.trace_scope='low_value_unit' AND tc.current_status='unpacked'
                   AND link.batch_id=? AND link.released_at IS NOT NULL
                 ORDER BY link.released_at DESC LIMIT 1 FOR UPDATE
                """,Long.class,udi,batch);
            long child;
            if(previous.isEmpty()) {
                unused(udi);
                String uid="LV-"+UUID.randomUUID();
                db.update("""
                    INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,spec_model,
                        manufacturer_name,supplier_name,batch_no,expire_date,current_location,current_department,current_status,
                        last_event_name,last_event_time)
                    SELECT ?,?,'low_value_unit',product_code,product_name,spec_model,manufacturer_name,supplier_name,
                        batch_no,expire_date,current_location,current_department,current_status,'单件组包',NOW()
                      FROM udi_trace_code WHERE trace_code_id=?
                    """,udi,uid,parent);
                child=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            } else {
                child=previous.get(0);
                db.update("""
                    UPDATE udi_trace_code c JOIN udi_trace_code p ON p.trace_code_id=?
                       SET c.current_location=p.current_location,c.current_department=p.current_department,
                           c.current_status=p.current_status,c.last_event_name='单件重新组包',c.last_event_time=NOW()
                     WHERE c.trace_code_id=?
                    """,parent,child);
            }
            db.update("INSERT INTO low_unit_package(parent_trace_id,child_trace_id,batch_id,bound_by) VALUES (?,?,?,?)",
                    parent,child,batch,actor);
            event(child,"单件组包",label.get("label_no").toString());
        }
        event(parent,"登记包内单件 "+codes.size()+" 件",label.get("label_no").toString());
        return Map.of("registered",codes.size());
    }

    private void event(long trace,String title,String ref) {
        db.update("""
            INSERT INTO udi_trace_event(trace_code_id,event_no,event_type,event_name,biz_no,operator_name,event_time)
            VALUES (?,?,'unit_trace',?,?,?,NOW())
            """,trace,UUID.randomUUID().toString(),title,ref,actors.current().username());
    }

    @Transactional
    public Map<String,Object> correct(long trace,String replacement,String reason) {
        long actor=operator();
        String proposed=code(replacement);
        if(reason==null || reason.isBlank() || reason.length()>200) throw new IllegalArgumentException("请填写修正原因，最多200字");
        var rows=db.queryForList("SELECT udi_code FROM udi_trace_code WHERE trace_code_id=? AND trace_scope='low_value_unit' FOR UPDATE",String.class,trace);
        if(rows.isEmpty()) throw new IllegalArgumentException("请选择低值单件");
        unused(proposed);
        if(!db.queryForList("SELECT correction_id FROM low_unit_correction WHERE pending_trace=? FOR UPDATE",trace).isEmpty())
            throw new IllegalArgumentException("该单件已有待审核申请");
        db.update("INSERT INTO low_unit_correction(trace_code_id,old_code,proposed_code,reason,applicant) VALUES (?,?,?,?,?)",
                trace,rows.get(0),proposed,reason.trim(),actor);
        long id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        event(trace,"单件码修正申请","CX-"+id);
        return Map.of("correctionId",id,"status","pending");
    }

    public List<Map<String,Object>> pending() {
        operator();
        return db.queryForList("""
            SELECT c.correction_id correctionId,c.old_code oldCode,c.proposed_code proposedCode,c.reason,
                   tc.unique_code uniqueCode,tc.product_name productName,c.applicant
              FROM low_unit_correction c JOIN udi_trace_code tc USING(trace_code_id)
             WHERE c.state='pending' ORDER BY c.correction_id LIMIT 200
            """);
    }

    @Transactional
    public Map<String,Object> review(long id,boolean approve) {
        long actor=operator();
        var rows=db.queryForList("SELECT * FROM low_unit_correction WHERE correction_id=? AND state='pending' FOR UPDATE",id);
        if(rows.size()!=1) throw new IllegalArgumentException("申请不存在或已处理");
        var row=rows.get(0);
        if(((Number)row.get("applicant")).longValue()==actor) throw new AccessDeniedException("申请人不能审核本人申请");
        long trace=((Number)row.get("trace_code_id")).longValue();
        if(approve) {
            unused(row.get("proposed_code").toString());
            if(db.update("""
                UPDATE udi_trace_code SET udi_code=?,last_event_name='单件码修正',last_event_time=NOW()
                 WHERE trace_code_id=? AND trace_scope='low_value_unit' AND udi_code=?
                """,row.get("proposed_code"),trace,row.get("old_code"))!=1)
                throw new IllegalArgumentException("原码已变更，请重新核对");
        }
        String state=approve?"approved":"rejected";
        db.update("UPDATE low_unit_correction SET state=?,reviewer=?,reviewed_at=NOW(6) WHERE correction_id=?",state,actor,id);
        event(trace,approve?"单件码修正通过":"单件码修正驳回","CX-"+id);
        return Map.of("status",state);
    }
}
