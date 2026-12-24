package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.common.service.DocumentKind;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.math.BigDecimal;

@Service
public class DepartmentPolicyService {
    private final JdbcTemplate db;
    private final SupplyChainSupport support;
    public DepartmentPolicyService(JdbcTemplate db, SupplyChainSupport support) {
        this.db=db;
        this.support=support;
    }

    public record Rule(String target, Long id, String kind, boolean receipt, String mode,
                       BigDecimal qty, BigDecimal amount, Long manager, Integer minutes) {}

    public Map<String,Object> options() {
        return Map.of("kinds",db.queryForList("SELECT kind_name AS kind,receipt_consume AS receipt FROM spd_dept_kind ORDER BY kind_name"),
            "departments",db.queryForList("""
                SELECT d.dept_id AS id,d.dept_name AS name,r.kind_name AS kind,r.max_qty AS qty,
                       r.max_amount AS amount,r.limit_mode AS mode
                  FROM sys_dept d LEFT JOIN spd_dept_rule r ON r.dept_id=d.dept_id
                 WHERE d.deleted=0 AND d.status=1 ORDER BY d.dept_id
                """),
            "warehouses",db.queryForList("""
                SELECT w.warehouse_id AS id,w.warehouse_name AS name,r.consume_mode AS mode,
                       r.manager_id AS manager,r.timeout_minutes AS minutes
                  FROM warehouse w LEFT JOIN spd_warehouse_rule r ON r.warehouse_id=w.warehouse_id
                 WHERE w.deleted=0 AND w.status=1 ORDER BY w.warehouse_id
                """),
            "users",db.queryForList("SELECT user_id AS id,username AS name FROM sys_user WHERE deleted=0 AND status=1"));
    }

    @Transactional
    public Map<String,Object> save(Rule r) {
        if ("kind".equals(r.target())) {
            if (r.kind()==null || r.kind().isBlank() || r.kind().length()>60) throw new IllegalArgumentException("请选择或填写科室类型");
            db.update("INSERT INTO spd_dept_kind VALUES (?,?) ON DUPLICATE KEY UPDATE receipt_consume=VALUES(receipt_consume)",r.kind().trim(),r.receipt());
        } else if ("department".equals(r.target())) {
            if (r.mode()==null || !Set.of("none","warn","block","review").contains(r.mode())
                || r.qty()!=null && (r.qty().signum()<=0 || r.qty().stripTrailingZeros().scale()>0)
                || r.amount()!=null && (r.amount().signum()<=0 || r.amount().stripTrailingZeros().scale()>4)
                || !"none".equals(r.mode()) && r.qty()==null && r.amount()==null
                || db.queryForList("SELECT dept_id FROM sys_dept WHERE dept_id=? AND deleted=0 AND status=1",r.id()).isEmpty()
                || db.queryForList("SELECT kind_name FROM spd_dept_kind WHERE kind_name=?",r.kind()).isEmpty())
                throw new IllegalArgumentException("请核对科室、类型、单次数量及金额上限");
            db.update("""
                INSERT INTO spd_dept_rule VALUES (?,?,?,?,?) ON DUPLICATE KEY UPDATE kind_name=VALUES(kind_name),
                max_qty=VALUES(max_qty),max_amount=VALUES(max_amount),limit_mode=VALUES(limit_mode)
                """,r.id(),r.kind(),r.qty(),r.amount(),r.mode());
        } else if ("warehouse".equals(r.target())) {
            if (r.mode()==null || !Set.of("inherit","receipt","scan").contains(r.mode()) || r.minutes()==null || r.minutes()<1
                || db.queryForList("SELECT warehouse_id FROM warehouse WHERE warehouse_id=? AND deleted=0 AND status=1",r.id()).isEmpty()
                || db.queryForList("SELECT user_id FROM sys_user WHERE user_id=? AND deleted=0 AND status=1",r.manager()).isEmpty())
                throw new IllegalArgumentException("请核对库房、负责人、消耗模式及超时分钟数");
            db.update("""
                INSERT INTO spd_warehouse_rule VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE consume_mode=VALUES(consume_mode),
                manager_id=VALUES(manager_id),timeout_minutes=VALUES(timeout_minutes)
                """,r.id(),r.mode(),r.manager(),r.minutes());
        } else throw new IllegalArgumentException("未知配置类型");
        support.writeAudit("department_policy","save",r.id()==null?0L:r.id(),r.target(),r.toString());
        return options();
    }

