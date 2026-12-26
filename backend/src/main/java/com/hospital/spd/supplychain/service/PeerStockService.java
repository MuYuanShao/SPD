package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.specialty.service.QuotaPackageTraceFlowService;
import com.hospital.spd.common.QuantityRules;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.common.service.DocumentNumberService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@Service
@Transactional
public class PeerStockService {
    private final JdbcTemplate db;
    private final DepartmentRequisitionAccessService access;
    private final OperatorContextProvider operator;
    private final AuditLogService audit;
    private final InventoryMovementService movements;
    private final InstitutionTransferService transfers;
    private final QuotaPackageTraceFlowService packs;

    public PeerStockService(JdbcTemplate db, DepartmentRequisitionAccessService access, OperatorContextProvider operator,
                            AuditLogService audit, InventoryMovementService movements, InstitutionTransferService transfers,
                            QuotaPackageTraceFlowService packs) {
        this.db=db;
        this.access=access;
        this.operator=operator;
        this.audit=audit;
        this.movements=movements;
        this.transfers=transfers;
        this.packs=packs;
    }

    public record Transfer(String requestKey,String kind,long sourceId,long targetId,String productCode,
                           BigDecimal quantity,String uniqueCode,String packageCode) {}
    public record Exchange(String requestKey,long sourceId,String batchNo,BigDecimal quantity,
                           String replacementLot,LocalDate expiry,String uniqueCode,String replacementUdi,String packageCode) {
        public Exchange(String key,long source,String batch,BigDecimal quantity,String lot,LocalDate expiry) {
            this(key,source,batch,quantity,lot,expiry,null,null,null);
        }
    }

    private static final String SITES = """
            SELECT w.warehouse_id id,w.dept_id dept,w.warehouse_name name,w.campus_name campus,c.institution_code org,
                   CASE WHEN w.warehouse_type LIKE '%三级%' OR w.warehouse_type='tertiary' THEN 3
                        WHEN w.warehouse_type LIKE '%二级%' OR w.warehouse_type LIKE '%科室库%' OR w.warehouse_type='secondary' THEN 2
                        ELSE 1 END tier
              FROM warehouse w JOIN campus c ON c.campus_name=w.campus_name AND c.status=1 AND c.deleted=0
             WHERE w.deleted=0 AND w.status=1
            """;

    public Map<String,Object> options(boolean exchange) {
        var where=new StringBuilder();
        var args=new ArrayList<Object>();
        if (!access.isUnrestricted()) access.appendScope(where,args,"w.dept_id",null);
        var sites=db.queryForList(SITES+where+" ORDER BY w.warehouse_name",args.toArray());
        String query=exchange?"""
                SELECT x.exchange_id id,w.warehouse_name sourceName,p.product_name productName,x.quantity,
                       b.system_batch_no batchNo,n.system_batch_no newBatch,n.production_batch_no newLot,
                       x.original_item_id originalItem,x.created_at createdAt,u.unique_code uniqueCode,
                       x.original_udi originalUdi,x.replacement_udi replacementUdi
                  FROM free_exchange x JOIN warehouse w ON w.warehouse_id=x.warehouse_id
                  JOIN inventory_batch b ON b.batch_id=x.original_batch_id
                  JOIN inventory_batch n ON n.batch_id=x.replacement_batch_id JOIN product p ON p.product_id=b.product_id
                  LEFT JOIN udi_trace_code u ON u.trace_code_id=x.trace_code_id
                 WHERE 1=1
                """:"""
                SELECT x.transfer_id id,x.kind,w.warehouse_name sourceName,t.warehouse_name targetName,
                       p.product_name productName,x.quantity,x.created_at createdAt,u.unique_code uniqueCode
                  FROM peer_transfer x JOIN warehouse w ON w.warehouse_id=x.source_id
                  JOIN warehouse t ON t.warehouse_id=x.target_id JOIN product p ON p.product_id=x.product_id
                  LEFT JOIN udi_trace_code u ON u.trace_code_id=x.trace_code_id
                 WHERE 1=1
                """;
        if (!exchange && !access.isUnrestricted()) access.appendScope(where,args,"t.dept_id",null);
        return Map.of("sites",sites,"rows",db.queryForList(query+where+" ORDER BY id DESC LIMIT 200",args.toArray()));
    }

