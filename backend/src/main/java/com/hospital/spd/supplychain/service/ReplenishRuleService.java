package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class ReplenishRuleService {
    private final JdbcTemplate db;
    private final SupplyChainSupport support;
    private final DepartmentRequisitionAccessService access;
    public ReplenishRuleService(JdbcTemplate db,SupplyChainSupport support,DepartmentRequisitionAccessService access) {
        this.db=db;this.support=support;this.access=access;
    }
    public record Rule(long dept,long warehouse,String code,String method,String confirmation,int qty,int days) {}
    private void global() {
        if(!access.isUnrestricted()) throw new org.springframework.security.access.AccessDeniedException("需要全院数据权限");
    }
    public List<Map<String,Object>> list(){
        global();
        return db.queryForList("""
                SELECT r.dept_id dept,r.warehouse_id warehouse,p.product_code code,r.method,r.confirmation,
                       r.fixed_qty qty,r.interval_days days,d.dept_name deptName,w.warehouse_name warehouseName
                  FROM replenish_rule r JOIN product p ON p.product_id=r.product_id
                  JOIN sys_dept d ON d.dept_id=r.dept_id JOIN warehouse w ON w.warehouse_id=r.warehouse_id
                 ORDER BY d.dept_name,w.warehouse_name,p.product_code
                """);
    }
    @Transactional
    public List<Map<String,Object>> save(Rule r) {
        global();
        if(!Set.of("manual","smart","fixed","inherit").contains(Objects.toString(r.method(),""))
                || !Set.of("auto","manual").contains(Objects.toString(r.confirmation(),"")))
            throw new IllegalArgumentException("补货或确认方式无效");
        if("fixed".equals(r.method()) && (r.qty()<1 || r.days()<1 || r.days()>365))
            throw new IllegalArgumentException("定期定量需设置正整数数量和 1 至 365 天的周期");
        var products=db.queryForList("""
                SELECT p.product_id FROM product p JOIN warehouse w ON w.warehouse_id=?
                  JOIN sys_dept d ON d.dept_id=?
                 WHERE p.product_code=? AND p.deleted=0 AND p.status=1 AND w.deleted=0 AND w.status=1
                   AND d.deleted=0 AND d.status=1 AND (w.dept_id=d.dept_id OR EXISTS (
                   SELECT 1 FROM department_warehouse_catalog c WHERE c.dept_id=d.dept_id AND c.warehouse_id=w.warehouse_id
                     AND c.product_id=p.product_id AND c.status=1 AND c.deleted=0)) FOR SHARE
                """,Long.class,r.warehouse(),r.dept(),r.code());
        if(products.size()!=1) throw new IllegalArgumentException("请核对科室、库房及耗材关联");
        if("smart".equals(r.method())) DepartmentPolicyService.requireSmart(db,r.dept(),r.warehouse());
        db.update("""
                INSERT INTO replenish_rule(dept_id,warehouse_id,product_id,method,confirmation,fixed_qty,interval_days)
                VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE method=VALUES(method),confirmation=VALUES(confirmation),
                    fixed_qty=VALUES(fixed_qty),interval_days=VALUES(interval_days)
                """,r.dept(),r.warehouse(),products.get(0),r.method(),r.confirmation(),
                "fixed".equals(r.method())?r.qty():0,"fixed".equals(r.method())?r.days():0);
        support.writeAudit("replenish_rule","save",products.get(0),r.code(),r.toString());
        return list();
    }
    @Transactional
    public void confirm(String no) {
        var tasks=db.queryForList("""
                SELECT task_id,target_dept_id,target_warehouse_id,rule_method FROM shortage_replenishment_task
                 WHERE task_no=? AND status='pending_confirm' FOR UPDATE
                """,no);
        if(tasks.size()!=1) throw new IllegalArgumentException("补货任务不存在或已处理");
        var t=tasks.get(0);
        long dept=((Number)t.get("target_dept_id")).longValue(),warehouse=((Number)t.get("target_warehouse_id")).longValue();
        access.requireDepartment(dept);
        if("smart".equals(t.get("rule_method"))) DepartmentPolicyService.requireSmart(db,dept,warehouse);
        db.update("UPDATE shortage_replenishment_task SET status='pending_replenish',confirmed_at=NOW(),confirmed_by=? WHERE task_no=?",support.operatorId(),no);
        support.writeAudit("shortage_replenishment_task","confirm",((Number)t.get("task_id")).longValue(),no,"确认补货");
    }
}
