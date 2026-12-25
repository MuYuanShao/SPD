package com.hospital.spd.supplychain.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.slf4j.LoggerFactory;

@Component
public class PackingDemandJob {
    private final PackingTaskService service;
    private final JdbcTemplate db;

    public PackingDemandJob(PackingTaskService service,JdbcTemplate db) {
        this.service=service;
        this.db=db;
    }

    @Scheduled(fixedDelay=60000,initialDelay=60000)
    public void requisitions(){
        scan("""
            SELECT DISTINCT r.source_warehouse_id wh,i.quota_template_id tpl,i.product_id prod
            FROM department_requisition_item i JOIN department_requisition r USING(requisition_id)
            WHERE r.status IN ('approved','partial_picked') AND i.item_type='quota_package'
              AND i.quota_template_id IS NOT NULL AND r.source_warehouse_id IS NOT NULL
              AND i.quantity>i.picked_quantity
            """,false);
    }

    @Scheduled(cron="0 15 2 * * *",zone="Asia/Shanghai")
    public void safety(){
        scan("""
            SELECT s.warehouse_id wh,s.template_id tpl,i.product_id prod
            FROM quota_finished_safety s JOIN quota_package_template_item i USING(template_id)
            WHERE s.minimum_packages>0 AND i.deleted=0
            """,true);
    }

    private void scan(String sql,boolean safety){
        db.queryForList(sql).forEach(row->{
            try {
                service.planDemand(((Number)row.get("wh")).longValue(),((Number)row.get("tpl")).longValue(),
                        ((Number)row.get("prod")).longValue(),safety);
            } catch(RuntimeException ex){
                LoggerFactory.getLogger(PackingDemandJob.class).error("加工缺口检查失败 {}",row,ex);
            }
        });
    }
}
