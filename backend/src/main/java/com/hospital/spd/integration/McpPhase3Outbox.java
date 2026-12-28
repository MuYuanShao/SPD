package com.hospital.spd.integration;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/** Captures source facts and their durable versions inside the owning business transaction. */
@Service
public class McpPhase3Outbox {
    private final JdbcTemplate db;
    private final Environment env;
    public McpPhase3Outbox(JdbcTemplate db,Environment env){this.db=db;this.env=env;}

    @Transactional public void capturePlan(String planNo){capturePlan(planNo,false);}
    private void capturePlan(String planNo,boolean backfill) { capturePlan(planNo,backfill,null); }
    private void capturePlan(String planNo,boolean backfill,Long supplierFilter) {
        var args=new ArrayList<Object>(List.of(planNo));
        String filter="";
        if(supplierFilter!=null){filter=" AND ps.supplier_id=?";args.add(supplierFilter);}
        var projections=db.queryForList("""
                SELECT plan.*,ps.projection_id,ps.supplier_id AS projection_supplier,s.supplier_code
                  FROM purchase_plan plan JOIN purchase_plan_supplier ps ON ps.plan_id=plan.plan_id
                  JOIN supplier s ON s.supplier_id=ps.supplier_id WHERE plan.plan_no=?
                """+filter+" ORDER BY ps.projection_id FOR SHARE",args.toArray());
        for(var row:projections) {
            long id=((Number)row.get("projection_id")).longValue();
            var payload=Phase3Json.MAPPER.createObjectNode();payload.put("documentNo",planNo);payload.put("supplierCode",row.get("supplier_code").toString());
            payload.put("sourcePlanId",row.get("plan_id").toString());
            String status=row.get("plan_status").toString();payload.put("sourceStatus",status);
            payload.put("createdAt",time(row.get("create_time")));nullable(payload,"approvedAt",time(row.get("approve_time")));
            payload.put("remark",Objects.toString(row.get("remark"),""));
            var orderNos=payload.putArray("convertedOrderNos");var orderIds=payload.putArray("convertedOrderIds");
            for(var order:db.queryForList("SELECT purchase_order_id,order_no FROM purchase_order WHERE source_plan_id=? AND supplier_id=? ORDER BY purchase_order_id",row.get("plan_id"),row.get("projection_supplier"))) {
                orderNos.add(order.get("order_no").toString());orderIds.add(order.get("purchase_order_id").toString());
            }
            var items=payload.putArray("items");
            for(var line:db.queryForList("""
                    SELECT i.*,p.product_code FROM purchase_plan_item i JOIN product p ON p.product_id=i.product_id
                     WHERE i.plan_id=? AND i.supplier_id=? ORDER BY i.plan_item_id FOR SHARE
                    """,row.get("plan_id"),row.get("projection_supplier"))) {
                var item=items.addObject();item.put("sourceLineId",line.get("plan_item_id").toString());item.put("productCode",line.get("product_code").toString());
                item.put("unit",line.get("unit").toString());item.put("plannedQuantity",whole(line.get("quantity")));item.putNull("expectedDate");
                String basis=Objects.toString(line.get("price_basis"),"not_recorded");item.put("priceBasis",basis);
                if(line.get("estimated_unit_price")==null||basis.equals("not_recorded")){item.putNull("estimatedUnitPrice");item.putNull("estimatedAmount");}
                else {item.put("estimatedUnitPrice",unitPrice(line.get("estimated_unit_price")));item.put("estimatedAmount",money(((BigDecimal)line.get("estimated_unit_price")).multiply((BigDecimal)line.get("quantity")).setScale(2,java.math.RoundingMode.HALF_UP)));}
            }
            if(items.isEmpty())throw new IllegalArgumentException("计划供应商投影缺少明细");
            capture("purchase_plan",id,"UPSERT",payload,Set.of("approved","executed").contains(status),backfill,
                    row.get("approve_time")==null?time(row.get("create_time")):time(row.get("approve_time")));
        }
    }

