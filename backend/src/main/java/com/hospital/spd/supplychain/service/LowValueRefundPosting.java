package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.QuantityRules;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.supplychain.LowValueRefundRequest;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.*;

/** Runs under the caller's transaction and locked original charge, product, and consumption lines. */
record LowValueRefundPosting(JdbcTemplate db, SupplyChainSupport stock) {
    private static long id(Map<String,Object> row,String name) { return ((Number)row.get(name)).longValue(); }

    Map<String,Object> process(List<Map<String,Object>> rows,String action,LowValueRefundRequest request,long actor) {
        var first=rows.get(0);
        long charge=id(first,"charge_detail_id");
        var anchor=db.queryForList("SELECT * FROM low_value_his_binding WHERE charge_detail_id=? FOR UPDATE",charge);
        var ids=new TreeSet<Long>();
        for (var row:rows) ids.add(id(row,"item_id"));
        var linked=db.queryForList("""
                SELECT l.consumption_item_id,l.charge_detail_id FROM low_value_binding_line l
                 JOIN department_consumption_item i ON i.item_id=l.consumption_item_id
                 JOIN department_consumption c USING(consumption_id)
                 WHERE c.consumption_no=? OR l.charge_detail_id=? FOR UPDATE
                """,request.consumptionNo(),charge);
        if (linked.size()!=(anchor.isEmpty()?0:ids.size()) || linked.stream().anyMatch(
                line->id(line,"charge_detail_id")!=charge || !ids.contains(id(line,"consumption_item_id"))))
            throw new IllegalArgumentException("收费或消耗已被其他记录绑定");
        boolean bound=!anchor.isEmpty();
        boolean done=bound && anchor.get(0).get("refunded_at")!=null;
        if(!done && (!"charged".equals(first.get("his_status")) || !"confirmed".equals(first.get("status"))))
            throw new IllegalArgumentException("收费或原消耗已失效");
        if ("bind".equals(action) && !bound) {
            // Snapshot once per original charge, even when consumption spans multiple batches.
            String basis=db.queryForObject("SELECT basis FROM charge_cost_rule WHERE scenario='low_value' FOR SHARE",String.class);
            int inserted=db.update("""
                    INSERT INTO low_value_his_binding(charge_detail_id,consumption_item_id,bound_by,cost_basis,cost_dept_id,cost_dept)
                    SELECT ?,?,?,?,d.dept_id,d.dept_name
                      FROM department_consumption_item i JOIN department_consumption c USING(consumption_id)
                      LEFT JOIN sys_dept d ON d.dept_id=CASE WHEN ?='actual' THEN c.dept_id ELSE
                        (SELECT IF(COUNT(*)=1,MIN(s.dept_id),NULL) FROM sys_dept s
                          WHERE s.deleted=0 AND s.status=1 AND s.dept_name=NULLIF(TRIM(JSON_UNQUOTE(
                            JSON_EXTRACT(c.patient_info,CONCAT('$.',?,'Dept')))),'')) END
                     WHERE i.item_id=?
                    """,charge,ids.first(),actor,basis,basis,basis,ids.first());
            if(inserted!=1)throw new IllegalArgumentException("无法绑定原消耗成本");
            for (long item:ids) db.update("INSERT INTO low_value_binding_line(charge_detail_id,consumption_item_id) VALUES (?,?)",charge,item);
            stock.writeAudit("his_charge_detail","bind_consumption",charge,request.consumptionNo(),"绑定原消耗明细 "+ids);
            bound=true;
        }
        var remaining=new TreeMap<Long,BigDecimal>();
        for (var row:rows) {
            long item=id(row,"item_id");
            BigDecimal used=db.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM low_value_refund_line WHERE consumption_item_id=?",BigDecimal.class,item);
            remaining.put(item,done?BigDecimal.ZERO:((BigDecimal)row.get("quantity")).subtract(used));
        }
        if ("refund".equals(action)) {
            if (!bound) throw new IllegalArgumentException("请先绑定原消耗明细");
            boolean legacy=request.items()==null && request.refundNo()==null && ids.size()==1;
            if (!legacy || !done) {
                String number=legacy?"SPD-OLD-"+charge:request.refundNo();
                if (number==null || !number.matches("[A-Za-z0-9._:-]{1,100}") || !legacy && number.startsWith("SPD-OLD-"))
                    throw new IllegalArgumentException("请填写有效退费流水号");
                var parts=new TreeMap<Long,BigDecimal>();
                if (legacy) parts.put(ids.first(),(BigDecimal)first.get("quantity"));
                else {
                    if(request.items()==null || request.items().isEmpty() || request.items().size()>ids.size())
                        throw new IllegalArgumentException("请指定原批次及退费数量");
                    for(var line:request.items()) {
                        if(line==null || line.itemId()==null || !ids.contains(line.itemId())
                                || parts.put(line.itemId(),QuantityRules.positive(line.quantity(),"退费数量"))!=null)
                            throw new IllegalArgumentException("批次不属于原单或明细重复");
                    }
                }
                if (!replay(number,charge,parts)) {
                    if(done || parts.entrySet().stream().anyMatch(e->e.getValue().compareTo(remaining.get(e.getKey()))>0))
                        throw new IllegalArgumentException("退费数量超过原明细可退数量");
                    db.update("INSERT INTO low_value_refund(refund_no,charge_detail_id,operator_id) VALUES (?,?,?)",number,charge,actor);
                    long refund=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                    for(var row:rows) {
                        long item=id(row,"item_id");
                        if (!parts.containsKey(item)) continue;
                        restore(row,parts.get(item),refund);
                        remaining.put(item,remaining.get(item).subtract(parts.get(item)));
                    }
                    if (remaining.values().stream().allMatch(q->q.signum()==0)) {
                        db.update("UPDATE his_charge_detail SET status='refunded' WHERE charge_detail_id=?",charge);
                        db.update("UPDATE low_value_his_binding SET refunded_at=NOW(6) WHERE charge_detail_id=?",charge);
                        done=true;
                    }
                    stock.writeAudit("his_charge_detail","low_value_refund",charge,request.consumptionNo(),"按原批次退费 "+number);
                }
            }
        }
        var lines=rows.stream().map(r->Map.of("itemId",r.get("item_id"),"batchNo",r.get("batchNo"),
                "quantity",r.get("quantity"),"remainingQuantity",remaining.get(id(r,"item_id")))).toList();
        return Map.of("status",done?"refunded":bound?"bound":"unbound","warehouseName",first.get("warehouseName"),
                "batchNo",rows.size()==1?first.get("batchNo"):"多批次","quantity",first.get("charge_qty"),
                "productName",first.get("productName"),"items",lines,
                "remainingQuantity",remaining.values().stream().reduce(BigDecimal.ZERO,BigDecimal::add));
    }