    static boolean receipt(JdbcTemplate db,long dept,long warehouse) {
        return !db.queryForList("""
            SELECT 1 FROM (SELECT ? AS dept_id,? AS warehouse_id) target
              LEFT JOIN spd_warehouse_rule w ON w.warehouse_id=target.warehouse_id
              LEFT JOIN spd_dept_rule d ON d.dept_id=target.dept_id
              LEFT JOIN spd_dept_kind k ON k.kind_name=d.kind_name
             WHERE (w.consume_mode='receipt' OR (COALESCE(w.consume_mode,'inherit')='inherit' AND k.receipt_consume=1))
               AND NOT EXISTS (
                    SELECT 1 FROM warehouse child CROSS JOIN warehouse dest
                     WHERE dest.warehouse_id=target.warehouse_id AND child.status=1 AND child.deleted=0
                       AND (child.warehouse_type='tertiary' OR child.warehouse_type LIKE '%三级%')
                       AND dest.warehouse_type<>'tertiary' AND dest.warehouse_type NOT LIKE '%三级%'
                       AND (child.parent_id=dest.warehouse_id OR child.dept_id IN (target.dept_id,dest.dept_id)
                            OR EXISTS (SELECT 1 FROM department_warehouse_catalog binding
                                       WHERE binding.warehouse_id=dest.warehouse_id AND binding.dept_id=child.dept_id
                                         AND binding.source_type='manual' AND binding.status=1 AND binding.deleted=0)))
            """,dept,warehouse).isEmpty();
    }

    static void requireSmart(JdbcTemplate db,long dept,long warehouse) {
        if (receipt(db,dept,warehouse)) throw new IllegalArgumentException("签收即消耗库仅允许人工或定期定量补货");
    }

    static String checkLimit(JdbcTemplate db,long dept,long id, BigDecimal qty, BigDecimal amount) {
        var rules=db.queryForList("""
            SELECT limit_mode FROM spd_dept_rule WHERE dept_id=? AND limit_mode<>'none'
              AND (max_qty<? OR max_amount<?) FOR SHARE
            """,String.class,dept,qty,amount);
        if (rules.isEmpty()) return null;
        String mode=rules.get(0);
        String message="单次申领超限，数量 "+qty+"，金额 "+amount+" 元";
        if ("block".equals(mode)) throw new IllegalArgumentException(message);
        if ("review".equals(mode)) message+="，需要另一名审批人复核";
        db.update("INSERT INTO spd_req_limit(requisition_id,limit_mode,warning) VALUES (?,?,?)",id,mode,message);
        return message;
    }

