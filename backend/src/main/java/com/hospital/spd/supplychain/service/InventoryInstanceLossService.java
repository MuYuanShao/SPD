package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.InventoryEventCommand.TraceLink;
import com.hospital.spd.specialty.service.QuotaPackageTraceFlowService;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

@Service
public class InventoryInstanceLossService {
    private final JdbcTemplate db;
    private final DepartmentRequisitionAccessService access;
    private final InventoryMovementService movement;
    private final OperatorContextProvider operators;
    private final SupplyChainSupport stock;
    private final SettlementPointService settlement;
    private final QuotaPackagePricingService pricing;
    private final QuotaPackageTraceFlowService packages;

    public InventoryInstanceLossService(JdbcTemplate db, DepartmentRequisitionAccessService access,
            InventoryMovementService movement, OperatorContextProvider operators, SupplyChainSupport stock,
            SettlementPointService settlement, QuotaPackagePricingService pricing, QuotaPackageTraceFlowService packages) {
        this.db = db;
        this.access = access;
        this.movement = movement;
        this.operators = operators;
        this.stock = stock;
        this.settlement = settlement;
        this.pricing = pricing;
        this.packages = packages;
    }

    public record Request(long warehouseId, String code, String reason, boolean quotaPackage,String responsibility) {}

    private static long id(Map<String,Object> row, String key) {
        return ((Number)row.get(key)).longValue();
    }

