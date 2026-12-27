package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.common.JdbcPageQuery;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class ChargeCostService {
    private final JdbcTemplate db;
    private final AuditLogService audit;
    private final DepartmentRequisitionAccessService access;
    public ChargeCostService(JdbcTemplate db,AuditLogService audit,DepartmentRequisitionAccessService access){
        this.db=db;
        this.audit=audit;
        this.access=access;
    }
    public List<Map<String,Object>> rules(){
        return db.queryForList("SELECT scenario,basis FROM charge_cost_rule ORDER BY scenario");
    }
    public record Rule(String scenario,String basis){}
    @Transactional
    public void save(Rule rule){
        requireAll();
        if(!Set.of("surgery","routine","low_value").contains(Objects.toString(rule.scenario,""))
                ||!Set.of("actual","patient","ordering","executing").contains(Objects.toString(rule.basis,"")))
            throw new IllegalArgumentException("归属规则无效");
        db.update("UPDATE charge_cost_rule SET basis=? WHERE scenario=?",rule.basis,rule.scenario);
        audit.record("charge_cost","configure",null,rule.scenario,rule.basis);
    }
    private void requireAll(){
        access.requirePermission("system-config:write");
        if(!audit.currentOperator().canViewAllData())throw new org.springframework.security.access.AccessDeniedException("需要全院权限");
    }
    @Transactional(readOnly=true)
    public PageResponse<Map<String,Object>> pending(PageRequest page){
        requireAll();
        return JdbcPageQuery.fetch(db,page,"""
            SELECT b.charge_detail_id AS id, CONCAT('LV-',b.charge_detail_id) AS chargeNo,
                   h.product_name AS productName, h.dept_name AS actualDept, b.cost_basis AS basis
            ""","""
              FROM low_value_his_binding b JOIN his_charge_detail h USING(charge_detail_id)
             WHERE b.cost_basis IS NOT NULL AND b.cost_dept_id IS NULL AND b.refunded_at IS NULL AND h.status='charged'
            """," ORDER BY b.charge_detail_id", List.of());
    }
    public record Completion(long id, String deptCode){}
    @Transactional
    public void complete(Completion input){
        requireAll();
        var code=Objects.toString(input.deptCode(),"").trim();
        if(code.isEmpty() || code.length()>80)throw new IllegalArgumentException("请填写有效科室编码");
        int count=db.update("""
             UPDATE low_value_his_binding b JOIN his_charge_detail h USING(charge_detail_id)
               JOIN sys_dept d ON d.dept_code=? AND d.status=1 AND d.deleted=0
                SET b.cost_dept_id=d.dept_id,b.cost_dept=d.dept_name
              WHERE b.charge_detail_id=? AND b.cost_basis IS NOT NULL AND b.cost_dept_id IS NULL
                AND b.refunded_at IS NULL AND h.status='charged'
             """,code,input.id());
        if(count!=1)throw new IllegalArgumentException("请核对科室编码、待补状态及收费状态");
        audit.record("charge_cost","complete_low_value",input.id(),"LV-"+input.id(),code);
    }
    private String field(Map<String,Object> body,String key){
        String value=Objects.toString(body.get(key),"").trim();
        if(value.length()>120)throw new IllegalArgumentException("科室名称过长");
        return value.isEmpty()?null:value;
    }
    void capture(long charge,long warehouse,String dept,String operation,Map<String,Object> body){
        String scenario=operation.isBlank()?"routine":"surgery";
        String rule=db.queryForObject("SELECT basis FROM charge_cost_rule WHERE scenario=? FOR SHARE",String.class,scenario);
        String patient=field(body,"patientDept"),ordering=field(body,"orderingDept"),executing=field(body,"executingDept");
        String actual=Objects.requireNonNullElse(field(body,"actualDept"),dept);
        String cost=switch(rule){
            case "patient" -> patient;
            case "ordering" -> ordering;
            case "executing" -> executing;
            default -> actual;
        };
        if(cost==null)throw new IllegalArgumentException("计费回传缺少归属规则指定的科室，请核对后补传");
        db.update("""
            UPDATE high_value_charge SET patient_dept=?,ordering_dept=?,executing_dept=?,actual_dept=?,
              cost_dept=?,cost_basis=?,deduction_warehouse_id=? WHERE charge_id=?
            """,patient,ordering,executing,actual,cost,rule,warehouse,charge);
    }
}