    private Map<String,Object> warehouse(long id) {
        var rows=db.queryForList(SITES+" AND w.warehouse_id=? FOR SHARE",id);
        if (rows.size()!=1) throw new IllegalArgumentException("库房或院区不可用");
        var site=rows.get(0);
        access.requireDepartment(site.get("dept") instanceof Number n?n.longValue():null);
        return site;
    }

    private static void validateKey(String key) {
        if (key==null || !key.matches("[a-zA-Z0-9_-]{12,64}")) throw new IllegalArgumentException("请提供操作流水号");
    }

    public long move(Transfer req) {
        validateKey(req.requestKey);
        if (!("transfer".equals(req.kind)||"loan".equals(req.kind))) throw new IllegalArgumentException("请选择调拨或借调");
        var source=warehouse(req.sourceId);
        var target=warehouse(req.targetId);
        if (req.sourceId==req.targetId || number(source,"tier")==1 || number(source,"tier")!=number(target,"tier")
                || source.get("dept")==null || target.get("dept")==null || source.get("dept").equals(target.get("dept")))
            throw new IllegalArgumentException("请选择同级不同科室的二级库或三级库");
        if (!source.get("org").equals(target.get("org"))) throw new IllegalArgumentException("跨机构请走授权调拨");
        var qty=QuantityRules.positive(req.quantity,"调拨数量");
        boolean high=req.uniqueCode!=null && !req.uniqueCode.isBlank();
        boolean pack=req.packageCode!=null && !req.packageCode.isBlank();
        if (high && pack) throw new IllegalArgumentException("请选择一种追溯码");
        if (high && qty.compareTo(BigDecimal.ONE)!=0) throw new IllegalArgumentException("每个高值唯一码仅限一件");
        var products=db.queryForList("""
                SELECT product_id FROM product WHERE product_code=? AND deleted=0 AND status=1 AND is_high_value=? FOR UPDATE
                """,Long.class,req.productCode,high);
        if (products.size()!=1) throw new IllegalArgumentException("请核对耗材编码，高值须逐件扫码");
        long product=products.get(0);
        db.update("""
                INSERT INTO peer_transfer(request_key,kind,source_id,target_id,product_id,quantity,operator_id)
                VALUES (?,?,?,?,?,?,?)
                """,req.requestKey,req.kind,req.sourceId,req.targetId,product,qty,operator.current().userId());
        long id=lastId();
        String title="loan".equals(req.kind)?"科室借调":"科室调拨";
        if (high || pack) {
            long trace=pack ? movePackage(req,id,product,qty,target,title)
                    : transfers.transferPeerUnit(id,req.sourceId,req.targetId,product,req.uniqueCode.trim());
            db.update("UPDATE peer_transfer SET trace_code_id=? WHERE transfer_id=?",trace,id);
        } else {
            movements.transferAvailableFifo(req.sourceId,req.targetId,product,qty,"peer_transfer",id,title);
        }
        audit.record("peer_transfer",req.kind,id,"PT-"+id,title);
        return id;
    }

    private long movePackage(Transfer req,long id,long product,BigDecimal qty,Map<String,Object> target,String title) {
        var labels=db.queryForList("""
                SELECT label_id FROM quota_package_label WHERE label_no=? AND warehouse_id=? AND product_id=?
                   AND package_quantity=? AND status='signed' FOR UPDATE
                """,Long.class,req.packageCode.trim(),req.sourceId,product,qty);
        if (labels.size()!=1) throw new IllegalArgumentException("请核对定数包码、来源和整包数量");
        long label=labels.get(0);
        QuotaPackageSources.requireSingleLot(db,label);
        long trace=packs.ensureTrace(label);
        var sources=db.queryForList("""
                SELECT s.batch_id batchId,s.source_qty qty FROM quota_package_label_source s
                  JOIN inventory_batch b ON b.batch_id=s.batch_id AND b.product_id=? AND b.status=1
                 WHERE s.label_id=? ORDER BY s.source_id FOR UPDATE
                """,product,label);
        if (sources.stream().map(r->(BigDecimal)r.get("qty")).reduce(BigDecimal.ZERO,BigDecimal::add).compareTo(qty)!=0)
            throw new IllegalArgumentException("整包来源不完整");
        for (var row:sources) {
            BigDecimal part=(BigDecimal)row.get("qty");
            long batch=number(row,"batchId");
            long out=movements.consumeSpecificBatchEvent(req.sourceId,product,batch,part,
                    "warehouse_transfer_out","peer_transfer",id,title+"整包调出").eventId();
            long in=movements.receiveAvailable(req.targetId,product,batch,part,
                    "warehouse_transfer_in","peer_transfer",id,title+"整包调入");
            db.update("""
                    INSERT INTO inventory_event_trace_code(event_id,trace_code_id,trace_type,linked_quantity)
                    VALUES (?,?,'quota_package',?),(?,?,'quota_package',?)
                    """,out,trace,part,in,trace,part);
        }
        db.update("UPDATE quota_package_label SET warehouse_id=?,version=version+1 WHERE label_id=?",req.targetId,label);
        var dept=db.queryForObject("SELECT dept_name FROM sys_dept WHERE dept_id=?",String.class,target.get("dept"));
        packs.transitionLabel(label,"signed","peer_transfer",title,"PT-"+id,(String)target.get("name"),dept,"整包调入",65);
        return trace;
    }