    @Transactional
    public Map<String,Object> confirm(Request r) {
        access.requirePermission("stocktaking-management:write");
        if (r.responsibility()==null || !List.of("hospital","department","supplier").contains(r.responsibility()))
            throw new IllegalArgumentException("请选择盘亏责任方");
        if (r.code()==null || r.code().isBlank() || r.reason()==null || r.reason().isBlank() || r.reason().length()>500)
            throw new IllegalArgumentException("请核对实例编码及盘亏原因");
        new OperationalRules(db).checkOwner(r.reason(),r.responsibility());
        var warehouses = db.queryForList("SELECT dept_id FROM warehouse WHERE warehouse_id=? AND status=1 AND deleted=0 FOR SHARE", r.warehouseId());
        if (warehouses.size()!=1) throw new IllegalArgumentException("无效库房");
        if (warehouses.get(0).get("dept_id") instanceof Number dept) access.requireDepartment(dept.longValue());
        else if (!access.isUnrestricted()) throw new org.springframework.security.access.AccessDeniedException("无中心库权限");
        String sql = r.quotaPackage() ? """
                SELECT product_id, label_id, trace_code_id, package_quantity, status
                FROM quota_package_label WHERE label_no=? AND warehouse_id=? AND status IN ('available','signed')
                """ : """
                SELECT b.product_id, t.batch_id, t.trace_code_id, t.lifecycle_status status
                FROM inventory_batch_trace_code t JOIN inventory_batch b USING(batch_id)
                JOIN udi_trace_code u ON u.trace_code_id=t.trace_code_id AND u.trace_scope='high_value'
                WHERE u.unique_code=? AND t.current_warehouse_id=? AND t.lifecycle_status IN ('in_stock','signed')
                """;
        var candidates = db.queryForList(sql,r.code().trim(),r.warehouseId());
        if (candidates.size()!=1) throw new IllegalArgumentException("实例不在该库、已预占或已处理");
        long product = id(candidates.get(0),"product_id");
        pricing.lockProduct(product);
        var locked = db.queryForList(sql+" FOR UPDATE",r.code().trim(),r.warehouseId());
        if (locked.size()!=1 || id(locked.get(0),"product_id")!=product || locked.get(0).get("trace_code_id")==null)
            throw new IllegalArgumentException("实例状态已变化或缺少追溯关系");
        var row = locked.get(0);
        long trace = id(row,"trace_code_id");
        if (!db.queryForList("""
                SELECT item_id FROM settlement_bill_item WHERE trace_code_id=?
                   AND source_biz_type IN ('high_value_binding','department_consumption_item') FOR UPDATE
                """,Long.class,trace).isEmpty())
            throw new IllegalArgumentException("实例已有绑定或消耗结算，请核查库存状态，禁止重复盘亏");
        Long label = r.quotaPackage() ? id(row,"label_id") : null;
        Map<Long,BigDecimal> parts = new TreeMap<>();
        if (label==null) parts.put(id(row,"batch_id"),BigDecimal.ONE);
        else {
            for (var part : db.queryForList("SELECT batch_id,source_qty FROM quota_package_label_source WHERE label_id=? FOR UPDATE",label))
                parts.merge(id(part,"batch_id"),(BigDecimal)part.get("source_qty"),BigDecimal::add);
            if (parts.isEmpty() || parts.values().stream().reduce(BigDecimal.ZERO,BigDecimal::add)
                    .compareTo((BigDecimal)row.get("package_quantity"))!=0)
                throw new IllegalArgumentException("定数包来源数量不完整");
        }
        String no = "PK"+UUID.randomUUID().toString().replace("-","");
        db.update("""
                INSERT INTO inventory_instance_loss(loss_no,warehouse_id,product_id,trace_code_id,label_id,reason,operator_id,responsibility)
                VALUES (?,?,?,?,?,?,?,?)
                """,no,r.warehouseId(),product,trace,label,r.reason().trim(),operators.current().userId(),r.responsibility());
        long loss = db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        for (var part : parts.entrySet()) {
            var batch = db.queryForMap("SELECT batch_unit_price,receiving_item_id FROM inventory_batch WHERE product_id=? AND batch_id=? FOR UPDATE",
                    product,part.getKey());
            var existing = db.queryForList("""
                    SELECT i.item_id FROM settlement_bill_item i JOIN settlement_bill h USING(settlement_id)
                    WHERE i.product_id=? AND i.batch_id=? AND h.status IN ('pending_confirm','confirmed')
                      AND (i.trace_code_id=? OR (i.source_biz_type='receiving_order_item' AND i.source_biz_id=?))
                    ORDER BY i.item_id FOR UPDATE
                    """, Long.class,product,part.getKey(),trace,batch.get("receiving_item_id"));
            BigDecimal price = (BigDecimal)batch.get("batch_unit_price");
            if (part.getValue().signum()<=0 || price==null || price.signum()<0) throw new IllegalArgumentException("来源数量或单价异常");
            db.update("""
                    INSERT INTO inventory_instance_loss_line(loss_id,batch_id,quantity,unit_price,amount,existing_settlement_item_id)
                    VALUES (?,?,?,?,?,?)
                    """,loss,part.getKey(),part.getValue(),price,price.multiply(part.getValue()).setScale(2,RoundingMode.HALF_UP),
                    existing.isEmpty()?null:existing.get(0));
        }
        var bills = "supplier".equals(r.responsibility()) ? List.of() : settlement.settleLoss(loss);
        // 中心库已打包时已扣散货，签收后才重新形成库房余额。
        if (label==null || "signed".equals(row.get("status")))
            parts.forEach((batch,qty)-> {
                var event = movement.consumeSpecificBatchEvent(r.warehouseId(),product,batch,qty,
                        "stocktaking_loss","inventory_instance_loss",loss,no);
                stock.linkInventoryEventTraceCodes(event.eventId(),List.of(
                        new TraceLink(trace,label==null?"high_value_unit":"quota_package",qty)));
            });
        if (label!=null) {
            db.update("UPDATE quota_package_label SET status='lost',version=version+1 WHERE label_id=?",label);
            packages.transitionLabel(label,"lost","stocktaking_loss","定数包盘亏",no,null,null,r.reason(),90);
        } else {
            db.update("UPDATE inventory_batch_trace_code SET lifecycle_status='lost' WHERE trace_code_id=?",trace);
            db.update("UPDATE udi_trace_code SET current_status='lost',last_event_name='高值盘亏',last_event_time=NOW() WHERE trace_code_id=?",trace);
            db.update("""
                    INSERT INTO udi_trace_event(trace_code_id,event_no,event_type,event_name,biz_no,status,event_time,sort_order)
                    VALUES (?,?,'stocktaking_loss','高值盘亏',?,'done',NOW(),90)
                    """,trace,no,no);
        }
        stock.writeAudit("inventory_instance_loss","confirm",loss,no,r.responsibility()+" "+r.reason());
        return Map.of("lossNo",no,"settlements",bills,"responsibility",r.responsibility());
    }
}