    @Transactional public void captureSettlement(long id){captureSettlement(id,false,false);}
    @Transactional public void captureSettlementAfterReversal(long id){captureSettlement(id,true,false);}
    private void captureSettlement(long id,boolean reversal,boolean backfill) {
        var rows=db.queryForList("SELECT bill.*,s.supplier_code FROM settlement_bill bill JOIN supplier s ON s.supplier_id=bill.supplier_id WHERE bill.settlement_id=? FOR SHARE",id);
        if(rows.isEmpty()) return;
        var row=rows.get(0);var payload=Phase3Json.MAPPER.createObjectNode();
        payload.put("documentNo",row.get("settlement_no").toString());payload.put("supplierCode",row.get("supplier_code").toString());
        payload.put("settlementPeriod",row.get("settlement_period").toString());payload.put("settlementMode",row.get("settlement_mode").toString());
        payload.put("sourceStatus",row.get("status").toString());payload.put("generatedAt",time(row.get("generate_time")));nullable(payload,"confirmedAt",time(row.get("confirm_time")));
        payload.put("moneyScale",4);payload.put("totalAmount",money(row.get("total_amount")));payload.put("catalogDisplayOrigin","current_at_capture");
        var items=payload.putArray("items");
        for(var line:db.queryForList("""
                SELECT item.*,p.product_code,p.unit,b.system_batch_no,
                       origin.settlement_id AS original_settlement_id,origin.item_id AS original_line_id, COALESCE(sc.return_item_id,dc.return_item_id) AS return_item_id
                  FROM settlement_bill_item item
                  JOIN product p ON p.product_id=item.product_id LEFT JOIN inventory_batch b ON b.batch_id=item.batch_id
                  LEFT JOIN supplier_return_credit_line sc
                    ON item.source_biz_type='supplier_return_credit' AND sc.return_item_id=item.source_biz_id
                  LEFT JOIN department_return_credit_line dc
                    ON item.source_biz_type='department_return_credit' AND dc.credit_line_id=item.source_biz_id
                  LEFT JOIN settlement_bill_item origin ON origin.item_id=COALESCE(sc.original_item_id,dc.original_item_id)
                 WHERE item.settlement_id=? ORDER BY item.item_id FOR SHARE
                """,id)) {
            var item=items.addObject();item.put("sourceLineId",line.get("item_id").toString());item.put("sourceBizType",line.get("source_biz_type").toString());
            item.put("sourceBizId",line.get("source_biz_id").toString());item.put("productCode",line.get("product_code").toString());item.put("unit",line.get("unit").toString());
            item.put("unitOrigin","current_catalog_at_capture");nullable(item,"systemBatchNo",line.get("system_batch_no"));nullable(item,"traceCodeId",line.get("trace_code_id"));
            item.put("goodsType",Objects.toString(line.get("goods_type"),"unknown"));
            BigDecimal quantity=(BigDecimal)line.get("quantity");
            boolean credit="department_return_credit".equals(line.get("source_biz_type"))
                    || "supplier_return_credit".equals(line.get("source_biz_type"));
            if (credit) {
                if (line.get("original_line_id")==null) throw new IllegalStateException("退货冲减缺少原结算行，请核对退货关联");
                item.put("originalSettlementId",line.get("original_settlement_id").toString());
                item.put("originalLineId",line.get("original_line_id").toString());
                item.put("returnItemId",line.get("return_item_id").toString());
            }
            item.put("quantity",credit ? "-" + whole(quantity.negate()) : whole(quantity));
            item.put("unitPrice",unitPrice(line.get("unit_price")));item.put("amount",money(line.get("amount")));
        }
        boolean cancel=reversal && items.isEmpty();if(cancel) payload.put("cancelReason","consumption_reversed");
        capture("settlement",id,cancel?"CANCEL":"UPSERT",payload,true,backfill,
                row.get("confirm_time")==null?time(row.get("generate_time")):time(row.get("confirm_time")));
    }

    public boolean returnWorkflowEnabled() {
        return "supplier-returns".equals(env.getProperty("SPD_MCP_RETURN_ROUTE"));
    }