    private boolean replay(String no,long charge,Map<Long,BigDecimal> parts) {
        var prior=db.queryForList("""
                SELECT f.charge_detail_id,l.consumption_item_id,l.quantity FROM low_value_refund f
                  JOIN low_value_refund_line l USING(refund_id) WHERE f.refund_no=? FOR UPDATE
                """,no);
        if(prior.isEmpty()) return false;
        if(prior.size()!=parts.size() || prior.stream().anyMatch(row->id(row,"charge_detail_id")!=charge
                || ((BigDecimal)row.get("quantity")).compareTo(parts.getOrDefault(id(row,"consumption_item_id"),BigDecimal.ZERO))!=0))
            throw new IllegalArgumentException("退费流水已使用且明细不一致");
        return true;
    }

    private void restore(Map<String,Object> row,BigDecimal qty,long refund) {
        long item=id(row,"item_id");
        var used=db.queryForMap("""
                SELECT COALESCE(SUM(paid_quantity),0) paid FROM low_value_refund_line
                 WHERE consumption_item_id=?
                """,item);
        var paid=db.queryForObject("SELECT COALESCE(MAX(settled_qty),0) FROM loose_settled_issue WHERE event_id=?",
                BigDecimal.class,row.get("inventory_issue_event_id")).subtract((BigDecimal)used.get("paid")).max(BigDecimal.ZERO).min(qty);
        var originals=db.queryForList("""
                SELECT i.*,b.supplier_id,b.settlement_mode,b.status FROM settlement_bill_item i
                  JOIN settlement_bill b USING(settlement_id)
                 WHERE i.source_biz_type='department_consumption_item' AND i.source_biz_id=? FOR UPDATE
                """,item);
        if (originals.size()>1) throw new IllegalArgumentException("原消耗结算来源不唯一");
        long event=stock.receiveRefund(id(row,"warehouse_id"),id(row,"product_id"),id(row,"batch_id"),
                qty,refund,row.get("location_id") instanceof Number loc ? loc.longValue() : null);
        BigDecimal creditQty=qty.subtract(paid),amount=BigDecimal.ZERO;
        Long original=null;
        if(!originals.isEmpty() && creditQty.signum()>0) {
            var line=originals.get(0);
            if(!List.of("pending_confirm","confirmed").contains(line.get("status")) || id(line,"batch_id")!=id(row,"batch_id"))
                throw new IllegalArgumentException("原结算批次或状态异常");
            original=id(line,"item_id");
            var prior=FinanceCreditService.usedCredits(db,original);
            amount=StockReturnService.creditAmount(creditQty,(BigDecimal)line.get("unit_price"),line,prior);
        }
        db.update("""
                INSERT INTO low_value_refund_line(refund_id,consumption_item_id,quantity,paid_quantity,restored_event_id,original_item_id,amount)
                VALUES (?,?,?,?,?,?,?)
                """,refund,item,qty,paid,event,original,amount);
        if(original==null) return;
        long key=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        String bill=stock.nextNo(DocumentKind.SETTLEMENT_BILL);
        var line=originals.get(0);
        db.update("""
                INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status)
                VALUES (?,?,DATE_FORMAT(CURRENT_DATE,'%Y-%m'),?,?,'pending_confirm')
                """,bill,line.get("supplier_id"),line.get("settlement_mode"),amount.negate());
        db.update("""
                INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,
                    quantity,unit_price,amount,goods_type,requisition_type,attribution_basis,settlement_campus)
                SELECT b.settlement_id,'low_value_his_refund',?,i.product_id,i.batch_id,?,i.unit_price,?,
                       i.goods_type,i.requisition_type,i.attribution_basis,i.settlement_campus
                  FROM settlement_bill_item i JOIN settlement_bill b ON b.settlement_no=? WHERE i.item_id=?
                """,key,creditQty.negate(),amount.negate(),bill,original);
    }
}