    public long exchange(Exchange req) {
        validateKey(req.requestKey);
        warehouse(req.sourceId);
        var qty=QuantityRules.positive(req.quantity,"换货数量");
        if (req.expiry==null || req.expiry.isBefore(LocalDate.now()) || req.replacementLot==null ||
                req.replacementLot.isBlank() || req.replacementLot.length()>50)
            throw new IllegalArgumentException("请填写新批号和有效期");
        boolean high=req.uniqueCode!=null && !req.uniqueCode.isBlank();
        boolean pack=req.packageCode!=null && !req.packageCode.isBlank();
        if (high && pack) throw new IllegalArgumentException("高值唯一码与整包码不能同时使用");
        if (high && (qty.compareTo(BigDecimal.ONE)!=0 || req.replacementUdi==null ||
                req.replacementUdi.isBlank() || req.replacementUdi.length()>100))
            throw new IllegalArgumentException("高值换货须逐件扫码并填写新 UDI");
        if (high || pack) return exchangeInstance(req,qty,high);
        var rows=db.queryForList("""
                SELECT ib.batch_id batchId,ib.product_id productId,ib.supplier_id supplierId,bal.available_qty available,
                       bal.location_id locationId, %s
                  FROM inventory_batch ib JOIN product p ON p.product_id=ib.product_id AND p.is_high_value=0
                  JOIN inventory_balance bal ON bal.batch_id=ib.batch_id AND bal.product_id=ib.product_id
                 WHERE ib.system_batch_no=? AND ib.status=1 AND ib.supplier_id IS NOT NULL AND bal.warehouse_id=?
                   AND p.deleted=0 AND p.status=1 FOR UPDATE
                """.formatted(InventoryIssueOrder.PORTIONS),req.batchNo,req.sourceId);
        if (rows.size()!=1 || rows.get(0).get("locationId")!=null)
            throw new IllegalArgumentException("请选择单一无货位的有效供应商散货批次");
        var row=rows.get(0);
        long batch=number(row,"batchId"),product=number(row,"productId");
        var packs=db.queryForList("""
                SELECT s.source_qty FROM quota_package_label q JOIN quota_package_label_source s ON s.label_id=q.label_id
                 WHERE q.warehouse_id=? AND q.status='signed' AND s.batch_id=? FOR UPDATE
                """,BigDecimal.class,req.sourceId,batch);
        BigDecimal loose=((BigDecimal)row.get("available")).subtract(packs.stream().reduce(BigDecimal.ZERO,BigDecimal::add));
        if (loose.compareTo(qty)<0) throw new IllegalArgumentException("可换散货不足");
        BigDecimal paid=((BigDecimal)row.get("settledQty")).min(qty);
        if (paid.signum()>0 && paid.compareTo(qty)<0) throw new IllegalArgumentException("已结算与未结算份额请分单换货");
        Long item=paid.signum()>0?originalItem(batch,req.sourceId,qty):null;
        return replace(req,qty,batch,product,paid,item,null,null,false);
    }

