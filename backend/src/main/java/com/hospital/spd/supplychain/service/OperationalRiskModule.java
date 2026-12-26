package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.common.JdbcPageQuery;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.service.InventoryEventCommand;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ArrayList;

import static com.hospital.spd.common.service.DocumentKind.COLD_CHAIN_EXCEPTION;
import static com.hospital.spd.common.service.DocumentKind.RECALL_EVENT;

/**
 * Owns risk-event creation inside Operational Closure.
 */
@Service
public class OperationalRiskModule {

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final DataScopeService dataScope;
    @org.springframework.beans.factory.annotation.Autowired
    private com.hospital.spd.common.service.InventoryEventService events;

    public OperationalRiskModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support, DataScopeService dataScope) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.dataScope = dataScope;
    }

    public Map<String, Object> coldChainException(Map<String, Object> body) {
        Map<String, Object> product = findProduct(requireText(body, "productCode"));
        String warehouseName = requireText(body, "warehouseName");
        BigDecimal temperature = new BigDecimal(requireText(body, "temperature"));
        String severity = requireText(body, "severity");
        findWarehouseId(warehouseName);
        String eventNo = support.nextNo(COLD_CHAIN_EXCEPTION);
        jdbcTemplate.update("""
                INSERT INTO cold_chain_exception (
                  event_no, warehouse_name, product_code, product_name, temperature, severity, status
                ) VALUES (?, ?, ?, ?, ?, ?, 'pending_dispose')
                """, eventNo, warehouseName, product.get("productCode"),
                product.get("productName"), temperature, severity);
        return Map.of("eventNo", eventNo, "status", "pending_dispose");
    }

    /** 召回隔离批次选项：所选商品在该库房仍有可用库存的批次。 */
    public Map<String, Object> recallBatches(String productCode, String warehouseName) {
        if (productCode == null || productCode.isBlank() || warehouseName == null || warehouseName.isBlank()) {
            return Map.of("rows", List.of());
        }
        Long productId = ((Number) findProduct(productCode).get("productId")).longValue();
        Long warehouseId = findWarehouseId(warehouseName);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT ib.batch_id AS batchId, ib.system_batch_no AS systemBatchNo,
                       ib.production_batch_no AS productionBatchNo,
                       DATE_FORMAT(ib.expire_date, '%Y-%m-%d') AS expireDate,
                       SUM(bal.available_qty) AS availableQty
                  FROM inventory_balance bal
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id
                 WHERE bal.warehouse_id = ? AND bal.product_id = ? AND bal.available_qty > 0
                 GROUP BY ib.batch_id,ib.system_batch_no,ib.production_batch_no,ib.expire_date
                 ORDER BY ib.expire_date IS NULL, ib.expire_date, ib.batch_id
                """, warehouseId, productId);
        return Map.of("rows", rows);
    }

    /** 召回范围内库存：定数包按来源批次折算为散货数量展示。 */
    public Map<String, Object> recallInventory(Map<String, String> params) {
        String productCode = params.getOrDefault("productCode", "").trim();
        if (productCode.isBlank()) return Map.of("rows", List.of());
        Map<String, Object> product = findProduct(productCode);
        var rows = recallInventoryRows(
                ((Number) product.get("productId")).longValue(),
                normalizeScope(params.get("scope")),
                params.getOrDefault("warehouseName", "").trim(), null);
        if ("isolate".equals(params.get("businessType"))) {
            var frozen=existingFreeze(((Number)product.get("productId")).longValue(),
                    normalizeScope(params.get("scope")),params.getOrDefault("warehouseName","").trim(),"");
            return Map.of("rows",rows,"frozen",frozen);
        }
        return Map.of("rows", "recall".equals(params.get("businessType"))
                ? rows.stream().filter(row -> !isCenterWarehouse(row)).toList() : rows);
    }

    /**
     * 召回生成待签收退库，隔离在原库房冻结可用库存。
     */
    @Transactional
    public Map<String, Object> createRecall(Map<String, Object> body) {
        String businessType = String.valueOf(body.getOrDefault("businessType", "recall"));
        if (!List.of("recall", "isolate").contains(businessType)) {
            throw new IllegalArgumentException("业务类型必须为召回或隔离");
        }
        boolean recall = "recall".equals(businessType);
        String scope = normalizeScope(String.valueOf(body.getOrDefault("scope", "all")));
        String warehouseName = text(body.get("warehouseName"));
        Map<String, Object> product = findProduct(requireText(body, "productCode"));
        String batchNo = requireText(body, "batchNo");
        String reason = requireText(body, "reason");
        String mode = recall || "management".equals(body.get("freezeKind")) ? "manual"
                : new OperationalRules(jdbcTemplate).freeze(body);
        if (!recall && "quality".equals(body.getOrDefault("freezeKind","quality"))) {
            if ((!text(body.get("freezeQty")).isEmpty() && !"quantity".equals(mode))
                    || (!text(body.get("uniqueCode")).isEmpty() && !"unit".equals(mode))
                    || ("manual".equals(mode) && (!text(body.get("qualityType")).isEmpty() || !text(body.get("qualityLevel")).isEmpty())))
                throw new IllegalArgumentException("所填范围与质量冻结规则不符，请核对类型、等级和范围");
        }
        if ("hospital".equals(mode)) {
            var filter=new StringBuilder();
            dataScope.appendScope(filter,new ArrayList<>(),"w.dept_id",null);
            if (!filter.isEmpty() || !"all".equals(scope) || !warehouseName.isBlank())
                throw new AccessDeniedException("规则要求全院冻结，请使用全院权限并选择全部范围");
        }
        String target = "unit".equals(mode) ? requireText(body,"uniqueCode") : "";
        Long productId = ((Number) product.get("productId")).longValue();
        new QuotaPackagePricingService(jdbcTemplate).lockProduct(productId);
        List<Map<String, Object>> candidates = recallInventoryRows(productId, scope, warehouseName, batchNo);
        List<Map<String,Object>> prior=recall ? List.of() : existingFreeze(productId,scope,warehouseName,batchNo);
        if (candidates.isEmpty() && prior.isEmpty()) throw new IllegalArgumentException("所选范围内没有该商品批号的可召回库存");
        if ("unit".equals(mode) || "quantity".equals(mode)) {
            if(candidates.size()!=1 || !prior.isEmpty())
                throw new IllegalArgumentException("请指定唯一库房和系统批号，重叠冻结请按整批处理");
            var row=candidates.get(0);
            boolean high=Boolean.TRUE.equals(product.get("highValue")) ||
                    product.get("highValue") instanceof Number flag && flag.intValue()==1;
            if(high != "unit".equals(mode) || ((BigDecimal)row.get("packageQty")).signum()>0)
                throw new IllegalArgumentException("单件请指定高值唯一码，按数量仅允许散货批次");
            var requested=high?BigDecimal.ONE:requirePositive(body,"freezeQty");
            if(requested.signum()<=0 || requested.stripTrailingZeros().scale()>4
                    || requested.compareTo((BigDecimal)row.get("looseQty"))>0)
                throw new IllegalArgumentException("冻结数量须大于零且不超过可用散货");
            var balances=jdbcTemplate.queryForList("""
                    SELECT available_qty,locked_qty,location_id FROM inventory_balance
                     WHERE warehouse_id=? AND batch_id=? ORDER BY balance_id FOR UPDATE
                    """,row.get("warehouseId"),row.get("batchId"));
            if((high && (balances.size()!=1 || balances.get(0).get("location_id")!=null))
                    || balances.stream().anyMatch(b->((BigDecimal)b.get("locked_qty")).signum()!=0)
                    || requested.compareTo(balances.stream().map(b->(BigDecimal)b.get("available_qty"))
                          .reduce(BigDecimal.ZERO,BigDecimal::add))>0)
                throw new IllegalArgumentException("存在占用或库存不足，请核实后再执行局部冻结");
            row.put("totalQty",requested);
        }
        Map<String, Object> primary = recall ? findRecallDestination() : (candidates.isEmpty()?prior:candidates).get(0);
        Long primaryWarehouseId = ((Number) primary.get("warehouseId")).longValue();
        String primaryWarehouseName = String.valueOf(primary.get("warehouseName"));
        if (recall) {
            candidates = candidates.stream()
                    .filter(row -> ((Number) row.get("warehouseId")).longValue() != primaryWarehouseId)
                    .filter(row -> !isCenterWarehouse(row))
                    .toList();
            if (candidates.isEmpty()) throw new IllegalArgumentException("当前范围无可退回中心库的库存");
            candidates.stream().map(row -> ((Number)row.get("warehouseId")).longValue()).distinct()
                    .forEach(source -> InstitutionTransferService.requireInternal(jdbcTemplate,source,primaryWarehouseId));
        }
        String status = recall ? "pending_receipt" : "isolated";
        var covered = new ArrayList<>(candidates);
        covered.addAll(prior);
        BigDecimal quantity = covered.stream()
                .map(row -> (BigDecimal) row.get("totalQty"))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        List<Long> batchIds = covered.stream().map(row -> ((Number) row.get("batchId")).longValue()).distinct().toList();
        Long eventBatchId = batchIds.size() == 1 ? batchIds.get(0) : null;
        String recallNo = support.nextNo(RECALL_EVENT);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO recall_event (
                      recall_no, warehouse_name, product_code, product_name, batch_id, affected_qty, status, reason, business_type, destination_warehouse_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, recallNo);
            ps.setString(2, primaryWarehouseName);
            ps.setString(3, String.valueOf(product.get("productCode")));
            ps.setString(4, String.valueOf(product.get("productName")));
            if (eventBatchId == null) {
                ps.setObject(5, null);
            } else {
                ps.setLong(5, eventBatchId);
            }
            ps.setBigDecimal(6, quantity);
            ps.setString(7, status);
            ps.setString(8, reason);
            ps.setString(9, businessType);
            ps.setObject(10, recall ? primaryWarehouseId : null);
            return ps;
        }, keyHolder);
        Long recallId = Objects.requireNonNull(keyHolder.getKey()).longValue();

        boolean management = !recall && "management".equals(body.get("freezeKind"));
        if (management) jdbcTemplate.update("UPDATE recall_event SET freeze_kind='management' WHERE recall_id=?",recallId);
        if (!"quantity".equals(mode) && !"unit".equals(mode)) releaseRecallReservations(candidates, productId);
        unpackRecallPackages(candidates, productId, recallId, reason);
        for (Map<String, Object> candidate : candidates) {
            Long sourceWarehouseId = ((Number) candidate.get("warehouseId")).longValue();
            Long batchId = ((Number) candidate.get("batchId")).longValue();
            BigDecimal totalQty = (BigDecimal) candidate.get("totalQty");
            if (management) jdbcTemplate.update("""
                    INSERT INTO management_freeze_trace
                    SELECT ?,t.trace_code_id,t.lifecycle_status,u.current_status,u.risk_level
                      FROM inventory_batch_trace_code t JOIN udi_trace_code u USING(trace_code_id)
                     WHERE t.current_warehouse_id=? AND t.batch_id=? AND u.trace_scope='high_value'
                       AND t.lifecycle_status NOT IN ('consumed','settled','void','cancelled','isolated','recall_in_transit',
                            'return_reserved','bound_deducted','bound_settled') FOR UPDATE
                    """, recallId,sourceWarehouseId,batchId);
            List<Long> traces = restrictTraceUnits(sourceWarehouseId, productId, batchId, recallNo, reason, recall,target);
            if(!target.isEmpty() && traces.size()!=1) throw new IllegalArgumentException("唯一码与可冻结库存不匹配");
            if (!recall && candidate.get("pendingBalance") instanceof Number pending) {
                totalQty = isolatePending(sourceWarehouseId, productId, batchId, pending.longValue(),
                        totalQty, recallId, reason);
                if (totalQty.signum() == 0) continue;
            }
            if(candidate.get("located") instanceof Number located && located.intValue()>0) {
                if(!traces.isEmpty()) throw new IllegalArgumentException("高值唯一码库存不允许分货位冻结或召回");
                moveLocated(sourceWarehouseId,productId,batchId,totalQty,recallId,reason,recall);
                continue;
            }
            if (recall) {
                if (product.get("highValue") instanceof Number flag && flag.intValue() == 1
                        && totalQty.compareTo(BigDecimal.valueOf(traces.size())) != 0) {
                    throw new IllegalArgumentException("高值耗材退库数量与可转运唯一码数量不一致");
                }
                var outbound = support.consumeSpecificBatchEvent(sourceWarehouseId, productId, batchId, totalQty,
                        "warehouse_transfer_out", "recall_event", recallId, "召回退库出库，待中心库签收：" + reason);
                if (!traces.isEmpty()) support.linkInventoryEventTraceCodes(outbound.eventId(), traceLinks(traces));
            } else {
                support.isolateSpecificBatch(sourceWarehouseId, productId, batchId, totalQty, "recall_event", recallId, reason);
            }
        }
        if (!recall) {
            jdbcTemplate.update("""
                INSERT INTO freeze_event_hold(recall_id,event_id)
                SELECT ?,event_id FROM inventory_event WHERE source_biz_type='recall_event'
                 AND source_biz_id=? AND event_type='recall_isolate'
                """,recallId,recallId);
            for (var r:prior) jdbcTemplate.update("INSERT INTO freeze_event_hold VALUES (?,?)",recallId,r.get("eventId"));
        }
        support.writeAudit("recall", recall ? "recall_return_dispatched" : "isolate_in_place", recallId, recallNo,
                "rule="+mode+", type="+text(body.get("qualityType"))+", level="+text(body.get("qualityLevel"))+", scope=" + scope + ", batch=" + batchNo + ", quantity=" + quantity);
        return Map.of("recallNo", recallNo, "status", status, "affectedQty", quantity,
                "primaryWarehouseName", primaryWarehouseName);
    }

    @Transactional
    public Map<String,Object> releaseFreeze(String no, String action) {
        // 同商品与冻结建单保持相同的锁顺序，串行判断最后一张有效冻结单。
        jdbcTemplate.queryForList("""
            SELECT p.product_id FROM product p JOIN recall_event r ON r.product_code=p.product_code
            WHERE r.recall_no=? FOR UPDATE
            """,no);
        var docs=jdbcTemplate.queryForList("""
            SELECT recall_id,release_requested_by,affected_qty FROM recall_event
             WHERE recall_no=? AND business_type='isolate' AND freeze_kind='management'
               AND status='isolated' FOR UPDATE
            """,no);
        if (docs.size()!=1) throw new IllegalArgumentException("仅管理冻结可申请解除，质量冻结及召回禁止绕过");
        var doc=docs.get(0);
        long id=((Number)doc.get("recall_id")).longValue();
        Long user=support.operatorId();
        if (user==null || user<=0) throw new AccessDeniedException("需要实名操作");
        StringBuilder sql=new StringBuilder("""
            SELECT e.warehouse_id,e.product_id,e.batch_id,-e.qty_change AS qty,e.event_id,e.source_biz_id,e.location_id,
                   t.balance_id AS pendingBalance
              FROM freeze_event_hold h JOIN inventory_event e ON e.event_id=h.event_id
              LEFT JOIN warehouse_putaway t ON t.batch_id=e.batch_id AND t.freeze_event_id=e.event_id
              JOIN warehouse w ON w.warehouse_id=e.warehouse_id
             WHERE h.recall_id=? AND e.source_biz_type='recall_event' AND e.event_type='recall_isolate'
               AND w.deleted=0 AND w.status=1
            """);
        List<Object> args=new ArrayList<>();
        args.add(id);
        dataScope.appendScope(sql,args,"w.dept_id",null);
        var rows=jdbcTemplate.queryForList(sql+" ORDER BY e.batch_id,e.warehouse_id FOR SHARE",args.toArray());
        if (rows.isEmpty() || rows.stream().map(r->(BigDecimal)r.get("qty")).reduce(BigDecimal.ZERO,BigDecimal::add)
                .compareTo((BigDecimal)doc.get("affected_qty"))!=0) throw new AccessDeniedException("须拥有全部冻结仓库权限");
        Object applicant=doc.get("release_requested_by");
        if ("request".equals(action) && applicant==null) {
            jdbcTemplate.update("UPDATE recall_event SET release_requested_by=? WHERE recall_id=?",user,id);
        } else if ("approve".equals(action) && applicant instanceof Number n && n.longValue()!=user.longValue()) {
            for (var r:rows) {
                if (!jdbcTemplate.queryForList("""
                    SELECT h.recall_id FROM freeze_event_hold h JOIN recall_event a USING(recall_id)
                    WHERE h.event_id=? AND h.recall_id<>? AND a.status='isolated' FOR UPDATE
                    """,r.get("event_id"),id).isEmpty()) continue;
                long warehouse=((Number)r.get("warehouse_id")).longValue();
                long batch=((Number)r.get("batch_id")).longValue();
                BigDecimal qty=(BigDecimal)r.get("qty");
                if(r.get("location_id") instanceof Number location) {
                    long product=((Number)r.get("product_id")).longValue();
                    var balances=jdbcTemplate.queryForList("""
                            SELECT bal.balance_id FROM inventory_balance bal JOIN inventory_batch ib USING(batch_id)
                             WHERE bal.warehouse_id=? AND bal.product_id=? AND bal.batch_id=? AND bal.location_id=?
                               AND (ib.expire_date IS NULL OR ib.expire_date>=CURRENT_DATE) FOR UPDATE
                            """,Long.class,warehouse,product,batch,location);
                    if(balances.size()!=1 || jdbcTemplate.update("""
                            UPDATE inventory_balance SET isolated_qty=isolated_qty-?,available_qty=available_qty+?
                             WHERE balance_id=? AND isolated_qty>=?
                            """,qty,qty,balances.get(0),qty)!=1) throw new IllegalArgumentException("隔离库存不足或已过期");
                    recordLocated(balances.get(0),location.longValue(),warehouse,product,batch,qty,id,"management_release","管理冻结审批解除");
                    continue;
                }
                if (r.get("pendingBalance") instanceof Number pending) {
                    long balance = pending.longValue();
                    if (jdbcTemplate.update("""
                            UPDATE inventory_balance bal JOIN inventory_batch ib USING(batch_id)
                               SET bal.isolated_qty=bal.isolated_qty-?,bal.locked_qty=bal.locked_qty+?
                             WHERE bal.balance_id=? AND bal.warehouse_id=? AND bal.batch_id=?
                               AND bal.location_id IS NULL AND bal.isolated_qty>=?
                               AND (ib.expire_date IS NULL OR ib.expire_date>=CURRENT_DATE)
                            """,qty,qty,balance,warehouse,batch,qty)!=1
                            || jdbcTemplate.update("""
                            UPDATE warehouse_putaway SET freeze_event_id=NULL
                             WHERE batch_id=? AND freeze_event_id=? AND completed_at IS NULL
                            """,batch,r.get("event_id"))!=1)
                        throw new IllegalArgumentException("待上架冻结状态已变化或批次已过期");
                    recordLocated(balance,null,warehouse,((Number)r.get("product_id")).longValue(),
                            batch,qty,id,"management_release","管理冻结解除，恢复待上架锁定");
                } else {
                    if (jdbcTemplate.update("""
                    UPDATE inventory_balance bal JOIN inventory_batch ib USING(batch_id)
                       SET bal.isolated_qty=bal.isolated_qty-?
                     WHERE bal.warehouse_id=? AND bal.batch_id=? AND bal.location_id IS NULL
                       AND bal.isolated_qty>=? AND (ib.expire_date IS NULL OR ib.expire_date>=CURRENT_DATE)
                    """,qty,warehouse,batch,qty)!=1) throw new IllegalArgumentException("隔离库存不足或已过期");
                support.receiveAvailable(warehouse,((Number)r.get("product_id")).longValue(),batch,qty,
                        "management_release","recall_event",id,"管理冻结审批解除");
                }
                jdbcTemplate.update("""
                UPDATE management_freeze_trace s JOIN inventory_batch_trace_code t USING(trace_code_id)
                  JOIN udi_trace_code u USING(trace_code_id)
                   SET t.lifecycle_status=s.lifecycle,u.current_status=s.previous_status,u.risk_level=s.previous_risk,
                       u.last_event_name='管理冻结审批解除',u.last_event_time=NOW()
                 WHERE s.recall_id=? AND t.current_warehouse_id=? AND t.batch_id=?
                   AND t.lifecycle_status='isolated' AND u.current_status='isolated'
                """,r.get("source_biz_id"),warehouse,batch);
            }
            jdbcTemplate.update("UPDATE recall_event SET status='released',release_approved_by=?,release_time=NOW() WHERE recall_id=?",user,id);
        } else throw new IllegalArgumentException("请先申请，由其他有权限人员审批，不可重复提交");
        support.writeAudit("recall","release_"+action,id,no,"管理冻结解除");
        return Map.of("recallNo",no,"action",action);
    }

    // 上架、特批和冻结共用任务行锁。只转移任务未分配量，不释放其他业务占用。
    private BigDecimal isolatePending(long warehouse,long product,long batch,long balance,
                                      BigDecimal total,long id,String reason) {
        var tasks=jdbcTemplate.queryForList("""
                SELECT quantity FROM warehouse_putaway WHERE batch_id=? AND balance_id=? AND warehouse_id=?
                   AND completed_at IS NULL AND freeze_event_id IS NULL FOR UPDATE
                """,BigDecimal.class,batch,balance,warehouse);
        if(tasks.size()!=1) throw new IllegalArgumentException("上架任务已变化，请刷新后重新冻结");
        var allocated=jdbcTemplate.queryForList("""
                SELECT quantity FROM putaway_allocation WHERE batch_id=? FOR UPDATE
                """,BigDecimal.class,batch).stream().reduce(BigDecimal.ZERO,BigDecimal::add);
        var qty=tasks.get(0).subtract(allocated);
        if(qty.signum()<=0 || qty.compareTo(total)>0 || jdbcTemplate.update("""
                UPDATE inventory_balance SET locked_qty=locked_qty-?,isolated_qty=isolated_qty+?
                 WHERE balance_id=? AND warehouse_id=? AND product_id=? AND batch_id=?
                   AND location_id IS NULL AND locked_qty>=?
                """,qty,qty,balance,warehouse,product,batch,qty)!=1)
            throw new IllegalArgumentException("待上架锁定数量不足，请核对后重新冻结");
        long event=recordLocated(balance,null,warehouse,product,batch,qty.negate(),id,
                "recall_isolate","待上架冻结："+reason);
        jdbcTemplate.update("UPDATE warehouse_putaway SET freeze_event_id=? WHERE batch_id=?",event,batch);
        return total.subtract(qty);
    }

    private void moveLocated(long warehouse,long product,long batch,BigDecimal remaining,long id,String reason,boolean recall) {
        var rows=jdbcTemplate.queryForList("""
                SELECT balance_id,location_id,available_qty FROM inventory_balance
                 WHERE warehouse_id=? AND product_id=? AND batch_id=? AND available_qty>0
                 ORDER BY balance_id FOR UPDATE
                """,warehouse,product,batch);
        for(var row:rows) {
            long balance=((Number)row.get("balance_id")).longValue();
            Long location=row.get("location_id") instanceof Number n?n.longValue():null;
            BigDecimal qty=remaining.min((BigDecimal)row.get("available_qty"));
            if(jdbcTemplate.update("""
                    UPDATE inventory_balance SET available_qty=available_qty-?,isolated_qty=isolated_qty+?
                     WHERE balance_id=? AND available_qty>=?
                    """,qty,recall?BigDecimal.ZERO:qty,balance,qty)!=1)
                throw new IllegalArgumentException("分货位可用库存不足");
            recordLocated(balance,location,warehouse,product,batch,qty.negate(),id,
                    recall?"warehouse_transfer_out":"recall_isolate",reason);
            remaining=remaining.subtract(qty);
            if(remaining.signum()==0) return;
        }
        throw new IllegalArgumentException("分货位可用库存不足，请核实待上架及占用库存");
    }

    private long recordLocated(long balance,Long location,long warehouse,long product,long batch,BigDecimal qty,
                               long id,String type,String reason) {
        var after=jdbcTemplate.queryForObject("SELECT available_qty FROM inventory_balance WHERE balance_id=?",BigDecimal.class,balance);
        var event=events.record(new InventoryEventCommand(type,"recall_event",id,warehouse,product,batch,qty,after,
                reason,List.of(),location,null));
        jdbcTemplate.update("UPDATE inventory_balance SET last_event_id=? WHERE balance_id=?",event,balance);
        return event;
    }

    private List<Map<String,Object>> existingFreeze(Long product,String scope,String warehouse,String batch) {
        var sql=new StringBuilder("""
            SELECT e.event_id eventId,e.batch_id batchId,w.warehouse_id warehouseId,
                   ib.system_batch_no systemBatchNo,ib.production_batch_no productionBatchNo,
                   w.warehouse_name warehouseName,-e.qty_change totalQty
              FROM inventory_event e JOIN inventory_batch ib USING(batch_id)
              JOIN warehouse w ON w.warehouse_id=e.warehouse_id
             WHERE e.product_id=? AND e.event_type='recall_isolate' AND w.status=1 AND w.deleted=0
               AND (?='' OR ib.system_batch_no=? OR ib.production_batch_no=?)
               AND EXISTS (SELECT 1 FROM freeze_event_hold h JOIN recall_event a USING(recall_id)
                            WHERE h.event_id=e.event_id AND a.status='isolated' FOR SHARE)
            """);
        List<Object> args=new ArrayList<>(List.of(product,batch,batch,batch));
        dataScope.appendScope(sql,args,"w.dept_id",null);
        switch (scope) {
            case "primary" -> sql.append(" AND (w.warehouse_type LIKE '%一级%' OR w.warehouse_type LIKE '%中心%')");
            case "secondary" -> sql.append(" AND w.warehouse_type LIKE '%二级%'");
            case "tertiary" -> sql.append(" AND w.warehouse_type LIKE '%三级%'");
        }
        if (!warehouse.isBlank()) {
            sql.append(" AND w.warehouse_name=?");
            args.add(warehouse);
        }
        return jdbcTemplate.queryForList(sql+" FOR SHARE",args.toArray());
    }

    private boolean isCenterWarehouse(Map<String, Object> row) {
        String type = String.valueOf(row.get("warehouseType"));
        return type.contains("一级") || type.contains("中心");
    }

    public List<Map<String, Object>> pendingRecallReceipts() {
        return queryPendingRecallReceipts(null).rows();
    }

    @Transactional(readOnly = true)
    public PageResponse<Map<String, Object>> pendingRecallReceipts(PageRequest page) {
        return queryPendingRecallReceipts(page);
    }

    private PageResponse<Map<String, Object>> queryPendingRecallReceipts(PageRequest page) {
        StringBuilder where = new StringBuilder("""
                 WHERE r.business_type = 'recall' AND r.status = 'pending_receipt'
                   AND w.deleted = 0 AND w.status = 1
                   AND (w.warehouse_type LIKE '%一级%' OR w.warehouse_type LIKE '%中心%')
                """);
        List<Object> args = new ArrayList<>();
        dataScope.appendScope(where, args, "w.dept_id", null);
        String from = """
                  FROM recall_event r JOIN warehouse w ON w.warehouse_id = r.destination_warehouse_id
                """ + where;
        return JdbcPageQuery.fetch(jdbcTemplate, page, """
                SELECT r.recall_no AS recallNo, w.warehouse_name AS destinationWarehouse,
                       r.affected_qty AS quantity,
                       DATE_FORMAT(r.create_time, '%Y-%m-%d %H:%i:%s') AS createTime,
                       (SELECT GROUP_CONCAT(DISTINCT e.warehouse_name_snapshot ORDER BY e.warehouse_name_snapshot SEPARATOR '、')
                          FROM inventory_event e
                         WHERE e.source_biz_type = 'recall_event' AND e.source_biz_id = r.recall_id
                           AND e.event_type = 'warehouse_transfer_out' AND e.qty_change < 0) AS sourceWarehouses
                """, from, " ORDER BY r.create_time DESC, r.recall_id DESC", args);
    }

    @Transactional
    public Map<String, Object> receiveRecall(String recallNo) {
        var records = jdbcTemplate.queryForList("""
                SELECT recall_id AS recallId, destination_warehouse_id AS destinationId, status,
                       affected_qty AS quantity
                  FROM recall_event WHERE recall_no = ? AND business_type = 'recall' FOR UPDATE
                """, recallNo);
        if (records.isEmpty()) throw new IllegalArgumentException("未找到召回退库单");
        var record = records.get(0);
        if (!(record.get("destinationId") instanceof Number target)) {
            throw new IllegalArgumentException("只有待签收的召回退库单可以入库");
        }
        long recallId = ((Number) record.get("recallId")).longValue();
        long destination = target.longValue();
        StringBuilder warehouseQuery = new StringBuilder("""
                SELECT w.warehouse_name AS name FROM warehouse w
                 WHERE w.warehouse_id = ? AND w.deleted = 0 AND w.status = 1
                   AND (w.warehouse_type LIKE '%一级%' OR w.warehouse_type LIKE '%中心%')
                """);
        List<Object> warehouseArgs = new ArrayList<>();
        warehouseArgs.add(destination);
        dataScope.appendScope(warehouseQuery, warehouseArgs, "w.dept_id", null);
        var warehouses = jdbcTemplate.queryForList(warehouseQuery + " FOR SHARE", warehouseArgs.toArray());
        if (warehouses.isEmpty()) throw new AccessDeniedException("接收中心库不可用或超出当前操作人的数据范围");
        if ("received".equals(record.get("status"))) return Map.of("recallNo", recallNo, "status", "received");
        if (!"pending_receipt".equals(record.get("status"))) {
            throw new IllegalArgumentException("只有待签收的召回退库单可以入库");
        }
        String destinationName = String.valueOf(warehouses.get(0).get("name"));
        var outgoing = jdbcTemplate.queryForList("""
                SELECT event_id AS eventId, warehouse_id AS sourceId, product_id AS productId,
                       batch_id AS batchId, -qty_change AS quantity
                  FROM inventory_event
                 WHERE source_biz_type = 'recall_event' AND source_biz_id = ?
                   AND event_type = 'warehouse_transfer_out' AND qty_change < 0
                 ORDER BY product_id, batch_id, event_id
                """, recallId);
        BigDecimal shipped = outgoing.stream().map(row -> (BigDecimal) row.get("quantity")).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (shipped.signum() <= 0 || shipped.compareTo((BigDecimal) record.get("quantity")) != 0) {
            throw new IllegalArgumentException("退库出库明细与单据数量不一致");
        }
        new QuotaPackagePricingService(jdbcTemplate).lockProducts(outgoing.stream()
                .map(row -> ((Number) row.get("productId")).longValue()).toList());
        for (var row : outgoing) {
            InstitutionTransferService.requireInternal(jdbcTemplate,((Number)row.get("sourceId")).longValue(),destination);
            Long eventId = support.receiveAvailable(destination, ((Number) row.get("productId")).longValue(),
                    ((Number) row.get("batchId")).longValue(), (BigDecimal) row.get("quantity"),
                    "warehouse_transfer_in", "recall_event", recallId, "中心库签收召回退库：" + recallNo);
            support.isolateSpecificBatch(destination, ((Number) row.get("productId")).longValue(),
                    ((Number) row.get("batchId")).longValue(), (BigDecimal) row.get("quantity"),
                    "recall_event", recallId, "召回签收后继续隔离：" + recallNo);
            List<Long> traces = jdbcTemplate.queryForList("""
                    SELECT trace_code_id FROM inventory_event_trace_code
                     WHERE event_id = ? AND trace_type = 'high_value_unit' ORDER BY trace_code_id
                    """, Long.class, row.get("eventId"));
            for (Long traceId : traces) {
                int changed = jdbcTemplate.update("""
                        UPDATE inventory_batch_trace_code
                           SET current_warehouse_id = ?, lifecycle_status = 'isolated'
                         WHERE trace_code_id = ? AND current_warehouse_id = ? AND lifecycle_status = 'recall_in_transit'
                        """, destination, traceId, row.get("sourceId"));
                if (changed != 1) throw new IllegalArgumentException("召回唯一码状态已变化，不能签收入库");
                jdbcTemplate.update("""
                        UPDATE udi_trace_code SET current_status = 'isolated', current_location = ?,
                               current_department = NULL, last_event_name = '召回签收隔离', last_event_time = NOW()
                         WHERE trace_code_id = ?
                        """, destinationName, traceId);
                writeRecallTraceEvent(traceId, recallNo, "recall_receipt", "召回签收隔离", "中心库确认签收并隔离");
            }
            if (!traces.isEmpty()) support.linkInventoryEventTraceCodes(eventId, traceLinks(traces));
        }
        jdbcTemplate.update("UPDATE recall_event SET status = 'received', received_time = NOW() WHERE recall_id = ?", recallId);
        support.writeAudit("recall", "recall_return_received", recallId, recallNo, "中心库签收入库：" + shipped);
        return Map.of("recallNo", recallNo, "status", "received", "receivedQty", shipped);
    }

    private List<Map<String, Object>> recallInventoryRows(Long productId, String scope, String warehouseName, String batchNo) {
        List<Object> args = new ArrayList<>();
        args.add(productId);
        StringBuilder where = new StringBuilder(" WHERE stock.product_id = ? AND stock.total_qty > 0");
        dataScope.appendScope(where, args, "w.dept_id", null);
        switch (scope) {
            case "primary" -> where.append(" AND (w.warehouse_type LIKE '%一级%' OR w.warehouse_type LIKE '%中心%')");
            case "secondary" -> where.append(" AND w.warehouse_type LIKE '%二级%'");
            case "tertiary" -> where.append(" AND w.warehouse_type LIKE '%三级%'");
            default -> { }
        }
        if (!warehouseName.isBlank()) {
            where.append(" AND w.warehouse_name = ?");
            args.add(warehouseName);
        }
        if (batchNo != null && !batchNo.isBlank()) {
            where.append(" AND (ib.system_batch_no = ? OR ib.production_batch_no = ?)");
            args.add(batchNo.trim());
            args.add(batchNo.trim());
        }
        return jdbcTemplate.queryForList("""
                SELECT w.warehouse_id AS warehouseId, w.warehouse_name AS warehouseName,
                       w.warehouse_type AS warehouseType, p.product_code AS productCode,
                       p.product_name AS productName, p.spec_model AS specModel,
                       COALESCE(m.manufacturer_name, '-') AS manufacturerName, p.unit,
                       p.purchase_price AS unitPrice, ib.batch_id AS batchId,
                       ib.system_batch_no AS systemBatchNo, ib.production_batch_no AS productionBatchNo,
                       stock.loose_qty AS looseQty, stock.package_qty AS packageQty,
                       stock.total_qty AS totalQty,stock.located, t.balance_id AS pendingBalance
                  FROM (
                    SELECT warehouse_id, product_id, batch_id, SUM(loose_qty) AS loose_qty,
                           SUM(package_qty) AS package_qty, SUM(loose_qty + package_qty) AS total_qty,MAX(located) located
                      FROM (
                        SELECT bal.warehouse_id, bal.product_id, bal.batch_id,
                               GREATEST(SUM(bal.available_qty + bal.locked_qty) - COALESCE(signed_pkg.package_qty, 0)
                                 - SUM(COALESCE(return_locked.return_qty, 0)), 0) AS loose_qty,
                               CAST(0 AS DECIMAL(18,4)) AS package_qty,MAX(bal.location_id IS NOT NULL) located
                          FROM inventory_balance bal
                          LEFT JOIN (
                            SELECT ri.balance_id, SUM(ri.quantity) AS return_qty
                              FROM stock_return_item ri
                              JOIN stock_return_order ro ON ro.return_id = ri.return_id
                             WHERE ro.status IN ('pending_confirm', 'pending_finance') AND ri.balance_id IS NOT NULL
                             GROUP BY ri.balance_id
                          ) return_locked ON return_locked.balance_id = bal.balance_id
                          LEFT JOIN (
                            SELECT qpl.warehouse_id, qpl.product_id, src.batch_id, SUM(src.source_qty) AS package_qty
                              FROM quota_package_label qpl
                              JOIN quota_package_label_source src ON src.label_id = qpl.label_id
                             WHERE qpl.status = 'signed'
                             GROUP BY qpl.warehouse_id, qpl.product_id, src.batch_id
                          ) signed_pkg ON signed_pkg.warehouse_id = bal.warehouse_id
                            AND signed_pkg.product_id = bal.product_id AND signed_pkg.batch_id = bal.batch_id
                         WHERE bal.available_qty > 0 OR bal.locked_qty > 0
                         GROUP BY bal.warehouse_id, bal.product_id, bal.batch_id, signed_pkg.package_qty
                        UNION ALL
                        SELECT qpl.warehouse_id, qpl.product_id, src.batch_id,
                               CAST(0 AS DECIMAL(18,4)) AS loose_qty, SUM(src.source_qty) AS package_qty,0 located
                          FROM quota_package_label qpl
                          JOIN quota_package_label_source src ON src.label_id = qpl.label_id
                         WHERE qpl.status IN ('pending_print', 'available', 'delivered', 'signed')
                         GROUP BY qpl.warehouse_id, qpl.product_id, src.batch_id
                      ) converted_stock
                     GROUP BY warehouse_id, product_id, batch_id
                  ) stock
                  JOIN warehouse w ON w.warehouse_id = stock.warehouse_id AND w.deleted = 0 AND w.status = 1
                  JOIN product p ON p.product_id = stock.product_id
                  JOIN inventory_batch ib ON ib.batch_id = stock.batch_id
                  LEFT JOIN warehouse_putaway t ON t.batch_id=stock.batch_id AND t.warehouse_id=stock.warehouse_id
                       AND t.completed_at IS NULL AND t.freeze_event_id IS NULL
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                """ + where + " ORDER BY w.warehouse_type, w.warehouse_name, ib.system_batch_no", args.toArray());
    }

    private void unpackRecallPackages(List<Map<String, Object>> candidates, Long productId, Long recallId, String reason) {
        for (Map<String, Object> candidate : candidates) {
            if (((BigDecimal) candidate.get("packageQty")).signum() <= 0) continue;
            Long warehouseId = ((Number) candidate.get("warehouseId")).longValue();
            Long batchId = ((Number) candidate.get("batchId")).longValue();
            List<Map<String, Object>> labels = jdbcTemplate.queryForList("""
                    SELECT DISTINCT qpl.label_id AS labelId, qpl.label_no AS labelNo, qpl.status,
                           qpl.package_quantity AS packageQuantity, qpl.product_id AS productId, qpl.warehouse_id AS warehouseId
                      FROM quota_package_label qpl
                      JOIN quota_package_label_source src ON src.label_id = qpl.label_id
                     WHERE qpl.status IN ('pending_print', 'available', 'delivered', 'signed') AND qpl.warehouse_id = ?
                       AND qpl.product_id = ? AND src.batch_id = ?
                     FOR UPDATE
                    """, warehouseId, productId, batchId);
            for (Map<String, Object> label : labels) {
                Long labelId = ((Number) label.get("labelId")).longValue();
                String statusBefore = String.valueOf(label.get("status"));
                var sources = QuotaPackageSources.lockedSources(jdbcTemplate, label);
                if ("delivered".equals(statusBefore)) {
                    List<Long> deliveries = jdbcTemplate.queryForList("SELECT delivery_id FROM spd_delivery_package_binding WHERE label_id = ? AND returned = 0 AND recalled = 0 FOR UPDATE", Long.class, labelId);
                    jdbcTemplate.update("UPDATE spd_delivery_package_binding SET recalled = 1 WHERE label_id = ? AND returned = 0 AND recalled = 0", labelId);
                    for (Long delivery : deliveries) reconcileRecallDelivery(delivery);
                }
                BigDecimal unpacked = BigDecimal.ZERO;
                for (Map<String, Object> source : sources) {
                    BigDecimal sourceQty = (BigDecimal) source.get("sourceQty");
                    if (!"signed".equals(statusBefore)) {
                        support.receiveAvailable(warehouseId, productId,
                                ((Number) source.get("batchId")).longValue(), sourceQty,
                                "quota_unpack_in", "recall_event", recallId, "召回自动解包：" + reason);
                    }
                    unpacked = unpacked.add(sourceQty);
                }
                jdbcTemplate.update("UPDATE quota_package_label SET status = 'void', version = version + 1 WHERE label_id = ? AND status IN ('pending_print', 'available', 'delivered', 'signed')", labelId);
                jdbcTemplate.update("""
                        UPDATE udi_trace_code utc
                        JOIN quota_package_label qpl ON qpl.trace_code_id = utc.trace_code_id
                           SET utc.current_status = 'unpacked', utc.package_status = 'void',
                               utc.last_event_name = '召回自动解包', utc.last_event_time = NOW()
                         WHERE qpl.label_id = ? AND utc.trace_scope = 'low_value_quota_pack'
                        """, labelId);
                support.writePackageEvent(jdbcTemplate, labelId, "recall_unpack_to_loose", statusBefore, "void",
                        unpacked, "召回自动解包：" + reason);
            }
        }
    }

    private void releaseRecallReservations(List<Map<String, Object>> candidates, Long productId) {
        for (Map<String, Object> candidate : candidates) {
            var deliveries = jdbcTemplate.queryForList("""
                    SELECT r.reservation_id AS reservationId, r.delivery_id AS deliveryId,
                           r.balance_id AS balanceId, r.quantity, d.delivery_type AS deliveryType
                      FROM spd_delivery_reservation r
                      JOIN spd_delivery_order d ON d.delivery_id = r.delivery_id
                     WHERE r.warehouse_id = ? AND r.product_id = ? AND r.batch_id = ?
                       AND r.status = 'reserved' AND d.status = 'picked'
                     ORDER BY r.delivery_id, r.reservation_id FOR UPDATE
                    """, candidate.get("warehouseId"), productId, candidate.get("batchId"));
            var looseDeliveries = new java.util.LinkedHashSet<Long>();
            for (var reservation : deliveries) {
                if (jdbcTemplate.update("""
                        UPDATE spd_delivery_reservation SET status = 'released'
                         WHERE reservation_id = ? AND status = 'reserved'
                        """, reservation.get("reservationId")) != 1) {
                    throw new IllegalArgumentException("配送预占已变化，请刷新后重新处理召回");
                }
                support.releaseLockedToAvailable(((Number) reservation.get("balanceId")).longValue(),
                        (BigDecimal) reservation.get("quantity"));
                if ("loose".equals(reservation.get("deliveryType"))) {
                    looseDeliveries.add(((Number) reservation.get("deliveryId")).longValue());
                }
            }
            looseDeliveries.forEach(this::reconcileRecallDelivery);
            List<Map<String, Object>> reserved = jdbcTemplate.queryForList("""
                    SELECT r.reservation_id AS reservationId, r.task_id AS taskId,
                           r.balance_id AS balanceId, r.reserved_qty AS quantity
                      FROM quota_packing_task_reservation r
                      JOIN inventory_balance bal ON bal.balance_id = r.balance_id
                     WHERE bal.warehouse_id = ? AND bal.product_id = ? AND bal.batch_id = ?
                       AND r.status = 'reserved' ORDER BY r.reservation_id FOR UPDATE
                    """, candidate.get("warehouseId"), productId, candidate.get("batchId"));
            for (Map<String, Object> reservation : reserved) {
                support.releaseLockedToAvailable(((Number) reservation.get("balanceId")).longValue(), (BigDecimal) reservation.get("quantity"));
                jdbcTemplate.update("UPDATE quota_packing_task_reservation SET status = 'released' WHERE reservation_id = ? AND status = 'reserved'", reservation.get("reservationId"));
                jdbcTemplate.update("UPDATE quota_packing_task SET status = 'need_recalculate', reserved_loose_qty = GREATEST(reserved_loose_qty - ?, 0) WHERE task_id = ? AND status IN ('pending_confirm', 'need_recalculate')", reservation.get("quantity"), reservation.get("taskId"));
            }
        }
    }

    private List<Long> restrictTraceUnits(Long sourceWarehouse, Long productId, Long batchId,
                                         String recallNo, String reason, boolean recall,String target) {
        List<Long> units = jdbcTemplate.queryForList("""
                SELECT trace.trace_code_id FROM inventory_batch_trace_code trace
                  JOIN inventory_batch batch ON batch.batch_id = trace.batch_id
                  JOIN udi_trace_code code ON code.trace_code_id = trace.trace_code_id AND code.trace_scope = 'high_value'
                 WHERE trace.current_warehouse_id = ? AND trace.batch_id = ? AND batch.product_id = ?
                   AND trace.lifecycle_status NOT IN ('consumed', 'settled', 'void', 'cancelled', 'isolated', 'recall_in_transit',
                                                      'return_reserved', 'bound_deducted', 'bound_settled')
                   AND (?='' OR code.unique_code=?)
                 ORDER BY trace.trace_code_id FOR UPDATE
                """, Long.class, sourceWarehouse, batchId, productId,target,target);
        String status = recall ? "recall_in_transit" : "isolated";
        String eventName = recall ? "召回退库出库" : "库存隔离";
        for (Long traceId : units) {
            List<Long> deliveries = jdbcTemplate.queryForList("SELECT delivery_id FROM spd_delivery_trace_code WHERE trace_code_id = ? AND recalled = 0 FOR UPDATE", Long.class, traceId);
            jdbcTemplate.update("UPDATE spd_delivery_trace_code SET recalled = 1 WHERE trace_code_id = ?", traceId);
            for (Long delivery : deliveries) reconcileRecallDelivery(delivery);
            jdbcTemplate.update("UPDATE inventory_batch_trace_code SET lifecycle_status = ? WHERE trace_code_id = ?", status, traceId);
            jdbcTemplate.update("""
                    UPDATE udi_trace_code code JOIN warehouse w ON w.warehouse_id = ?
                      LEFT JOIN sys_dept d ON d.dept_id = w.dept_id
                       SET code.current_status = ?, code.risk_level = 'exception',
                           code.current_location = w.warehouse_name, code.current_department = d.dept_name,
                           code.last_event_name = ?, code.last_event_time = NOW()
                     WHERE code.trace_code_id = ?
                    """, sourceWarehouse, status, eventName, traceId);
            writeRecallTraceEvent(traceId, recallNo, recall ? "recall_dispatch" : "recall_isolation", eventName, reason);
        }
        return units;
    }

    private List<InventoryEventCommand.TraceLink> traceLinks(List<Long> traces) {
        return traces.stream().map(id -> new InventoryEventCommand.TraceLink(id, "high_value_unit", BigDecimal.ONE)).toList();
    }

    private void writeRecallTraceEvent(Long traceId, String recallNo, String type, String name, String remark) {
        jdbcTemplate.update("""
                INSERT INTO udi_trace_event (trace_code_id, event_no, event_type, event_name, biz_no, status, remark, sort_order, event_time)
                VALUES (?, ?, ?, ?, ?, 'done', ?, 80, NOW())
                """, traceId, support.nextNo(com.hospital.spd.common.service.DocumentKind.UDI_TRACE_EVENT), type, name, recallNo, remark);
    }

    private void reconcileRecallDelivery(Long deliveryId) {
        jdbcTemplate.update("""
                UPDATE spd_delivery_order d SET quantity =
                  CASE WHEN d.delivery_type = 'loose' THEN
                    (SELECT COALESCE(SUM(r.quantity), 0) FROM spd_delivery_reservation r
                      WHERE r.delivery_id = d.delivery_id AND r.status = 'reserved')
                  WHEN d.delivery_type = 'package' THEN
                    (SELECT COALESCE(SUM(b.package_quantity), 0) FROM spd_delivery_package_binding b WHERE b.delivery_id = d.delivery_id AND b.recalled = 0 AND b.returned = 0)
                  ELSE (SELECT COUNT(*) FROM spd_delivery_trace_code t WHERE t.delivery_id = d.delivery_id AND t.recalled = 0) END
                 WHERE d.delivery_id = ? AND d.status = 'picked'
                """, deliveryId);
        jdbcTemplate.update("UPDATE spd_delivery_order SET status = 'cancelled' WHERE delivery_id = ? AND status = 'picked' AND quantity = 0", deliveryId);
        jdbcTemplate.update("""
                UPDATE department_requisition r JOIN spd_delivery_order d ON d.requisition_no = r.requisition_no
                   SET r.status = CASE WHEN
                       (SELECT COALESCE(SUM(active.quantity), 0) FROM spd_delivery_order active
                         WHERE active.requisition_no = r.requisition_no AND active.status <> 'cancelled') = 0
                       THEN 'approved' ELSE 'partial_picked' END
                 WHERE d.delivery_id = ? AND r.status IN ('picked', 'partial_picked')
                """, deliveryId);
    }

    private static String normalizeScope(String value) {
        String scope = value == null ? "all" : value.trim();
        if (!List.of("all", "primary", "secondary", "tertiary").contains(scope)) {
            throw new IllegalArgumentException("召回范围不正确");
        }
        return scope;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private Long findWarehouseId(String warehouseName) {
        StringBuilder where = new StringBuilder(" WHERE warehouse_name = ? AND deleted = 0 AND status = 1");
        List<Object> args = new ArrayList<>();
        args.add(warehouseName);
        dataScope.appendScope(where, args, "dept_id", null);
        List<Long> ids = jdbcTemplate.queryForList("SELECT warehouse_id FROM warehouse" + where + " LIMIT 1", Long.class, args.toArray());
        if (ids.isEmpty()) throw new AccessDeniedException("库房不存在或超出当前操作人的数据范围");
        return ids.get(0);
    }

    private Map<String, Object> findRecallDestination() {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        dataScope.appendScope(where, args, "dept_id", null);
        where.append("""
                 AND deleted = 0 AND status = 1
                 AND (warehouse_type LIKE '%一级%' OR warehouse_type LIKE '%中心%')
                 ORDER BY warehouse_id LIMIT 1
                """);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT warehouse_id AS warehouseId, warehouse_name AS warehouseName
                  FROM warehouse
                """ + where, args.toArray());
        if (rows.isEmpty()) throw new AccessDeniedException("当前数据范围内没有可用的中心库");
        return rows.get(0);
    }

    private static String requireText(Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) throw new IllegalArgumentException(key + " is required");
        return String.valueOf(value).trim();
    }

    private static BigDecimal requirePositive(Map<String, Object> body, String key) {
        BigDecimal value = new BigDecimal(requireText(body, key));
        if (value.compareTo(BigDecimal.ZERO) <= 0) throw new IllegalArgumentException(key + " must be greater than zero");
        return com.hospital.spd.common.QuantityRules.positive(value, "数量");
    }

    private static Long longValue(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        return Long.valueOf(String.valueOf(value));
    }

    private Map<String, Object> findProduct(String productCode) {
        return jdbcTemplate.queryForMap("""
                SELECT product_id AS productId, product_code AS productCode, product_name AS productName,
                       unit, purchase_price AS purchasePrice, is_high_value AS highValue
                  FROM product WHERE product_code = ? AND deleted = 0 AND status = 1 FOR UPDATE
                """, productCode);
    }

}