    public void captureSupplierReturn(long id) {
        var order=db.queryForMap("""
                SELECT r.return_no,s.supplier_code,r.reason,w.warehouse_code,r.status,
                       f.stage,f.carrier,f.tracking_no,f.handoff_proof
                  FROM stock_return_order r JOIN supplier s ON s.supplier_id=r.supplier_id
                  JOIN warehouse w ON w.warehouse_id=r.source_warehouse_id
                 LEFT JOIN mcp_supplier_return_flow f ON f.return_id=r.return_id
                 WHERE r.return_id=? AND r.return_kind='supplier'
                """,id);
        var payload=Phase3Json.MAPPER.createObjectNode();
        payload.put("documentNo",order.get("return_no").toString());
        payload.put("supplierCode",order.get("supplier_code").toString());
        boolean linked = "supplier-returns".equals(env.getProperty("SPD_MCP_RETURN_ROUTE"));
        if (linked) {
            String status = switch (Objects.toString(order.get("stage"), "")) {
                case "pending_decision" -> "pending_supplier";
                case "cancelled" -> "cancelled";
                case "shipped", "partially_signed", "signed" -> "shipped";
                case "confirmed" -> "confirmed";
                default -> throw new IllegalArgumentException("当前退货状态不允许同步");
            };
            payload.put("sourceStatus", status);
            if ("shipped".equals(status)) {
                nullable(payload,"carrier",order.get("carrier"));
                nullable(payload,"trackingNo",order.get("tracking_no"));
                nullable(payload,"handoffProof",order.get("handoff_proof"));
            }
            payload.put("warehouseCode", order.get("warehouse_code").toString());
            payload.put("reason", order.get("reason").toString());
        }
        var items=payload.putArray("items");
        for(var row:db.queryForList("""
                SELECT i.item_id,p.product_code,b.production_batch_no,i.quantity,
                       e.event_no,e.event_id,e.system_batch_no_snapshot,e.unit_snapshot
                  FROM stock_return_item i JOIN product p ON p.product_id=i.product_id
                  JOIN inventory_batch b ON b.batch_id=i.batch_id
                  LEFT JOIN inventory_event e ON e.event_id=(
                       SELECT MIN(src.event_id) FROM inventory_event src
                        WHERE src.batch_id=i.batch_id AND src.event_type='purchase_receive_in'
                          AND src.qty_change>0 HAVING COUNT(*)=1)
                 WHERE i.return_id=? ORDER BY i.item_id
                """,id)){
            var item=items.addObject();
            item.put("productCode",row.get("product_code").toString());
            nullable(item,"productionBatchNo",row.get("production_batch_no"));
            if (linked) {
                if (row.get("event_no")==null || row.get("system_batch_no_snapshot")==null || row.get("unit_snapshot")==null)
                    throw new IllegalArgumentException("退货批次缺少唯一原入库流水，请先核对入库来源");
                item.put("sourceLineId", row.get("item_id").toString());
                nullable(item, "inboundNo", row.get("event_no"));
                nullable(item, "inboundLineId", row.get("event_id"));
                nullable(item, "systemBatchNo", row.get("system_batch_no_snapshot"));
                nullable(item, "unit", row.get("unit_snapshot"));
            }
            item.put("quantity",whole(row.get("quantity")));
        }
        capture("supplier_return",id,"UPSERT",payload,true,false,null);
    }

