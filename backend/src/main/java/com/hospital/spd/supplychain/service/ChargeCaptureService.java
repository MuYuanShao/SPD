package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.security.access.AccessDeniedException;
import java.util.*;

@Service
public class ChargeCaptureService {
    public record Input(String requestKey,int version,String patientNo,String uniqueCode,String udiCode,boolean submit) {}
    private final JdbcTemplate db;
    private final OperatorContextProvider operators;
    private final OperationalHighValueModule billing;
    private final SupplyChainSupport stock;
    private final TransactionTemplate tx;

    public ChargeCaptureService(JdbcTemplate db, OperatorContextProvider operators, OperationalHighValueModule billing,
                                SupplyChainSupport stock, PlatformTransactionManager manager) {
        this.db=db; this.operators=operators; this.billing=billing; this.stock=stock;
        tx=new TransactionTemplate(manager);
    }

    private long owner() {
        var user=operators.current();
        if(user.userId()==null || user.roles()==null || user.roles().stream().anyMatch(r->r.equalsIgnoreCase("supplier")||r.equalsIgnoreCase("ROLE_SUPPLIER")))
            throw new AccessDeniedException("仅限院内计费人员");
        return user.userId();
    }

    public List<Map<String,Object>> pending() {
        return db.queryForList("""
            SELECT request_key requestKey,version,CONCAT('***',RIGHT(patient_no,2)) patientHint,
                   unique_code uniqueCode,udi_code udiCode,state,updated_at updatedAt FROM charge_capture
             WHERE owner_id=? AND state IN ('draft','exception') ORDER BY updated_at DESC
            """,owner());
    }

    private String code(String raw,int max) {
        String value=Objects.toString(raw,"").trim();
        if(value.length()>max) throw new IllegalArgumentException("录入内容过长");
        return value;
    }

    @org.springframework.beans.factory.annotation.Value("${SPD_INTERNAL_BILLING_ENABLED:false}")
    private boolean internalBilling;

    public boolean internalEnabled() {
        owner();
        return internalBilling;
    }

    public Map<String,Object> charge(Input input) {
        if (!internalEnabled()) throw new AccessDeniedException("未启用院内独立计费");
        if (!input.submit()) throw new IllegalArgumentException("请确认院内计费");
        return save(input,true);
    }

    public Map<String,Object> save(Input input) {
        return save(input,false);
    }

    private Map<String,Object> save(Input input,boolean internal) {
        long user=owner();
        String patient=code(input.patientNo(),50),unique=code(input.uniqueCode(),128),udi=code(input.udiCode(),256);
        if(input.requestKey()==null || !input.requestKey().matches("[a-f0-9]{32}") || input.version()<0 ||
                (patient.isEmpty() && unique.isEmpty() && udi.isEmpty())) throw new IllegalArgumentException("请录入患者号或实物码");
        boolean complete=!patient.isEmpty() && (!unique.isEmpty() || !udi.isEmpty());
        try {
            return tx.execute(s->{
                var saved=persist(input,user,patient,unique,udi,
                        !input.submit() ? "draft" : complete ? "bound" : "exception");
                if (!internal || !complete) return saved;
                // bindPatient locks the product and resolves the operator's department scope first.
                var prices=db.queryForList("""
                        SELECT c.id,p.retail_price,t.unique_code FROM charge_capture c
                          JOIN udi_trace_code t ON t.trace_code_id=c.trace_code_id
                          JOIN product p ON p.product_code=t.product_code
                         WHERE c.owner_id=? AND c.request_key=? AND p.deleted=0 AND p.status=1
                           AND p.is_chargeable=1 AND p.is_high_value=1 AND p.retail_price>=0.005
                         FOR UPDATE
                        """,user,input.requestKey());
                if(prices.size()!=1) throw new IllegalArgumentException("请核对高值收费属性及医院目录零售价");
                var item=prices.get(0);
                var posted=billing.receiveBillingCallback(Map.of(
                        "sourceSystem","SPD_INTERNAL","externalChargeNo","SPD-"+user+"-"+input.requestKey(),
                        "uniqueCode",item.get("unique_code"),"patientNo",patient,"quantity",1,
                        "amount",item.get("retail_price")));
                if (!"charged".equals(posted.get("status")) || !Boolean.FALSE.equals(posted.get("idempotent")))
                    throw new IllegalArgumentException("已有计费记录，请核对明细");
                stock.writeAudit("charge_capture","internal_charge",((Number)item.get("id")).longValue(),input.requestKey(),"院内独立计费 "+posted.get("chargeNo"));
                return Map.<String,Object>of("state","charged","chargeNo",posted.get("chargeNo"),"amount",posted.get("amount"));
            });
        } catch (BindingRejected ex) {
            return tx.execute(s->persist(input,user,patient,unique,udi,"exception"));
        }
    }

    private static class BindingRejected extends RuntimeException {}

    private Map<String,Object> persist(Input input,long user,String patient,String unique,String udi,String state) {
        if(input.version()==0) db.update("""
            INSERT INTO charge_capture(owner_id,request_key,state) VALUES (?,?,'draft')
            ON DUPLICATE KEY UPDATE id=id
            """,user,input.requestKey());
        var rows=db.queryForList("SELECT * FROM charge_capture WHERE owner_id=? AND request_key=? FOR UPDATE",user,input.requestKey());
        if(rows.size()!=1) throw new IllegalArgumentException("暂存记录不存在");
        var row=rows.get(0);
        long id=((Number)row.get("id")).longValue();
        if("bound".equals(row.get("state")) || ((Number)row.get("version")).intValue()!=input.version())
            throw new IllegalArgumentException("记录已处理或已变更，请刷新待办");
        Long trace=null;
        if("bound".equals(state)) {
            try {
                var result=billing.bindPatient(Map.of("patientNo",patient,"uniqueCode",unique,"udiCode",udi));
                trace=db.queryForObject("SELECT trace_code_id FROM udi_trace_code WHERE unique_code=? AND trace_scope='high_value'",
                        Long.class,result.get("uniqueCode"));
            } catch(IllegalArgumentException e) { throw new BindingRejected(); }
        }
        db.update("""
            UPDATE charge_capture SET patient_no=?,unique_code=?,udi_code=?,trace_code_id=?,state=?,version=version+1 WHERE id=?
            """,patient,unique,udi,trace,state,id);
        stock.writeAudit("charge_capture",state,id,input.requestKey(),"计费采集状态更新");
        return Map.of("state",state,"version",input.version()+1);
    }
}