    private long exchangeInstance(Exchange req,BigDecimal qty,boolean high) {
        var batches=db.queryForList("""
                SELECT b.batch_id,b.product_id FROM inventory_batch b JOIN product p ON p.product_id=b.product_id
                 WHERE b.system_batch_no=? AND b.status=1 AND b.supplier_id IS NOT NULL
                   AND p.status=1 AND p.deleted=0 AND p.is_high_value=? FOR UPDATE
                """,req.batchNo,high);
        if (batches.size()!=1) throw new IllegalArgumentException("换货批次无效或耗材类型不符");
        long batch=number(batches.get(0),"batch_id"), product=number(batches.get(0),"product_id");
        long trace;
        Long label=null;
        boolean centralPack=false;
        if (high) {
            var units=db.queryForList("""
                    SELECT t.trace_code_id FROM inventory_batch_trace_code t JOIN udi_trace_code u USING(trace_code_id)
                     WHERE t.batch_id=? AND t.current_warehouse_id=? AND BINARY u.unique_code=BINARY ?
                       AND t.lifecycle_status IN ('signed','in_stock') AND u.current_status=t.lifecycle_status
                       AND u.trace_scope='high_value' AND u.risk_level='normal' AND NULLIF(u.patient_no,'') IS NULL
                       AND NOT EXISTS (SELECT 1 FROM udi_trace_patient_binding pb WHERE pb.trace_code_id=t.trace_code_id AND pb.binding_status='bound')
                     FOR UPDATE
                    """,Long.class,batch,req.sourceId,req.uniqueCode.trim());
            if (units.size()!=1) throw new IllegalArgumentException("该唯一码不可换货，请核对批次、库房和使用状态");
            trace=units.get(0);
            if (!db.queryForList("SELECT trace_code_id FROM udi_trace_code WHERE udi_code=? FOR UPDATE",req.replacementUdi.trim()).isEmpty()
                    || !db.queryForList("SELECT correction_id FROM low_unit_correction WHERE old_code=? AND state='approved' FOR UPDATE",req.replacementUdi.trim()).isEmpty()
                    || !db.queryForList("SELECT exchange_id FROM free_exchange WHERE original_udi=? FOR UPDATE",req.replacementUdi.trim()).isEmpty())
                throw new IllegalArgumentException("新 UDI 已使用");
        } else {
            var labels=db.queryForList("""
                    SELECT label_id,status FROM quota_package_label WHERE BINARY label_no=BINARY ? AND warehouse_id=?
                       AND product_id=? AND package_quantity=? AND status IN ('available','signed') FOR UPDATE
                    """,req.packageCode.trim(),req.sourceId,product,qty);
            if (labels.size()!=1) throw new IllegalArgumentException("请核对整包数量、库房及包码");
            label=number(labels.get(0),"label_id");
            centralPack="available".equals(labels.get(0).get("status"));
            var sources=db.queryForList("SELECT batch_id,source_qty FROM quota_package_label_source WHERE label_id=? FOR UPDATE",label);
            if (sources.isEmpty() || sources.stream().anyMatch(row->number(row,"batch_id")!=batch)
                    || sources.stream().map(row->(BigDecimal)row.get("source_qty")).reduce(BigDecimal.ZERO,BigDecimal::add).compareTo(qty)!=0)
                throw new IllegalArgumentException("整包须来自所选单一系统批次，来源数量须完整");
            trace=packs.ensureTrace(label);
            if (db.queryForList("""
                    SELECT trace_code_id FROM udi_trace_code WHERE trace_code_id=? AND trace_scope='low_value_quota_pack'
                      AND risk_level='normal' AND current_status=? AND package_status=? FOR UPDATE
                    """,trace,centralPack?"in_stock":"signed",centralPack?"available":"signed").isEmpty())
                throw new IllegalArgumentException("定数包存在风险或追溯状态异常，禁止换货");
        }
        var originals=db.queryForList("""
                SELECT i.item_id FROM settlement_bill_item i JOIN settlement_bill s USING(settlement_id)
                 WHERE s.status IN ('pending_confirm','confirmed') AND i.quantity>0 AND
                       (i.trace_code_id=? OR (i.batch_id=? AND i.source_biz_type='receiving_order_item')
                        OR i.item_id IN (SELECT original_item_id FROM free_exchange WHERE replacement_batch_id=? AND trace_code_id=?))
                 FOR UPDATE
                """,Long.class,trace,batch,batch,trace);
        if (originals.size()>1) throw new IllegalArgumentException("存在多条原结算关系，请先核对");
        return replace(req,qty,batch,product,BigDecimal.ZERO,originals.isEmpty()?null:originals.get(0),trace,label,centralPack);
    }