    private void capture(String kind,long id,String operation,ObjectNode payload,boolean publish,boolean backfill,String historicalTime) {
        db.update("INSERT INTO mcp_phase3_document(document_type,source_id) VALUES(?,?) ON DUPLICATE KEY UPDATE source_id=source_id",kind,id);
        var current=db.queryForMap("SELECT * FROM mcp_phase3_document WHERE document_type=? AND source_id=? FOR UPDATE",kind,id);
        String hash=Phase3Json.hash(Map.of("operation",operation,"payload",payload));
        if(hash.equals(current.get("source_hash"))) return;
        long revision=((Number)current.get("revision")).longValue()+1;
        boolean previouslyPublished=((Number)current.get("published")).intValue()==1;
        boolean send=publish || previouslyPublished;
        db.update("UPDATE mcp_phase3_document SET revision=?,source_hash=?,published=? WHERE document_type=? AND source_id=?",revision,hash,send?1:0,kind,id);
        if(!send) return;
        db.update("UPDATE mcp_phase3_outbox SET state='superseded',alert_closed_at=IF(alert_opened_at IS NULL,NULL,NOW(6)),message='已由更高完整版本替代' WHERE document_type=? AND source_id=? AND revision<? AND state IN ('pending','failed')",kind,id,revision);
        payload.put("origin",backfill?"historical_backfill":"business_transaction");
        db.update("""
                INSERT INTO mcp_phase3_outbox(message_id,document_type,source_id,revision,operation,source_updated_at,source_payload)
                VALUES(?,?,?,?,?,?,CAST(? AS JSON))
                """,UUID.randomUUID().toString(),kind,id,revision,operation,backfill?historicalTime:Instant.now().toString(),Phase3Json.json(payload));
    }

    @Transactional public Map<String,Object> backfill(int size) {
        return backfill(size,null,null,null);
    }

    /** Historical capture is always restricted to one supplier and an inclusive source-date range. */
    @Transactional public Map<String,Object> backfill(int size,String supplierCode,LocalDate startDate,LocalDate endDate) {
        if(size<1 || size>500) throw new IllegalArgumentException("回填批次必须为1至500");
        if(supplierCode==null || supplierCode.isBlank() || supplierCode.length()>100 || startDate==null || endDate==null || startDate.isAfter(endDate))
            throw new IllegalArgumentException("回填必须指定供应商及有效的起止日期");
        var suppliers=db.queryForList("SELECT supplier_id FROM supplier WHERE supplier_code=?",Long.class,supplierCode.trim());
        if(suppliers.size()!=1)throw new IllegalArgumentException("回填供应商编码不存在或不唯一");
        long supplier=suppliers.get(0);
        var from=startDate.atStartOfDay();var until=endDate.plusDays(1).atStartOfDay();
        // A persisted revision remains after deletion; do not infer cancellations from missing rows.
        var plans=db.queryForList("SELECT plan.plan_no FROM purchase_plan plan JOIN purchase_plan_supplier ps ON ps.plan_id=plan.plan_id WHERE ps.supplier_id=? AND plan.create_time>=? AND plan.create_time<? AND plan.plan_status IN ('approved','executed') AND NOT EXISTS(SELECT 1 FROM mcp_phase3_document doc WHERE doc.document_type='purchase_plan' AND doc.source_id=ps.projection_id AND doc.published=1) ORDER BY plan.plan_id LIMIT ?",String.class,supplier,from,until,size);
        for(String no:plans) capturePlan(no,true,supplier);
        var bills=db.queryForList("SELECT settlement_id FROM settlement_bill WHERE supplier_id=? AND generate_time>=? AND generate_time<? AND status IN ('pending_confirm','confirmed') AND NOT EXISTS(SELECT 1 FROM mcp_phase3_document doc WHERE doc.document_type='settlement' AND doc.source_id=settlement_bill.settlement_id AND doc.published=1) ORDER BY settlement_id LIMIT ?",Long.class,supplier,from,until,size);
        for(Long id:bills) captureSettlement(id,false,true);
        return Map.of("plans",plans.size(),"settlements",bills.size());
    }

