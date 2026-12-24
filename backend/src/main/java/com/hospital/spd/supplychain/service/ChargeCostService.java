package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.AuditLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class ChargeCostService {
    private final JdbcTemplate db;
    private final AuditLogService audit;
    public ChargeCostService(JdbcTemplate db,AuditLogService audit){this.db=db;this.audit=audit;}
    public List<Map<String,Object>> rules(){
        return db.queryForList("SELECT scenario,basis FROM charge_cost_rule ORDER BY scenario");
    }
    public record Rule(String scenario,String basis){}
    @Transactional
    public void save(Rule rule){
        if(!audit.currentOperator().canViewAllData())throw new org.springframework.security.access.AccessDeniedException("需要全院权限");
        if(!Set.of("surgery","routine").contains(Objects.toString(rule.scenario,""))
                ||!Set.of("actual","patient","ordering","executing").contains(Objects.toString(rule.basis,"")))
            throw new IllegalArgumentException("归属规则无效");
        db.update("UPDATE charge_cost_rule SET basis=? WHERE scenario=?",rule.basis,rule.scenario);
        audit.record("charge_cost","configure",null,rule.scenario,rule.basis);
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