    private long replace(Exchange req,BigDecimal qty,long batch,long product,BigDecimal paid,Long item,
                         Long trace,Long label,boolean centralPack) {
        String no=new DocumentNumberService(db).next(DocumentKind.INVENTORY_BATCH);
        db.update("""
                INSERT INTO inventory_batch(system_batch_no,receiving_order_id,product_id,supplier_id,production_batch_no,
                    expire_date,batch_unit_price,ownership_type,settlement_mode,initial_stock)
                SELECT ?,receiving_order_id,product_id,supplier_id,?,?,batch_unit_price,ownership_type,settlement_mode,initial_stock
                  FROM inventory_batch WHERE batch_id=?
                """,no,req.replacementLot.trim(),req.expiry,batch);
        long replacement=lastId();
        db.update("""
                INSERT INTO free_exchange(request_key,warehouse_id,original_batch_id,replacement_batch_id,original_item_id,quantity,operator_id)
                VALUES (?,?,?,?,?,?,?)
                """,req.requestKey,req.sourceId,batch,replacement,item,qty,operator.current().userId());
        long id=lastId();
        if (!centralPack) {
            long out=movements.consumeSpecificBatchEvent(req.sourceId,product,batch,qty,
                "supplier_return_out","free_exchange",id,"等量免费换出").eventId();
            long in=movements.receiveAvailable(req.sourceId,product,replacement,qty,
                "exchange_in","free_exchange",id,"等量免费换入");
            if (trace==null) db.update("INSERT INTO loose_settled_issue(event_id,settled_qty,transfer_in_event_id) VALUES (?,?,?)",out,paid,in);
            else for(long event : List.of(out,in)) db.update("""
                    INSERT INTO inventory_event_trace_code(event_id,trace_code_id,trace_type,linked_quantity)
                    VALUES(?,?,?,?)
                    """,event,trace,label==null?"high_value_unit":"quota_package",qty);
        }
        if(trace!=null) {
            db.update("""
                    UPDATE free_exchange x JOIN udi_trace_code u ON u.trace_code_id=?
                       SET x.trace_code_id=u.trace_code_id,x.label_id=?,x.original_udi=u.udi_code,x.replacement_udi=?
                     WHERE x.exchange_id=?
                    """,trace,label,label==null?req.replacementUdi.trim():null,id);
            String remark=req.batchNo+" → "+no;
            if (label==null) {
                db.update("UPDATE inventory_batch_trace_code SET batch_id=? WHERE trace_code_id=? AND batch_id=?",replacement,trace,batch);
                db.update("UPDATE udi_trace_code SET udi_code=?,last_event_name='等量免费换货',last_event_time=NOW() WHERE trace_code_id=?",req.replacementUdi.trim(),trace);
                db.update("""
                        INSERT INTO udi_trace_event(trace_code_id,event_no,event_type,event_name,biz_no,operator_name,event_time,status,remark,sort_order)
                        VALUES (?,?,'free_exchange','等量免费换货',?,?,NOW(),'done',?,65)
                        """,trace,new DocumentNumberService(db).next(DocumentKind.UDI_TRACE_EVENT),"EX-"+id,operator.current().username(),remark);
            } else {
                db.update("UPDATE quota_package_label_source SET batch_id=? WHERE label_id=? AND batch_id=?",replacement,label,batch);
                db.update("UPDATE quota_package_label SET version=version+1 WHERE label_id=?",label);
                packs.transitionLabel(label,centralPack?"in_stock":"signed","free_exchange","整包等量免费换货","EX-"+id,null,null,remark,65);
            }
            db.update("UPDATE udi_trace_code SET batch_no=?,expire_date=? WHERE trace_code_id=?",no,req.expiry,trace);
        }
        audit.record("free_exchange","exchange",id,"EX-"+id,"等量换批 "+req.batchNo+" → "+no);
        return id;
    }

    private Long originalItem(long batch,long warehouse,BigDecimal qty) {
        var items=db.queryForList("""
                SELECT i.item_id FROM settlement_bill_item i
                  JOIN settlement_bill s ON s.settlement_id=i.settlement_id
                  LEFT JOIN inventory_event e ON i.source_biz_type='department_receipt' AND e.event_id=i.source_biz_id
                 WHERE s.status IN ('pending_confirm','confirmed') AND i.quantity>=?
                   AND ((i.batch_id=? AND (i.source_biz_type='receiving_order_item' OR e.warehouse_id=?))
                       OR i.item_id IN (SELECT original_item_id FROM free_exchange WHERE replacement_batch_id=?))
                 FOR UPDATE
                """,Long.class,qty,batch,warehouse,batch);
        if (items.size()!=1) throw new IllegalArgumentException("无法唯一定位原结算明细，请核对批次和数量");
        return items.get(0);
    }

    private long lastId() { return db.queryForObject("SELECT LAST_INSERT_ID()",Long.class); }
    private static long number(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
}