    public Map<String,Object> status(){return Map.of("rows",db.queryForList("SELECT message_id AS messageId,document_type AS documentType,CAST(source_id AS CHAR) AS sourceId,CAST(revision AS CHAR) AS revision,state,attempts,message,next_attempt AS nextAttempt,alert_opened_at AS alertOpenedAt,alert_closed_at AS alertClosedAt,manual_retries AS manualRetries,last_manual_retry_at AS lastManualRetryAt FROM mcp_phase3_outbox ORDER BY (alert_opened_at IS NOT NULL AND alert_closed_at IS NULL) DESC,created_at DESC LIMIT 100"));}
    @Transactional public void retry(String id){if(db.update("UPDATE mcp_phase3_outbox SET state='pending',manual_retries=manual_retries+1,last_manual_retry_at=NOW(6),next_attempt=NOW(6),lease_id=NULL,lease_until=NULL WHERE message_id=? AND state='failed'",id)!=1)throw new IllegalArgumentException("仅失败消息可以重试");}
    /** Explicitly republishes the latest durable snapshot when an administrator changes the destination. */
    @Transactional public void republish(String kind,long source) {
        if(!Set.of("purchase_plan","settlement","supplier_return").contains(kind))throw new IllegalArgumentException("来源类型不合法");
        var doc=db.queryForMap("SELECT revision FROM mcp_phase3_document WHERE document_type=? AND source_id=? FOR UPDATE",kind,source);
        long revision=((Number)doc.get("revision")).longValue();
        var sending=db.queryForList("SELECT message_id FROM mcp_phase3_outbox WHERE document_type=? AND source_id=? AND state='sending' AND lease_until>=NOW(6) FOR UPDATE",kind,source);
        if(!sending.isEmpty())throw new IllegalArgumentException("仍有消息发送中，请在发送结束或租约到期后重新发布");
        var row=db.queryForMap("SELECT operation,source_updated_at,source_payload,wire_payload FROM mcp_phase3_outbox WHERE document_type=? AND source_id=? AND revision=?",kind,source,revision);
        ObjectNode payload=Phase3Json.parse(row.get("source_payload").toString()).deepCopy();
        if(row.get("wire_payload")!=null)payload=Phase3Json.parse(row.get("wire_payload").toString()).path("payload").deepCopy();
        // An unsent newer business revision must also retain an earlier transmitted financial basis.
        if(kind.equals("settlement")) {
            var frozen=db.queryForList("SELECT wire_payload FROM mcp_phase3_outbox WHERE document_type=? AND source_id=? AND wire_payload IS NOT NULL ORDER BY revision DESC LIMIT 1",String.class,kind,source);
            if(!frozen.isEmpty()) {
                var basis=Phase3Json.parse(frozen.get(0)).path("payload");
                if(!basis.path("currency").asText().matches("[A-Z]{3}") || !basis.path("taxIncluded").isBoolean())throw new IllegalArgumentException("原结算快照缺少有效的币种或税口径");
                payload.set("currency",basis.get("currency"));payload.set("taxIncluded",basis.get("taxIncluded"));
            }
        }
        db.update("UPDATE mcp_phase3_document SET revision=? WHERE document_type=? AND source_id=?",revision+1,kind,source);
        db.update("UPDATE mcp_phase3_outbox SET state='superseded',alert_closed_at=IF(alert_opened_at IS NULL,NULL,NOW(6)),message='管理员重新发布最新快照',lease_id=NULL,lease_until=NULL WHERE document_type=? AND source_id=? AND (state IN ('pending','failed') OR (state='sending' AND lease_until<NOW(6)))",kind,source);
        db.update("INSERT INTO mcp_phase3_outbox(message_id,document_type,source_id,revision,operation,source_updated_at,source_payload) VALUES(?,?,?,?,?,?,CAST(? AS JSON))",UUID.randomUUID().toString(),kind,source,revision+1,row.get("operation"),row.get("source_updated_at"),Phase3Json.json(payload));
    }
    private String time(Object value){return value==null?null:McpSourceTime.instant(value,env.getProperty("SPD_MCP_SOURCE_ZONE","Asia/Shanghai"));}
    private static String whole(Object value){BigDecimal q=(BigDecimal)value;com.hospital.spd.common.QuantityRules.positive(q,"来源数量");return q.toBigIntegerExact().toString();}
    private static String unitPrice(Object value){return ((BigDecimal)value).setScale(6,java.math.RoundingMode.UNNECESSARY).toPlainString();}
    private static String money(Object value){return ((BigDecimal)value).setScale(4,java.math.RoundingMode.HALF_UP).toPlainString();}
    private static void nullable(ObjectNode node,String key,Object value){if(value==null)node.putNull(key);else node.put(key,value.toString());}
}