    static void consumeSigned(JdbcTemplate db,SupplyChainSupport support,long delivery,long dept,long warehouse,
                              com.hospital.spd.specialty.service.HighValueTraceFlowService units,
                              com.hospital.spd.specialty.service.QuotaPackageTraceFlowService packs,
                              SettlementPointService settlements) {
        if (!receipt(db,dept,warehouse)) return;
        var labels=db.queryForList("""
            SELECT q.label_id FROM spd_delivery_package_binding b
              JOIN quota_package_label q ON q.label_id=b.label_id
              JOIN product p ON p.product_id=q.product_id
              JOIN spd_delivery_order o ON o.delivery_id=b.delivery_id AND o.status='signed'
              JOIN department_requisition r ON r.requisition_no=o.requisition_no AND r.warehouse_id=q.warehouse_id
             WHERE b.delivery_id=? AND b.returned=0 AND b.recalled=0 AND q.status='signed'
               AND q.warehouse_id=? AND r.dept_id=? AND p.is_chargeable=0 AND p.is_high_value=0
             ORDER BY q.label_id FOR UPDATE
            """,Long.class,delivery,warehouse,dept);
        for (Long label:labels) packs.consumeByLabelId(label);
        var high=db.queryForList("""
            SELECT b.trace_code_id,ib.product_id,d.dept_name
              FROM spd_delivery_trace_code b JOIN inventory_batch_trace_code tc ON tc.trace_code_id=b.trace_code_id
              JOIN inventory_batch ib ON ib.batch_id=tc.batch_id JOIN product p ON p.product_id=ib.product_id
              JOIN sys_dept d ON d.dept_id=?
             WHERE b.delivery_id=? AND b.recalled=0 AND tc.lifecycle_status='signed'
               AND tc.current_warehouse_id=? AND p.is_chargeable=0 AND p.is_high_value=1
             ORDER BY b.trace_code_id FOR UPDATE
            """,dept,delivery,warehouse);
        if (!high.isEmpty()) {
            long product=((Number)high.get(0).get("product_id")).longValue();
            String no=support.nextNo(DocumentKind.DEPARTMENT_CONSUMPTION);
            db.update("""
                INSERT INTO department_consumption(consumption_no,dept_id,warehouse_id,consumption_type,related_biz_type,operation_id,status,consume_by)
                VALUES (?,?,?,'department_consumption','manual_high_value',?,'confirmed',?)
                """,no,dept,warehouse,"receipt-high:"+delivery,support.operatorId());
            Long id=db.queryForObject("SELECT consumption_id FROM department_consumption WHERE consumption_no=?",Long.class,no);
            var ids=high.stream().map(row->((Number)row.get("trace_code_id")).longValue()).toList();
            units.consumeUnits(units.requireUnitsByIds(ids,product,warehouse,List.of("signed")),id,no,product,warehouse,
                    String.valueOf(high.get(0).get("dept_name")),null,null);
            settlements.generateForConsumption(id);
            support.writeAudit("department_consumption","receipt",id,no,"高值签收自动消耗，配送ID "+delivery);
        }
        if (!labels.isEmpty() || !high.isEmpty()) return;
        var rows=db.queryForList("""
            SELECT e.product_id,e.batch_id,SUM(e.qty_change) quantity
              FROM inventory_event e JOIN product p ON p.product_id=e.product_id
             WHERE e.source_biz_type='spd_delivery_order' AND e.source_biz_id=? AND e.warehouse_id=?
               AND e.event_type='delivery_sign_in' AND e.qty_change>0 AND p.is_chargeable=0 AND p.is_high_value=0
               AND NOT EXISTS (SELECT 1 FROM reagent_batch rb WHERE rb.batch_id=e.batch_id)
             GROUP BY e.product_id,e.batch_id
            """,delivery,warehouse);
        if (rows.isEmpty()) return;
        String no=support.nextNo(DocumentKind.DEPARTMENT_CONSUMPTION);
        db.update("""
            INSERT INTO department_consumption(consumption_no,dept_id,warehouse_id,consumption_type,related_biz_type,operation_id,status,consume_by)
            VALUES (?,?,?,'department_consumption','inventory',?,'confirmed',?)
            """,no,dept,warehouse,"receipt:"+delivery,support.operatorId());
        Long id=db.queryForObject("SELECT consumption_id FROM department_consumption WHERE consumption_no=?",Long.class,no);
        for (var row:rows) {
            long product=((Number)row.get("product_id")).longValue(),batch=((Number)row.get("batch_id")).longValue();
            BigDecimal qty=(BigDecimal)row.get("quantity");
            var issue=support.consumeSpecificBatchEvent(warehouse,product,batch,qty,"department_consumption_out","department_consumption",id,"科室签收自动消耗");
            var price=issue.deduction().unitPrice();
            db.update("""
                INSERT INTO department_consumption_item(consumption_id,product_id,batch_id,quantity,unit_price,amount,inventory_issue_event_id)
                VALUES (?,?,?,?,?,?,?)
                """,id,product,batch,qty,price,price.multiply(qty).setScale(2,java.math.RoundingMode.HALF_UP),issue.eventId());
        }
        RequisitionOriginSql.captureConsumption(db,id);
        support.writeAudit("department_consumption","receipt",id,no,"签收自动消耗，配送ID "+delivery);
    }

    @Transactional
    public int checkPickingTimeouts() {
        var rows=db.queryForList("""
            SELECT d.delivery_id,d.delivery_no,d.picker_id,w.manager_id FROM spd_delivery_order d
              JOIN department_requisition r ON r.requisition_no=d.requisition_no
              JOIN spd_warehouse_rule w ON w.warehouse_id=r.source_warehouse_id
             WHERE d.status='picked' AND d.handoff_by IS NULL AND d.timeout_notified_at IS NULL AND d.picker_id IS NOT NULL
               AND TIMESTAMPDIFF(MINUTE,d.create_time,NOW())>=w.timeout_minutes
             ORDER BY d.delivery_id LIMIT 500 FOR UPDATE SKIP LOCKED
            """);
        for (var row:rows) {
            for (var recipient:new LinkedHashSet<>(List.of(row.get("picker_id"),row.get("manager_id"))))
                db.update("INSERT INTO system_notice(title,content,published_by,recipient_id) VALUES (?,?,?,?)",
                    "拣货超时","配送单 "+row.get("delivery_no")+" 已超时，请核实实物后人工处理，库存仍保留占用。",row.get("manager_id"),recipient);
            db.update("UPDATE spd_delivery_order SET timeout_notified_at=NOW() WHERE delivery_id=?",row.get("delivery_id"));
        }
        return rows.size();
    }
}
