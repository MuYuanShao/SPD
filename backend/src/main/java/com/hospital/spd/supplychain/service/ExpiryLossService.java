package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.service.AuditLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.util.*;

@Service
public class ExpiryLossService {
    private final JdbcTemplate db;
    private final DataScopeService scope;
    private final InventoryMovementService movement;
    private final AuditLogService audit;

    public ExpiryLossService(JdbcTemplate db,DataScopeService scope,InventoryMovementService movement,AuditLogService audit) {
        this.db=db; this.scope=scope; this.movement=movement; this.audit=audit;
    }

    private static final String STOCK="""
        SELECT i.balance_id,i.location_id,COALESCE(slot.location_code,'未指定') location_code,w.warehouse_id,w.warehouse_name,b.batch_id,b.product_id,p.product_name,
               b.system_batch_no,b.expire_date,i.available_qty,i.locked_qty,i.last_event_id
          FROM inventory_balance i JOIN inventory_batch b USING(batch_id)
          JOIN product p ON p.product_id=b.product_id JOIN warehouse w ON w.warehouse_id=i.warehouse_id
          LEFT JOIN warehouse_location slot ON slot.location_id=i.location_id AND slot.warehouse_id=i.warehouse_id
         WHERE (i.location_id IS NULL OR slot.location_id IS NOT NULL)
           AND b.product_id=i.product_id AND p.is_high_value=0 AND i.available_qty>0 AND b.expire_date<CURRENT_DATE
           AND w.status=1 AND w.deleted=0
           AND (i.location_id IS NOT NULL OR NOT EXISTS (SELECT 1 FROM quota_package_label q JOIN quota_package_label_source x USING(label_id)
                 WHERE x.batch_id=i.batch_id AND q.warehouse_id=i.warehouse_id AND q.status IN ('signed','available')))
        """;
    private static final String LOSS="""
        SELECT l.*,e.location_id,COALESCE(slot.location_code,'未指定') location_code,w.warehouse_name,p.product_name,b.system_batch_no FROM spd_expiry_loss l
          JOIN warehouse w ON w.warehouse_id=l.warehouse_id JOIN product p ON p.product_id=l.product_id
          JOIN inventory_batch b ON b.batch_id=l.batch_id
          LEFT JOIN inventory_event e ON e.source_biz_type='expiry_loss' AND e.source_biz_id=l.loss_id
              AND e.event_type='stocktaking_loss' AND e.warehouse_id=l.warehouse_id AND e.batch_id=l.batch_id
          LEFT JOIN warehouse_location slot ON slot.location_id=e.location_id AND slot.warehouse_id=l.warehouse_id
         WHERE 1=1
        """;

    private List<Map<String,Object>> scoped(String query,String order,Object... values) {
        var sql=new StringBuilder(query);
        var args=new ArrayList<>(Arrays.asList(values));
        scope.appendScope(sql,args,"w.dept_id",null);
        return db.queryForList(sql+order,args.toArray());
    }

    public Map<String,Object> list() {
        return Map.of("stock",scoped(STOCK," ORDER BY b.expire_date,i.balance_id"),
                "losses",scoped(LOSS," ORDER BY l.loss_id DESC LIMIT 300"));
    }

    private static long id(Map<String,Object> row,String name) { return ((Number)row.get(name)).longValue(); }

    public record Request(long id,String reason,Long event,BigDecimal quantity) {}
    @Transactional
    public void report(Request cmd) {
        requireReason(cmd);
        var rows=scoped(STOCK+" AND i.balance_id=?"," FOR UPDATE",cmd.id);
        if(rows.size()!=1) throw new IllegalArgumentException("无可报损的过期散货或超出权限");
        var r=rows.get(0);
        long warehouse=id(r,"warehouse_id"),batch=id(r,"batch_id");
        BigDecimal qty=(BigDecimal)r.get("available_qty");
        if(cmd.quantity==null || qty.compareTo(cmd.quantity)!=0 || !Objects.equals(cmd.event,
                r.get("last_event_id") instanceof Number n?n.longValue():null))
            throw new IllegalArgumentException("库存已变化，请重新核实报损数量");
        int evidence=db.queryForObject("""
            SELECT COUNT(DISTINCT DATE(a.read_at)) FROM spd_job_message m
              JOIN system_notice_read a ON a.notice_id=m.notice_id AND a.user_id=m.recipient_id
              JOIN inventory_batch b ON b.batch_id=m.batch_id
             WHERE m.kind='expiry' AND m.warehouse_id=? AND m.batch_id=? AND DATE(a.read_at)<=b.expire_date
            """,Integer.class,warehouse,batch);
        var settled=db.queryForObject("""
            SELECT COALESCE(SUM(qty),0) FROM loose_settled_delta
             WHERE warehouse_id=? AND batch_id=? AND location_id <=> ?
            """,BigDecimal.class,warehouse,batch,r.get("location_id"));
        settled=settled.subtract((BigDecimal)r.get("locked_qty")).max(BigDecimal.ZERO);
        String owner=evidence>=2 && settled.compareTo(qty)>=0?"hospital":"investigation";
        db.update("""
            INSERT INTO spd_expiry_loss(warehouse_id,product_id,batch_id,quantity,operator_id,reason,evidence_count,responsibility)
            VALUES (?,?,?,?,?,?,?,?)
            """,warehouse,id(r,"product_id"),batch,qty,audit.currentOperator().userId(),cmd.reason,evidence,owner);
        long loss=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        var issue=movement.writeOffExpiredBalance(cmd.id,warehouse,id(r,"product_id"),batch,qty,loss,cmd.reason);
        db.update("INSERT INTO loose_settled_issue(event_id,settled_qty) VALUES (?,?)",
                issue.eventId(),settled.max(BigDecimal.ZERO).min(qty));
        audit.record("expiry_loss","report",loss,String.valueOf(batch),cmd.reason);
    }

    private void requireReason(Request cmd) {
        if(cmd.reason==null || cmd.reason.isBlank() || cmd.reason.length()>300)
            throw new IllegalArgumentException("请填写不超过300字的原因或调查结论");
    }
    @Transactional
    public void conclude(Request cmd) {
        requireReason(cmd);
        var user=audit.currentOperator().userId();
        if(scoped(LOSS+" AND l.loss_id=?"," FOR UPDATE",cmd.id).isEmpty() || db.update("""
            UPDATE spd_expiry_loss SET conclusion=?,responsibility='reviewed',investigator_id=?,reviewed_at=NOW()
             WHERE loss_id=? AND operator_id<>? AND responsibility='investigation'
            """,cmd.reason,user,cmd.id,user)!=1)
            throw new IllegalArgumentException("仅其他授权人员可完成待调查记录");
        audit.record("expiry_loss","review",cmd.id,String.valueOf(cmd.id),cmd.reason);
    }
}
