package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.specialty.service.QuotaPackageTraceFlowService;
import com.hospital.spd.specialty.service.HighValueTraceFlowService;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.InventoryEventCommand;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.hospital.spd.common.service.DocumentKind.CONSUMPTION_RED_FLUSH;
import static com.hospital.spd.common.service.DocumentKind.DEPARTMENT_CONSUMPTION;

/**
 * Owns department consumption creation and reversal inside Operational Closure.
 */
@Service
public class OperationalConsumptionModule {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.hospital.spd.integration.McpPhase3Outbox phase3Outbox;


    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final OperatorContextProvider operatorContextProvider;
    private final SettlementPointService settlementPointService;
    private final QuotaPackageTraceFlowService quotaPackageTraceFlowService;
    private final HighValueTraceFlowService highValueTraceFlowService;
    private static final String MANUAL_HIGH_VALUE = "manual_high_value";

    public OperationalConsumptionModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support, OperatorContext::system,
                new SettlementPointService(jdbcTemplate, support),
                new QuotaPackageTraceFlowService(jdbcTemplate, support));
    }

    OperationalConsumptionModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                                 QuotaPackageTraceFlowService quotaPackageTraceFlowService) {
        this(jdbcTemplate, support, OperatorContext::system,
                new SettlementPointService(jdbcTemplate, support), quotaPackageTraceFlowService);
    }

    @Autowired
    public OperationalConsumptionModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                                        OperatorContextProvider operatorContextProvider,
                                        SettlementPointService settlementPointService,
                                        QuotaPackageTraceFlowService quotaPackageTraceFlowService) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.operatorContextProvider = operatorContextProvider;
        this.settlementPointService = settlementPointService;
        this.quotaPackageTraceFlowService = quotaPackageTraceFlowService;
        this.highValueTraceFlowService = new HighValueTraceFlowService(jdbcTemplate, support, operatorContextProvider);
    }

    @Transactional
    public Map<String, Object> createConsumption(Map<String, Object> body) {
        String operationId = body.get("operationId") instanceof String value && !value.isBlank()
                ? value.trim() : null;
        String deptName = requireText(body, "deptName");
        String warehouseName = requireText(body, "warehouseName");
        String productCode = requireText(body, "productCode");
        BigDecimal quantity = requirePositive(body, "quantity");
        Map<String, Object> destination = resolveDestination(body, deptName, warehouseName);
        Long deptId = ((Number) destination.get("deptId")).longValue();
        Long warehouseId = ((Number) destination.get("warehouseId")).longValue();
        Long tertiaryWarehouseId = resolveTertiaryWarehouse(deptId, warehouseId,
                String.valueOf(destination.get("warehouseType")), body.get("tertiaryWarehouseId"));
        if (tertiaryWarehouseId!=null)
            InstitutionTransferService.requireInternal(jdbcTemplate,warehouseId,tertiaryWarehouseId);
        new DepartmentRequisitionAccessService(jdbcTemplate, operatorContextProvider).requireDepartment(deptId);
        if (body.get("patientNo") instanceof String patient && !patient.isBlank()) {
            throw new IllegalArgumentException("患者标识不能代替计费回执，请通过高值患者绑定及计费流程办理");
        }
        if (operationId != null) {
            Map<String, Object> existing = existingConsumption(operationId, deptId, warehouseId, productCode,
                    quantity, tertiaryWarehouseId, body.get("uniqueCode"));
            if (existing != null) return existing;
        }
        Map<String, Object> product = findProduct(productCode);
        Long productId = ((Number) product.get("productId")).longValue();
        boolean highValue = Boolean.TRUE.equals(product.get("highValue"))
                || product.get("highValue") instanceof Number flag && flag.intValue() == 1;
        if (highValue && (!(body.get("uniqueCode") instanceof String code) || code.isBlank())) {
            throw new IllegalArgumentException("请先扫描高值耗材唯一码，再登记科室消耗");
        }
        if (highValue && tertiaryWarehouseId == null) {
            throw new IllegalArgumentException("高值领用需要有效三级库，实际使用须通过计费回执处理");
        }
        var units = highValue ? highValueTraceFlowService.requireUnits(
                List.of(requireText(body, "uniqueCode")), quantity, productId, warehouseId, List.of("signed")) : List.<HighValueTraceFlowService.TraceUnit>of();
        OperatorContext operator = operatorContextProvider.current();
        String consumptionNo = support.nextNo(DEPARTMENT_CONSUMPTION);
        String relatedBiz = highValue ? "high_value_tertiary_transfer" : "inventory";
        KeyHolder keyHolder = new GeneratedKeyHolder();
        try {
            jdbcTemplate.update(connection -> {
                PreparedStatement ps = connection.prepareStatement("""
                        INSERT INTO department_consumption (
                          consumption_no, dept_id, warehouse_id, consumption_type, related_biz_type, operation_id,
                          status, consume_by
                        ) VALUES (?, ?, ?, 'department_consumption', ?, ?, 'confirmed', ?)
                        """, Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, consumptionNo);
                ps.setLong(2, deptId);
                ps.setLong(3, warehouseId);
                ps.setString(4, relatedBiz);
                if (operationId == null) ps.setNull(5, java.sql.Types.VARCHAR); else ps.setString(5, operationId);
                ps.setLong(6, operator.userId());
                return ps;
            }, keyHolder);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            Map<String, Object> existing = operationId == null ? null : existingConsumption(operationId, deptId, warehouseId, productCode,
                    quantity, tertiaryWarehouseId, body.get("uniqueCode"));
            if (existing != null) return existing;
            throw duplicate;
        }
        Long consumptionId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        if (highValue) {
            return transferHighValueToTertiary(consumptionId, consumptionNo, warehouseId, tertiaryWarehouseId,
                    productId, units, deptName, null, null);
        }
        List<SupplyChainSupport.InventoryDeduction> deductions = support.consumeAvailableFifo(
                warehouseId, ((Number) product.get("productId")).longValue(), quantity,
                "department_consumption_out", "department_consumption", consumptionId,
                "department consumption confirmed");
        BigDecimal amount = BigDecimal.ZERO;
        for (SupplyChainSupport.InventoryDeduction deduction : deductions) {
            BigDecimal itemAmount = deduction.quantity().multiply(deduction.unitPrice()).setScale(2,java.math.RoundingMode.HALF_UP);
            Long tertiaryEventId = tertiaryWarehouseId == null ? null : support.receiveAvailable(
                    tertiaryWarehouseId, ((Number) product.get("productId")).longValue(), deduction.batchId(),
                    deduction.quantity(), "tertiary_in", "department_consumption", consumptionId,
                    "二级库扫码消耗转入三级库");
            jdbcTemplate.update("""
                    INSERT INTO department_consumption_item (
                      consumption_id, product_id, batch_id, quantity, unit_price, amount, inventory_issue_event_id,
                      tertiary_warehouse_id, tertiary_in_event_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, consumptionId, product.get("productId"), deduction.batchId(), deduction.quantity(),
                    deduction.unitPrice(), itemAmount, deduction.eventId(), tertiaryWarehouseId, tertiaryEventId);
            amount = amount.add(itemAmount);
        }
        RequisitionOriginSql.captureConsumption(jdbcTemplate, consumptionId);
        settlementPointService.generateForConsumption(consumptionId);
        return Map.of("consumptionNo", consumptionNo, "amount", amount);
    }

    private Map<String, Object> existingConsumption(String operationId, Long deptId, Long warehouseId,
                                                    String productCode, BigDecimal quantity, Long tertiaryId, Object code) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT c.consumption_no AS consumptionNo, c.status, c.consume_by AS ownerId,
                       c.dept_id AS deptId, c.warehouse_id AS warehouseId, p.product_code AS productCode,
                       i.tertiary_warehouse_id AS tertiaryId, tc.unique_code AS uniqueCode,
                       SUM(i.quantity) AS quantity, SUM(i.amount) AS amount
                  FROM department_consumption c
                  JOIN department_consumption_item i ON i.consumption_id = c.consumption_id
                  JOIN product p ON p.product_id = i.product_id
                  LEFT JOIN udi_trace_code tc ON tc.trace_code_id = i.trace_code_id
                 WHERE c.operation_id = ?
                 GROUP BY c.consumption_id, p.product_code, i.tertiary_warehouse_id, tc.unique_code
                 FOR UPDATE
                """, operationId);
        if (rows.isEmpty()) return null;
        Map<String, Object> row = rows.get(0);
        Long savedTertiary = row.get("tertiaryId") instanceof Number n ? n.longValue() : null;
        if (rows.size() != 1 || !(row.get("ownerId") instanceof Number owner)
                || !Objects.equals(operatorContextProvider.current().userId(), owner.longValue())
                || !deptId.equals(((Number) row.get("deptId")).longValue())
                || !warehouseId.equals(((Number) row.get("warehouseId")).longValue())
                || !Objects.equals(tertiaryId, savedTertiary) || !productCode.equals(row.get("productCode"))
                || quantity.compareTo((BigDecimal) row.get("quantity")) != 0
                || !Objects.toString(code, "").trim().equals(Objects.toString(row.get("uniqueCode"), ""))) {
            throw new IllegalArgumentException("操作号已用于其他消耗请求，请核对原操作");
        }
        return Map.of("consumptionNo", row.get("consumptionNo"), "status", row.get("status"),
                "amount", row.get("amount"), "idempotent", true);
    }

    /** A physical return of unpacked units never revives a label or reverses supplier settlement. */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String,Object> returnLoose(String no,long item,BigDecimal qty,String key) {
        com.hospital.spd.common.QuantityRules.positive(qty,"退回数量");
        if (key==null || !key.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("退回请求标识无效");
        var actor=operatorContextProvider.current();
        if (actor.userId()==null) throw new org.springframework.security.access.AccessDeniedException("请先登录");
        var products=jdbcTemplate.queryForList("SELECT product_id FROM department_consumption_item WHERE item_id=?",Long.class,item);
        if (products.size()!=1) throw new IllegalArgumentException("未找到拆包记录");
        new QuotaPackagePricingService(jdbcTemplate).lockProducts(products);
        var originals=jdbcTemplate.queryForList("""
                SELECT c.consumption_id,c.consume_by,c.dept_id,c.warehouse_id,i.tertiary_warehouse_id,i.product_id,i.batch_id,
                       i.trace_code_id,i.quantity,s.item_id AS original_id,s.quantity AS settled_qty
                  FROM department_consumption c JOIN department_consumption_item i USING(consumption_id)
                  JOIN quota_package_label q ON q.label_id=c.related_biz_id AND q.trace_code_id=i.trace_code_id
                  JOIN warehouse w ON w.warehouse_id=c.warehouse_id AND w.status=1 AND w.deleted=0
                  JOIN warehouse t ON t.warehouse_id=i.tertiary_warehouse_id AND t.status=1 AND t.deleted=0 AND t.dept_id=c.dept_id
                  JOIN inventory_event e ON e.event_id=i.tertiary_in_event_id AND e.event_type='tertiary_in'
                        AND e.source_biz_type='department_consumption' AND e.source_biz_id=c.consumption_id
                        AND e.batch_id=i.batch_id AND e.product_id=i.product_id AND e.warehouse_id=t.warehouse_id AND e.qty_change=i.quantity
                  JOIN settlement_bill_item s ON s.source_biz_type='department_consumption_item' AND s.source_biz_id=i.item_id
                        AND s.product_id=i.product_id AND s.batch_id=i.batch_id
                 WHERE c.consumption_no=? AND i.item_id=? AND c.related_biz_type='quota_package_label'
                   AND c.status='confirmed' AND q.status='consumed'
                   AND (w.warehouse_type LIKE '%二级%' OR w.warehouse_type IN ('secondary','科室库'))
                   AND (t.warehouse_type LIKE '%三级%' OR t.warehouse_type='tertiary')
                   AND (t.parent_id IS NULL OR t.parent_id=0 OR t.parent_id=w.warehouse_id)
                   AND (w.dept_id=c.dept_id OR EXISTS (
                       SELECT 1 FROM department_warehouse_catalog binding
                        WHERE binding.warehouse_id=w.warehouse_id AND binding.dept_id=c.dept_id
                          AND binding.product_id=i.product_id AND binding.source_type='manual'
                          AND binding.status=1 AND binding.deleted=0))
                 FOR UPDATE
                """,no,item);
        if (originals.size()!=1) throw new IllegalArgumentException("原拆包、入库或结算记录不匹配");
        var row=originals.get(0);
        new DepartmentRequisitionAccessService(jdbcTemplate,operatorContextProvider).requireDepartment(number(row,"dept_id"));
        if (Objects.equals(actor.dataScope(),OperatorContext.DATA_SCOPE_SELF)
                && (!(row.get("consume_by") instanceof Number owner) || owner.longValue()!=actor.userId()))
            throw new org.springframework.security.access.AccessDeniedException("仅可退回本人登记的记录");
        long from=number(row,"tertiary_warehouse_id"),to=number(row,"warehouse_id");
        InstitutionTransferService.requireInternal(jdbcTemplate,from,to);
        var prior=jdbcTemplate.queryForList("SELECT * FROM tertiary_loose_return WHERE request_key=? FOR UPDATE",key);
        if (!prior.isEmpty()) {
            var saved=prior.get(0);
            if (number(saved,"operator_id")!=actor.userId() || number(saved,"consumption_item_id")!=item
                    || qty.compareTo((BigDecimal)saved.get("quantity"))!=0)
                throw new IllegalArgumentException("同一退回请求不能更改原单或数量");
            return Map.of("flushNo",saved.get("flush_no"),"idempotent",true);
        }
        BigDecimal returned=jdbcTemplate.queryForList("""
                SELECT quantity FROM tertiary_loose_return WHERE consumption_item_id=? FOR UPDATE
                """,BigDecimal.class,item).stream().reduce(BigDecimal.ZERO,BigDecimal::add);
        BigDecimal max=((BigDecimal)row.get("quantity")).min((BigDecimal)row.get("settled_qty"));
        if (returned.add(qty).compareTo(max)>0) throw new IllegalArgumentException("超过原拆包明细可退数量");
        long batch=number(row,"batch_id"),product=number(row,"product_id"),source=number(row,"consumption_id");
        var balances=jdbcTemplate.queryForList("""
                SELECT available_qty FROM inventory_balance WHERE warehouse_id=? AND batch_id=? AND location_id IS NULL FOR UPDATE
                """,BigDecimal.class,from,batch);
        BigDecimal paid=jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(qty),0) FROM loose_settled_delta WHERE warehouse_id=? AND batch_id=? AND location_id IS NULL
                """,BigDecimal.class,from,batch);
        if (balances.size()!=1 || balances.get(0).min(paid).compareTo(qty)<0)
            throw new IllegalArgumentException("三级库已结算散货库存不足");
        String flush=support.nextNo(CONSUMPTION_RED_FLUSH);
        jdbcTemplate.update("""
                INSERT INTO consumption_red_flush(flush_no,source_consumption_no,flush_type,status,remark)
                VALUES (?,?,'tertiary_loose_return','approved',?)
                """,flush,no,"三级退二级，原拆包明细 "+item+"，退回散货 "+qty.toPlainString()+"，保留原结算");
        Long flushId=jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        var out=support.consumeSpecificBatchEvent(from,product,batch,qty,"warehouse_transfer_out","tertiary_loose_return",flushId,"三级库退回拆包散货");
        Long in=support.receiveAvailable(to,product,batch,qty,"warehouse_transfer_in","tertiary_loose_return",flushId,"二级库接收拆包散货");
        var links=List.of(new InventoryEventCommand.TraceLink(number(row,"trace_code_id"),"quota_package",qty));
        support.linkInventoryEventTraceCodes(out.eventId(),links);
        support.linkInventoryEventTraceCodes(in,links);
        jdbcTemplate.update("INSERT INTO loose_settled_issue(event_id,settled_qty,transfer_in_event_id) VALUES (?,?,?)",out.eventId(),qty,in);
        jdbcTemplate.update("""
                INSERT INTO tertiary_loose_return(request_key,operator_id,consumption_item_id,original_item_id,
                    warehouse_id,batch_id,quantity,in_event_id,flush_no) VALUES (?,?,?,?,?,?,?,?,?)
                """,key,actor.userId(),item,number(row,"original_id"),to,batch,qty,in,flush);
        support.writeAudit("operational_closure","tertiary_loose_return",source,no,"拆包散货退回二级库 "+flush);
        return Map.of("flushNo",flush,"idempotent",false);
    }

    private static long number(Map<String,Object> row,String column) {
        return ((Number)row.get(column)).longValue();
    }

    @Transactional
    public Map<String, Object> reverseConsumption(String consumptionNo) {
        return reverseOriginal(consumptionNo);
    }

    @org.springframework.beans.factory.annotation.Value("${SPD_REFUND_TEST_ENABLED:false}")
    private boolean allowRefundTest;

    @org.springframework.beans.factory.annotation.Value("${SPD_INTERNAL_BILLING_ENABLED:false}")
    private boolean allowInternalBilling;

    @Autowired
    private BillingReceiptConflictService billingConflicts;

    @Transactional
    public Map<String,Object> chargeLoose(String no,String patient) {
        var actor=operatorContextProvider.current();
        if (!allowInternalBilling || actor.userId()==null || actor.roles()==null ||
                actor.roles().stream().anyMatch(r->"supplier".equalsIgnoreCase(r)||"ROLE_SUPPLIER".equalsIgnoreCase(r)))
            throw new org.springframework.security.access.AccessDeniedException("院内独立计费不可用");
        if (no==null || no.isBlank() || patient==null || patient.isBlank() || patient.length()>50)
            throw new IllegalArgumentException("请填写原消耗单号和患者号");
        var products=jdbcTemplate.queryForList("""
                SELECT DISTINCT i.product_id FROM department_consumption_item i JOIN department_consumption c USING(consumption_id)
                 WHERE c.consumption_no=?
                """,Long.class,no);
        if(products.size()!=1) throw new IllegalArgumentException("请选择单一耗材的原消耗单");
        new QuotaPackagePricingService(jdbcTemplate).lockProducts(products);
        var doc=jdbcTemplate.queryForMap("SELECT consumption_id,dept_id,consume_by FROM department_consumption WHERE consumption_no=? FOR UPDATE",no);
        new DepartmentRequisitionAccessService(jdbcTemplate,operatorContextProvider).requireDepartment(number(doc,"dept_id"));
        if(Objects.equals(actor.dataScope(),OperatorContext.DATA_SCOPE_SELF)
                && !Objects.equals(actor.userId(),doc.get("consume_by")))
            throw new org.springframework.security.access.AccessDeniedException("只能操作本人消耗单");
        String external="SPD-LV-"+doc.get("consumption_id");
        checkLowReplay(no,external,"SPD_INTERNAL",patient.trim(),null,null);
        var old=jdbcTemplate.queryForList("SELECT patient_no,source_system,status FROM his_charge_detail WHERE external_charge_no=? FOR UPDATE",external);
        if(old.isEmpty()) {
            int count=jdbcTemplate.update("""
                    INSERT INTO his_charge_detail(external_charge_no,source_system,dept_name,patient_no,product_code,product_name,
                                                  quantity,unit_price,amount,charge_time)
                    SELECT ?,'SPD_INTERNAL',s.dept_name,?,p.product_code,p.product_name,SUM(i.quantity),p.retail_price,
                           ROUND(SUM(i.quantity)*p.retail_price,2),NOW()
                      FROM department_consumption c JOIN department_consumption_item i USING(consumption_id)
                      JOIN product p ON p.product_id=i.product_id JOIN sys_dept s ON s.dept_id=c.dept_id
                     WHERE c.consumption_id=? AND c.status='confirmed' AND p.deleted=0 AND p.status=1
                       AND p.is_high_value=0 AND p.is_chargeable=1 AND p.retail_price>0
                     GROUP BY s.dept_name,p.product_code,p.product_name,p.retail_price
                    HAVING ROUND(SUM(i.quantity)*p.retail_price,2)>0
                    """,external,patient.trim(),doc.get("consumption_id"));
            if(count!=1) throw new IllegalArgumentException("请核对原消耗状态、计费属性和零售价");
        } else if(!patient.trim().equals(old.get(0).get("patient_no")) || !"charged".equals(old.get(0).get("status"))
                || !"SPD_INTERNAL".equals(old.get(0).get("source_system"))) {
            throw new IllegalArgumentException("原消耗已计费或已退费");
        }
        postLoose(new com.hospital.spd.supplychain.LowValueRefundRequest(external,no,null,null),"bind");
        return jdbcTemplate.queryForMap("SELECT external_charge_no AS chargeNo,amount FROM his_charge_detail WHERE external_charge_no=?",external);
    }

    // The original consumption is the identity. Never compare an old receipt to today's catalog price.
    private void checkLowReplay(String no,String incomingNo,String source,String patient,
                                BigDecimal incomingQuantity,BigDecimal incomingAmount) {
        var rows=jdbcTemplate.queryForList("""
                SELECT h.charge_detail_id,h.external_charge_no,h.patient_no,h.source_system,
                       h.quantity,h.amount,h.unit_price,h.status,i.quantity AS used_qty
                  FROM department_consumption c JOIN department_consumption_item i USING(consumption_id)
                  JOIN low_value_binding_line l ON l.consumption_item_id=i.item_id
                  JOIN his_charge_detail h ON h.charge_detail_id=l.charge_detail_id
                 WHERE c.consumption_no=? ORDER BY h.charge_detail_id,i.item_id FOR UPDATE
                """,no);
        if(rows.isEmpty()) return;
        var original=rows.get(0);
        long charge=number(original,"charge_detail_id");
        if(rows.stream().anyMatch(r->number(r,"charge_detail_id")!=charge))
            throw new IllegalArgumentException("原消耗存在多笔收费绑定，请先核对");
        if(!"charged".equals(original.get("status"))) throw new IllegalArgumentException("原消耗已退费，不能重新计费");
        var kinds=new java.util.TreeSet<String>();
        if(!source.equals(original.get("source_system"))) kinds.add("sourceSystem");
        if(!incomingNo.equals(original.get("external_charge_no"))) kinds.add("externalChargeNo");
        if(!patient.equals(original.get("patient_no"))) kinds.add("patientNo");
        BigDecimal quantity=rows.stream().map(r->(BigDecimal)r.get("used_qty")).reduce(BigDecimal.ZERO,BigDecimal::add);
        if(quantity.compareTo((BigDecimal)original.get("quantity"))!=0 ||
                incomingQuantity!=null && quantity.compareTo(incomingQuantity)!=0) kinds.add("quantity");
        if(incomingAmount!=null && incomingAmount.compareTo((BigDecimal)original.get("amount"))!=0) kinds.add("amount");
        if("SPD_INTERNAL".equals(original.get("source_system")) &&
                quantity.multiply((BigDecimal)original.get("unit_price")).setScale(2,java.math.RoundingMode.HALF_UP)
                        .compareTo((BigDecimal)original.get("amount"))!=0) kinds.add("amount");
        if(!kinds.isEmpty()) {
            billingConflicts.recordLow(charge,kinds);
            throw new IllegalArgumentException("原消耗已计费，重复提交存在差异，请核对原收费明细");
        }
    }

    @Transactional
    public Map<String,Object> lowValueRefund(com.hospital.spd.supplychain.LowValueRefundRequest request,String action) {
        if (!allowRefundTest) throw new org.springframework.security.access.AccessDeniedException("退费测试未启用");
        return postLoose(request,action);
    }

    private Map<String,Object> postLoose(com.hospital.spd.supplychain.LowValueRefundRequest request,String action) {
        String external=request.externalChargeNo(), no=request.consumptionNo();
        if (external==null || external.isBlank() || no==null || no.isBlank()
                || !List.of("check","bind","refund").contains(action)) throw new IllegalArgumentException("请核对收费明细号和消耗单号");
        var actor=operatorContextProvider.current();
        if (actor.userId()==null) throw new org.springframework.security.access.AccessDeniedException("请先登录");
        var products=jdbcTemplate.queryForList("""
                SELECT i.product_id FROM department_consumption_item i JOIN department_consumption c USING(consumption_id)
                WHERE c.consumption_no=?
                """,Long.class,no);
        if(products.isEmpty()) throw new IllegalArgumentException("未找到原消耗明细");
        new QuotaPackagePricingService(jdbcTemplate).lockProducts(products);
        var rows=jdbcTemplate.queryForList("""
                SELECT h.charge_detail_id,h.status his_status,h.source_system,h.external_charge_no,h.patient_no,
                       h.amount AS charge_amount,c.status,c.consume_by,c.dept_id,i.item_id,
                       w.warehouse_name warehouseName,b.system_batch_no batchNo,i.quantity,p.product_name productName,
                       h.quantity charge_qty,i.product_id,i.batch_id,c.warehouse_id,i.inventory_issue_event_id,e.location_id
                  FROM department_consumption c JOIN department_consumption_item i USING(consumption_id)
                  JOIN product p ON p.product_id=i.product_id AND p.is_high_value=0 AND p.is_chargeable=1
                  JOIN inventory_batch b ON b.batch_id=i.batch_id AND b.product_id=i.product_id
                  JOIN warehouse w ON w.warehouse_id=c.warehouse_id AND w.dept_id=c.dept_id AND w.deleted=0 AND w.status=1
                  JOIN sys_dept sd ON sd.dept_id=c.dept_id AND sd.deleted=0
                  JOIN his_charge_detail h ON h.dept_name=sd.dept_name AND h.product_code=p.product_code
                       AND (h.source_system='HIS' OR (h.source_system='SPD_INTERNAL' AND h.external_charge_no=CONCAT('SPD-LV-',c.consumption_id)))
                       AND h.external_charge_no=?
                  JOIN inventory_event e ON e.event_id=i.inventory_issue_event_id AND e.source_biz_type='department_consumption'
                       AND e.source_biz_id=c.consumption_id AND e.event_type='department_consumption_out'
                       AND e.qty_change=-i.quantity AND e.warehouse_id=w.warehouse_id AND e.batch_id=i.batch_id AND e.product_id=p.product_id
                 WHERE c.consumption_no=? AND c.related_biz_type='inventory' AND i.tertiary_warehouse_id IS NULL
                   AND i.tertiary_in_event_id IS NULL
                   AND i.trace_code_id IS NULL AND i.quantity>0
                   AND (SELECT COUNT(*) FROM sys_dept u WHERE u.deleted=0 AND u.dept_name=h.dept_name)=1
                   AND COALESCE(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(c.patient_info,'$.patientNo')),''),h.patient_no)=h.patient_no
                 ORDER BY i.item_id FOR UPDATE
                """,external,no);
        if(rows.size()!=products.size()) throw new IllegalArgumentException("收费与原消耗不匹配，请核对科室、耗材、数量及原批次");
        var row=rows.get(0);
        new DepartmentRequisitionAccessService(jdbcTemplate,operatorContextProvider).requireDepartment(number(row,"dept_id"));
        if(Objects.equals(actor.dataScope(),OperatorContext.DATA_SCOPE_SELF)
                && !Objects.equals(actor.userId(),row.get("consume_by")))
            throw new org.springframework.security.access.AccessDeniedException("只能操作本人消耗单");
        if ("bind".equals(action)) {
            checkLowReplay(no,(String)row.get("external_charge_no"),(String)row.get("source_system"),
                    (String)row.get("patient_no"),(BigDecimal)row.get("charge_qty"),(BigDecimal)row.get("charge_amount"));
        }
        if(rows.stream().map(r->(BigDecimal)r.get("quantity")).reduce(BigDecimal.ZERO,BigDecimal::add)
                .compareTo((BigDecimal)row.get("charge_qty"))!=0)
            throw new IllegalArgumentException("收费与原消耗不匹配，请核对科室、耗材、数量及原批次");
        return new LowValueRefundPosting(jdbcTemplate,support).process(rows,action,request,actor.userId());
    }

    private Map<String,Object> reverseOriginal(String consumptionNo) {
        if (consumptionNo == null || consumptionNo.isBlank()) {
            throw new IllegalArgumentException("请选择要反消耗的原消耗单");
        }
        List<Long> products = jdbcTemplate.queryForList("""
                SELECT DISTINCT item.product_id FROM department_consumption_item item
                  JOIN department_consumption consumption ON consumption.consumption_id = item.consumption_id
                 WHERE consumption.consumption_no = ?
                """, Long.class, consumptionNo);
        new QuotaPackagePricingService(jdbcTemplate).lockProducts(products);
        Map<String, Object> consumption;
        try {
            consumption = jdbcTemplate.queryForMap("""
                SELECT consumption_id AS consumptionId, dept_id AS deptId, consume_by AS consumeBy,
                       (SELECT w.dept_id FROM warehouse w WHERE w.warehouse_id = department_consumption.warehouse_id
                          AND w.deleted = 0 AND w.status = 1 FOR SHARE) AS warehouseDeptId,
                       warehouse_id AS warehouseId, status,
                       (SELECT COUNT(*) FROM low_value_his_binding l JOIN department_consumption_item i
                         ON i.item_id=l.consumption_item_id WHERE i.consumption_id=department_consumption.consumption_id) AS bindings,
                       related_biz_type AS relatedBizType, related_biz_id AS relatedBizId
                  FROM department_consumption
                 WHERE consumption_no = ?
                 FOR UPDATE
                """, consumptionNo);
        } catch (EmptyResultDataAccessException e) {
            throw new IllegalArgumentException("原消耗单不存在，请刷新后重新选择");
        }
        if (consumption.get("bindings") instanceof Number count && count.longValue()>0)
            throw new IllegalArgumentException("已绑定收费，请通过原收费明细退费");
        Long documentDeptId = consumption.get("deptId") instanceof Number n ? n.longValue() : null;
        Long warehouseDeptId = consumption.get("warehouseDeptId") instanceof Number n ? n.longValue() : null;
        if (documentDeptId == null || !Objects.equals(documentDeptId, warehouseDeptId)) {
            throw new IllegalArgumentException("消耗单科室与当前库房归属不一致，请先核对原单和库房，不能直接反消耗");
        }
        new DepartmentRequisitionAccessService(jdbcTemplate, operatorContextProvider).requireDepartment(documentDeptId);
        if (operatorContextProvider.current().dataScope() != null
                && operatorContextProvider.current().dataScope() == OperatorContext.DATA_SCOPE_SELF
                && (!(consumption.get("consumeBy") instanceof Number owner)
                    || !Objects.equals(owner.longValue(), operatorContextProvider.current().userId()))) {
            throw new org.springframework.security.access.AccessDeniedException("只能反消耗本人登记的记录");
        }
        if (!"confirmed".equals(String.valueOf(consumption.get("status")))) {
            throw new IllegalArgumentException("只有已确认且尚未反消耗的记录才能反消耗");
        }
        Long consumptionId = ((Number) consumption.get("consumptionId")).longValue();
        Long warehouseId = ((Number) consumption.get("warehouseId")).longValue();
        if ("quota_package_label".equals(consumption.get("relatedBizType")) && !jdbcTemplate.queryForList("""
                SELECT r.return_id FROM tertiary_loose_return r JOIN department_consumption_item i
                    ON i.item_id=r.consumption_item_id WHERE i.consumption_id=? FOR UPDATE
                """,Long.class,consumptionId).isEmpty())
            throw new IllegalArgumentException("拆包散货已有退回记录，不能恢复原包码");
        // Lock all related bills before inspecting status; a concurrent confirmation must serialize here.
        List<Map<String, Object>> settlements = jdbcTemplate.queryForList("""
                SELECT sb.settlement_id AS settlementId, sb.settlement_no AS settlementNo, sb.status
                  FROM settlement_bill sb
                 WHERE EXISTS (
                     SELECT 1 FROM settlement_bill_item sbi
                     JOIN department_consumption_item dci ON dci.item_id = sbi.source_biz_id
                     WHERE sbi.settlement_id = sb.settlement_id
                       AND sbi.source_biz_type = 'department_consumption_item'
                       AND dci.consumption_id = ?
                 )
                 ORDER BY sb.settlement_id
                 FOR UPDATE
                """, consumptionId);
        if (settlements.stream().anyMatch(row -> !"pending_confirm".equals(row.get("status")))) {
            throw new IllegalArgumentException("该消耗已确认结算，不能直接反消耗。请联系财务核对原结算单并处理");
        }
        for (Map<String, Object> bill : settlements) {
            List<Long> invoices = jdbcTemplate.queryForList("SELECT i.invoice_id FROM supplier_invoice i LEFT JOIN invoice_settlement_allocation a ON a.invoice_id=i.invoice_id WHERE COALESCE(a.settlement_id,i.settlement_id) = ? FOR UPDATE", Long.class, bill.get("settlementId"));
            if (!invoices.isEmpty()) throw new IllegalArgumentException("该消耗结算单已关联发票，不能直接反消耗。请联系财务核对关联发票和结算单并处理");
            List<String> approvals = jdbcTemplate.queryForList(
                    "SELECT document_key FROM business_approval_run WHERE document_key = ? FOR UPDATE",
                    String.class, "settlement-reconciliation:settlement-confirm:" + bill.get("settlementNo"));
            if (!approvals.isEmpty()) throw new IllegalArgumentException("该消耗的结算单已开始审批，不能直接反消耗");
        }
        String reverseNo = support.nextNo(CONSUMPTION_RED_FLUSH);
        jdbcTemplate.update("""
                INSERT INTO consumption_red_flush (flush_no, source_consumption_no, flush_type, status, remark)
                VALUES (?, ?, 'reverse_consumption', 'approved', 'reverse consumption red flush')
                """, reverseNo, consumptionNo);
        jdbcTemplate.update("""
                UPDATE consumption_red_flush
                   SET affected_settlements = (
                       SELECT COALESCE(JSON_ARRAYAGG(JSON_OBJECT(
                               'settlementNo', impacted.settlement_no, 'removedAmount', impacted.removed_amount,
                               'lines', JSON_EXTRACT(impacted.original_lines, '$')
                           )), JSON_ARRAY())
                         FROM (
                               SELECT sb.settlement_no, SUM(sbi.amount) AS removed_amount,
                                      JSON_ARRAYAGG(JSON_OBJECT(
                                          'settlementId', sb.settlement_id, 'itemId', sbi.item_id,
                                          'consumptionItemId', dci.item_id, 'supplierId', sb.supplier_id,
                                          'supplierName', vendor.supplier_name, 'productId', sbi.product_id,
                                          'batchId', sbi.batch_id, 'batchNo', batch.system_batch_no,
                                          'traceCodeId', COALESCE(sbi.trace_code_id,dci.trace_code_id,label.trace_code_id),
                                          'labelId', label.label_id, 'labelNo', label.label_no,
                                          'quantity', sbi.quantity, 'unitPrice', sbi.unit_price,
                                          'amount', sbi.amount,
                                          'rounding', sbi.amount-ROUND(sbi.quantity*sbi.unit_price,2)
                                      )) AS original_lines
                                 FROM settlement_bill sb
                                 JOIN settlement_bill_item sbi ON sbi.settlement_id = sb.settlement_id
                                 JOIN department_consumption_item dci ON dci.item_id = sbi.source_biz_id
                                 JOIN department_consumption doc ON doc.consumption_id=dci.consumption_id
                                 LEFT JOIN supplier vendor ON vendor.supplier_id=sb.supplier_id
                                 LEFT JOIN inventory_batch batch ON batch.batch_id=sbi.batch_id
                                 LEFT JOIN quota_package_label label ON doc.related_biz_type='quota_package_label'
                                      AND doc.related_biz_id=label.label_id
                                WHERE dci.consumption_id = ? AND sbi.source_biz_type = 'department_consumption_item'
                                  AND sb.status = 'pending_confirm'
                                GROUP BY sb.settlement_no
                         ) impacted
                   )
                 WHERE flush_no = ?
                """, consumptionId, reverseNo);
        if ("quota_package_label".equals(String.valueOf(consumption.get("relatedBizType")))
                && consumption.get("relatedBizId") instanceof Number labelId) {
            quotaPackageTraceFlowService.reverseConsumption(labelId.longValue(), consumptionNo);
        }
        removePendingSettlementItems(consumptionId, settlements);
        if ("quota_package_label".equals(String.valueOf(consumption.get("relatedBizType")))
                && consumption.get("relatedBizId") instanceof Number labelId) {
            new QuotaPackagePricingService(jdbcTemplate).refreshAfterConsumptionReversal(labelId.longValue())
                    .ifPresent(refresh -> support.writeAudit("quota_package", "refresh_reversed_package_price",
                            labelId.longValue(), consumptionNo, "反消耗撤销待结算后刷新包价：目录版本 " + refresh.priceVersion()
                                    + "，原包金额 " + refresh.oldAmount() + "，新包金额 " + refresh.newAmount()
                                    + "，差额 " + refresh.differenceAmount()));
        }
        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT product_id AS productId, batch_id AS batchId, quantity, trace_code_id AS traceCodeId,
                       requisition_type AS requisitionType, tertiary_warehouse_id AS tertiaryId,
                       tertiary_in_event_id AS tertiaryEventId
                  FROM department_consumption_item
                 WHERE consumption_id = ?
                """, consumptionId);
        Long packageTraceId = null;
        boolean quotaPackage = "quota_package_label".equals(consumption.get("relatedBizType"));
        boolean manualHighValue = MANUAL_HIGH_VALUE.equals(consumption.get("relatedBizType"));
        if (quotaPackage && consumption.get("relatedBizId") instanceof Number labelId
                && items.stream().anyMatch(item -> item.get("traceCodeId") == null)) {
            packageTraceId = jdbcTemplate.queryForObject(
                    "SELECT trace_code_id FROM quota_package_label WHERE label_id = ?", Long.class, labelId.longValue());
        }
        if (items.isEmpty()) throw new IllegalArgumentException("原消耗单缺少明细，不能反消耗");
        for (Map<String, Object> item : items) {
            BigDecimal quantity = (BigDecimal) item.get("quantity");
            long productId = ((Number) item.get("productId")).longValue();
            long batchId = ((Number) item.get("batchId")).longValue();
            boolean transfer = "high_value_tertiary_transfer".equals(consumption.get("relatedBizType"));
            if (item.get("tertiaryId") instanceof Number target) {
                long tertiaryId = target.longValue();
                if (warehouseId == tertiaryId || jdbcTemplate.queryForList("""
                        SELECT warehouse_id FROM warehouse WHERE warehouse_id = ? AND dept_id = ?
                           AND deleted = 0 AND status = 1
                           AND (warehouse_type = 'tertiary' OR warehouse_type LIKE '%三级%') FOR UPDATE
                        """, Long.class, tertiaryId, documentDeptId).size() != 1) {
                    throw new IllegalArgumentException("三级库归属或状态已变化，不能反消耗");
                }
                if (transfer) {
                    if (!(item.get("traceCodeId") instanceof Number trace) || quantity.compareTo(BigDecimal.ONE) != 0)
                        throw new IllegalArgumentException("三级库领用缺少单件追溯信息，不能撤回");
                    highValueTraceFlowService.reverseTertiaryTransfer(trace.longValue(), productId, batchId,
                            tertiaryId, warehouseId, consumptionNo);
                }
                if (!(item.get("tertiaryEventId") instanceof Number original)
                        || jdbcTemplate.queryForList("""
                            SELECT event_id FROM inventory_event WHERE event_id = ? AND warehouse_id = ?
                               AND product_id = ? AND batch_id = ? AND qty_change = ?
                               AND source_biz_type = 'department_consumption' AND source_biz_id = ?
                               AND event_type = 'tertiary_in' FOR SHARE
                            """, Long.class, original.longValue(), tertiaryId, productId, batchId, quantity, consumptionId).size() != 1) {
                    throw new IllegalArgumentException("三级库入库事件与原消耗不符，不能直接回补");
                }
                var out = support.consumeSpecificBatchEvent(tertiaryId, productId, batchId, quantity,
                        "warehouse_transfer_out", "department_consumption", consumptionId, "反消耗撤回三级库入库");
                if (item.get("traceCodeId") instanceof Number trace) {
                    support.linkInventoryEventTraceCodes(out.eventId(), List.of(new InventoryEventCommand.TraceLink(
                            trace.longValue(), transfer ? "high_value_unit" : "quota_package", quantity)));
                }
            } else if (transfer || item.get("tertiaryEventId") != null) {
                throw new IllegalArgumentException("缺少原三级库，不能直接回补");
            }
            String requisitionType = quotaPackage || manualHighValue ? null : (String) item.get("requisitionType");
            Long eventId = requisitionType == null
                    ? support.receiveAvailable(warehouseId, productId, batchId, quantity,
                            "department_consumption_reverse_in", "department_consumption", consumptionId,
                            "department consumption reversed")
                    : support.restoreConsumedInventory(warehouseId, productId, batchId, quantity, consumptionId, requisitionType);
            Long traceId = item.get("traceCodeId") instanceof Number id ? Long.valueOf(id.longValue()) : packageTraceId;
            if (manualHighValue) {
                if (traceId == null) throw new IllegalArgumentException("高值消耗明细缺少唯一码，不能反消耗");
                highValueTraceFlowService.restoreSignedConsumption(traceId,
                        ((Number) item.get("productId")).longValue(), warehouseId, consumptionNo);
            }
            if ((quotaPackage || manualHighValue || transfer) && traceId != null) {
                support.linkInventoryEventTraceCodes(eventId,
                        List.of(new InventoryEventCommand.TraceLink(traceId, manualHighValue || transfer ? "high_value_unit" : "quota_package", quantity)));
            }
        }
        int updated = jdbcTemplate.update("UPDATE department_consumption SET status = 'reversed' WHERE consumption_no = ? AND status = 'confirmed'", consumptionNo);
        if (updated != 1) {
            throw new IllegalArgumentException("消耗记录已被处理，请刷新后重试");
        }
        support.writeAudit("operational_closure", "reverse_consumption", consumptionId, consumptionNo, "reverse consumption red flush");
        return Map.of("flushNo", reverseNo, "status", "approved");
    }

    /**
     * A reversed consumption is no longer payable. Remove only its items from unconfirmed bills,
     * then recalculate shared bills and discard a bill only when it has become empty.
     */
    private void removePendingSettlementItems(Long consumptionId, List<Map<String, Object>> lockedSettlements) {
        List<Map<String, Object>> settlements = lockedSettlements.stream()
                .filter(row -> "pending_confirm".equals(row.get("status"))).toList();
        if (settlements.isEmpty()) {
            return;
        }
        jdbcTemplate.update("""
                DELETE sbi FROM settlement_bill_item sbi
                  JOIN department_consumption_item dci ON dci.item_id = sbi.source_biz_id
                  JOIN settlement_bill sb ON sb.settlement_id = sbi.settlement_id
                 WHERE sbi.source_biz_type = 'department_consumption_item'
                   AND dci.consumption_id = ?
                   AND sb.status = 'pending_confirm'
                """, consumptionId);
        for (Map<String, Object> settlement : settlements) {
            Long settlementId = ((Number) settlement.get("settlementId")).longValue();
            jdbcTemplate.update("""
                    UPDATE settlement_bill sb
                       SET total_amount = COALESCE((
                           SELECT SUM(sbi.amount) FROM settlement_bill_item sbi
                            WHERE sbi.settlement_id = sb.settlement_id
                       ), 0)
                     WHERE sb.settlement_id = ? AND sb.status = 'pending_confirm'
                    """, settlementId);
            if (phase3Outbox != null) phase3Outbox.captureSettlementAfterReversal(settlementId);
            jdbcTemplate.update("""
                    DELETE FROM settlement_bill
                     WHERE settlement_id = ? AND status = 'pending_confirm'
                       AND NOT EXISTS (
                           SELECT 1 FROM settlement_bill_item sbi
                            WHERE sbi.settlement_id = settlement_bill.settlement_id
                       )
                    """, settlementId);
        }
    }

    /**
     * 科室消耗按定数包码、UDI 或唯一码定位商品，返回商品信息与来源码信息。
     */
    public Map<String, Object> resolveConsumptionProduct(String queryCode) {
        if (queryCode == null || queryCode.isBlank()) {
            throw new IllegalArgumentException("请输入定数包码、UDI 或唯一码");
        }
        String code = queryCode.trim();

        List<Map<String, Object>> labels = jdbcTemplate.queryForList("""
                SELECT qpl.label_no AS labelNo, qpl.status AS labelStatus, qpl.trace_code_id AS traceCodeId,
                       qpl.package_quantity AS packageQuantity,
                       p.product_code AS productCode, p.product_name AS productName,
                       p.spec_model AS specModel, p.unit,
                       w.warehouse_name AS warehouseName, w.dept_id AS deptId
                  FROM quota_package_label qpl
                  LEFT JOIN udi_trace_code tc ON tc.trace_code_id = qpl.trace_code_id
                  JOIN product p ON p.product_id = qpl.product_id AND p.deleted = 0 AND p.status = 1
                  LEFT JOIN warehouse w ON w.warehouse_id = qpl.warehouse_id
                 WHERE qpl.label_no = ? OR tc.udi_code = ? OR tc.unique_code = ?
                 LIMIT 1
                """, code, code, code);
        if (!labels.isEmpty()) {
            Map<String, Object> row = labels.get(0);
            requireResolvedDepartment(row);
            row.put("sourceType", "package");
            row.put("sourceCode", code);
            return row;
        }

        List<Map<String, Object>> traces = jdbcTemplate.queryForList("""
                SELECT utc.udi_code AS udiCode, utc.unique_code AS uniqueCode,
                       utc.product_code AS productCode, utc.product_name AS productName,
                       utc.spec_model AS specModel, p.unit, p.is_high_value AS highValue,
                       COALESCE(w.warehouse_name, utc.current_location) AS warehouseName,
                       w.warehouse_id AS warehouseId, w.dept_id AS deptId
                  FROM udi_trace_code utc
                  LEFT JOIN inventory_batch_trace_code bt ON bt.trace_code_id = utc.trace_code_id
                  LEFT JOIN warehouse w ON w.warehouse_id = bt.current_warehouse_id
                  LEFT JOIN product p ON p.product_code = utc.product_code AND p.deleted = 0 AND p.status = 1
                 WHERE utc.udi_code = ? OR utc.unique_code = ?
                 LIMIT 1
                """, code, code);
        if (!traces.isEmpty()) {
            Map<String, Object> row = traces.get(0);
            requireResolvedDepartment(row);
            row.put("sourceType", "udi");
            row.put("sourceCode", code);
            return row;
        }

        throw new IllegalArgumentException("未找到该定数包码/UDI/唯一码对应的商品");
    }

    private void requireResolvedDepartment(Map<String, Object> row) {
        if (operatorContextProvider.current().canViewAllData()) return;
        if (!(row.get("deptId") instanceof Number dept)) throw new org.springframework.security.access.AccessDeniedException("追溯码不属于可访问的科室库房");
        new DepartmentRequisitionAccessService(jdbcTemplate, operatorContextProvider).requireDepartment(dept.longValue());
    }

    private Map<String, Object> findProduct(String productCode) {
        return jdbcTemplate.queryForMap("""
                SELECT product_id AS productId, product_code AS productCode, product_name AS productName,
                       unit, purchase_price AS purchasePrice, is_high_value AS highValue
                  FROM product WHERE product_code = ? AND deleted = 0 AND status = 1 FOR UPDATE
                """, productCode);
    }

    private Map<String, Object> resolveDestination(Map<String, Object> body, String deptName, String warehouseName) {
        StringBuilder sql = new StringBuilder("""
                SELECT w.warehouse_id AS warehouseId, d.dept_id AS deptId, w.warehouse_type AS warehouseType
                  FROM warehouse w
                  JOIN sys_dept d ON d.dept_id = w.dept_id
                 WHERE d.deleted = 0 AND d.status = 1 AND w.deleted = 0 AND w.status = 1
                """);
        List<Object> args = new java.util.ArrayList<>();
        sql.append(" AND d.dept_name = ? AND w.warehouse_name = ?");
        args.add(deptName); args.add(warehouseName);
        if (body.get("warehouseId") instanceof Number id) { sql.append(" AND w.warehouse_id = ?"); args.add(id.longValue()); }
        if (body.get("deptCode") instanceof String code && !code.isBlank()) { sql.append(" AND d.dept_code = ?"); args.add(code.trim()); }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql + " FOR SHARE", args.toArray());
        if (rows.size() != 1) throw new IllegalArgumentException("科室库房不存在、已停用或名称不唯一，请使用科室编码和库房ID选择");
        return rows.get(0);
    }

    private Long resolveTertiaryWarehouse(Long deptId, Long warehouseId, String currentType, Object requested) {
        if (currentType != null && (currentType.contains("三级") || currentType.equalsIgnoreCase("tertiary"))) {
            return null;
        }
        List<Long> ids = jdbcTemplate.queryForList("""
                SELECT warehouse_id FROM warehouse
                 WHERE dept_id = ? AND deleted = 0 AND status = 1
                   AND (warehouse_type = 'tertiary' OR warehouse_type LIKE '%三级%')
                 ORDER BY warehouse_id
                """, Long.class, deptId);
        if (requested instanceof Number number) {
            long requestedId = number.longValue();
            if (!ids.contains(requestedId)) {
                throw new IllegalArgumentException("指定的三级库不属于当前科室或未启用");
            }
            return requestedId;
        }
        if (ids.isEmpty()) return null;
        if (ids.size() > 1) {
            throw new IllegalArgumentException("当前科室存在多个三级库，请指定 tertiaryWarehouseId");
        }
        return ids.get(0);
    }

    private Map<String, Object> transferHighValueToTertiary(Long consumptionId, String consumptionNo,
                                                            Long warehouseId, Long tertiaryWarehouseId,
                                                            Long productId,
                                                            List<HighValueTraceFlowService.TraceUnit> units,
                                                            String deptName, String patientNo,
                                                            String patientNameMasked) {
        for (HighValueTraceFlowService.TraceUnit unit : units) {
            var issue = support.consumeSpecificBatchEvent(warehouseId, productId, unit.batchId(), BigDecimal.ONE,
                    "warehouse_transfer_out", "department_consumption", consumptionId, "高值领用转出二级库");
            Long received = support.receiveAvailable(tertiaryWarehouseId, productId, unit.batchId(), BigDecimal.ONE,
                    "tertiary_in", "department_consumption", consumptionId, "高值领用转入三级库");
            var links = List.of(new InventoryEventCommand.TraceLink(unit.traceCodeId(), "high_value_unit", BigDecimal.ONE));
            support.linkInventoryEventTraceCodes(issue.eventId(), links);
            support.linkInventoryEventTraceCodes(received, links);
            jdbcTemplate.update("""
                    INSERT INTO department_consumption_item (
                      consumption_id, product_id, batch_id, trace_code_id, quantity, unit_price, amount,
                      inventory_issue_event_id, tertiary_warehouse_id, tertiary_in_event_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, consumptionId, productId, unit.batchId(), unit.traceCodeId(), BigDecimal.ONE,
                    issue.deduction().unitPrice(), BigDecimal.ZERO, issue.eventId(), tertiaryWarehouseId, received);
            highValueTraceFlowService.markTertiaryTransfer(unit.traceCodeId(), productId, warehouseId,
                    tertiaryWarehouseId, deptName, consumptionNo, patientNo, patientNameMasked);
        }
        return Map.of("consumptionNo", consumptionNo, "status", "tertiary_transfer",
                "tertiaryWarehouseId", tertiaryWarehouseId, "settlementEligible", false);
    }

    private static String requireText(Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return String.valueOf(value).trim();
    }

    private static BigDecimal requirePositive(Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        BigDecimal quantity = new BigDecimal(String.valueOf(value));
        if (quantity.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException(key + " must be greater than zero");
        }
        return com.hospital.spd.common.QuantityRules.positive(quantity, "数量");
    }
}
