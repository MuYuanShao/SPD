package com.hospital.spd.supplychain.service;
import com.hospital.spd.specialty.service.HighValueTraceFlowService;

import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.service.InventoryEventCommand;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.hospital.spd.common.service.DocumentKind.HIGH_VALUE_CHARGE;

/**
 * Owns high-value consumable charging inside Operational Closure.
 */
@Service
public class OperationalHighValueModule {

    private static final String BILLING_EVENT_NAME = "\u624b\u9ebb\u8ba1\u8d39\u56de\u4f20";
    private static final String BILLING_EVENT_REMARK =
            "\u624b\u9ebb/\u624b\u672f\u7cfb\u7edf\u56de\u4f20\u60a3\u8005\u4e0e\u8017\u6750\u8ba1\u8d39\u6570\u636e\uff0cSPD \u636e\u6b64\u6263\u51cf\u5e93\u5b58\u5e76\u8bb0\u5f55\u8ffd\u6eaf";

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final HighValueTraceFlowService traceFlowService;
    private final SettlementPointService settlementPointService;
    @Autowired private SurgeryService surgery;

    public OperationalHighValueModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support, new HighValueTraceFlowService(jdbcTemplate, support, OperatorContext::system),
                new SettlementPointService(jdbcTemplate, support));
    }

    public OperationalHighValueModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                                      HighValueTraceFlowService traceFlowService) {
        this(jdbcTemplate, support, traceFlowService, new SettlementPointService(jdbcTemplate, support));
    }
    @Autowired
    public OperationalHighValueModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                                      HighValueTraceFlowService traceFlowService,
                                      SettlementPointService settlementPointService) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.traceFlowService = traceFlowService;
        this.settlementPointService = settlementPointService;
    }

    public Map<String, Object> highValueCharge(Map<String, Object> body) {
        Map<String, Object> product = findProduct(requiredText(body, "productCode"));
        BigDecimal quantity = requiredPositive(body, "quantity");
        BigDecimal amount = quantity.multiply((BigDecimal) product.get("purchasePrice")).setScale(2,java.math.RoundingMode.HALF_UP);
        String chargeNo = support.nextNo(HIGH_VALUE_CHARGE);
        jdbcTemplate.update("""
                INSERT INTO high_value_charge (
                  charge_no, dept_name, patient_no, product_code, product_name, quantity, amount, status
                ) VALUES (?, ?, ?, ?, ?, ?, ?, 'charge_ready')
                """, chargeNo, requiredText(body, "deptName"), requiredText(body, "patientNo"),
                product.get("productCode"), product.get("productName"), quantity, amount);
        return Map.of("chargeNo", chargeNo, "amount", amount);
    }

    @Transactional
    public Map<String, Object> bindPatient(Map<String, Object> body) {
        return traceFlowService.bindPatient(body);
    }

    /**
     * Only historical bound_deducted / bound_settled units have already posted stock and payable.
     * New bindings and direct billing deduct exactly once on the first valid receipt.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> receiveBillingCallback(Map<String, Object> body) {
        String externalChargeNo = text(body, "externalChargeNo", text(body, "eventId", ""));
        if (externalChargeNo.isBlank()) {
            throw new IllegalArgumentException("externalChargeNo or eventId is required");
        }

        List<Map<String, Object>> existing = findExistingCharge(text(body, "sourceSystem", "AIMS"), externalChargeNo);
        if (!existing.isEmpty()) {
            return idempotentResult(existing.get(0), body);
        }

        SurgeryService.BillingUnit pending = surgery == null ? null : surgery.prepareBilling(body);
        Map<String, Object> initialTrace = findTrace(body);
        String productCode = text(body, "productCode", text(initialTrace, "productCode", ""));
        if (productCode.isBlank()) throw new IllegalArgumentException("productCode is required");
        if (!initialTrace.isEmpty() && !productCode.equals(String.valueOf(initialTrace.get("productCode")))) {
            throw new IllegalArgumentException("商品编码与高值耗材追溯记录不一致");
        }
        Map<String, Object> product = pending == null ? findProduct(productCode) : pending.product();
        // Product -> trace is the shared lock order. Re-read after waiting; the discovery read can be stale.
        List<Map<String, Object>> concurrentCharge = findExistingCharge(text(body, "sourceSystem", "AIMS"), externalChargeNo);
        if (!concurrentCharge.isEmpty()) {
            if (pending != null) throw new IllegalArgumentException("计费单已处理，请核对跟台码");
            return idempotentResult(concurrentCharge.get(0), body);
        }
        Map<String, Object> trace = findTrace(body, true);
        if (pending!=null && (trace.isEmpty() || pending.trace()!=((Number)trace.get("traceCodeId")).longValue()))
            throw new IllegalArgumentException("计费唯一码与跟台明细不一致");
        BigDecimal quantity = requiredPositive(body, "quantity");
        if (trace.isEmpty() || quantity.compareTo(BigDecimal.ONE) != 0) {
            throw new IllegalArgumentException("高值耗材计费回传必须提供一个唯一码，且数量必须为 1");
        }
        BigDecimal requestedAmount = decimal(body, "amount", quantity.multiply((BigDecimal) product.get("purchasePrice")));
        if (requestedAmount.signum() < 0) throw new IllegalArgumentException("计费金额不能为负数");
        BigDecimal amount = billingMoney(requestedAmount);
        String deptName = text(body, "deptName", text(trace, "currentDepartment", ""));
        String patientNo = text(body, "patientNo", text(trace, "patientNo", ""));
        if (deptName.isBlank()) throw new IllegalArgumentException("deptName is required");
        if (patientNo.isBlank()) throw new IllegalArgumentException("patientNo is required");
        String patientNameMasked = text(body, "patientNameMasked", text(trace, "patientNameMasked", ""));
        String roomName = text(body, "roomName", text(trace, "currentLocation", ""));
        String operationNo = text(body, "operationNo", "");
        String udiCode = text(body, "udiCode", text(trace, "udiCode", ""));
        String uniqueCode = text(body, "uniqueCode", text(trace, "uniqueCode", ""));
        Long productId = ((Number) product.get("productId")).longValue();
        boolean bound = List.of("bound_deducted","bound_settled").contains(String.valueOf(trace.get("lifecycleStatus")));
        Object posted = trace.get("bindingPosted");
        boolean bindingPosted = Boolean.TRUE.equals(posted) || (posted instanceof Number n && n.intValue()==1);
        if (bound != bindingPosted)
            throw new IllegalArgumentException("绑定扣库记录与实例状态不符，请核查");
        String previousPatient = text(trace,"patientNo","");
        if (!previousPatient.isBlank() && !patientNo.equals(previousPatient))
            throw new IllegalArgumentException("计费患者与唯一码绑定患者不一致");
        if ((bound || "patient_bound".equals(trace.get("lifecycleStatus")))
                && !text(trace,"currentDepartment","").isBlank()
                && !deptName.equals(text(trace,"currentDepartment","")))
            throw new IllegalArgumentException("计费科室与绑定科室不一致");
        Long warehouseId = resolveWarehouseId(body, trace, productId, quantity);

        String chargeNo = support.nextNo(HIGH_VALUE_CHARGE);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        try {
            jdbcTemplate.update(connection -> {
                PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO high_value_charge (
                          charge_no, source_system, external_charge_no, operation_no, udi_code, unique_code, trace_code_id,
                          dept_name, patient_no, product_code, product_name, quantity, amount, status, charge_time
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'charged', NOW())
                        """, Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, chargeNo);
                ps.setString(2, text(body, "sourceSystem", "AIMS"));
                ps.setString(3, externalChargeNo);
                ps.setString(4, nullIfBlank(operationNo));
                ps.setString(5, nullIfBlank(udiCode));
                ps.setString(6, nullIfBlank(uniqueCode));
                if (trace.isEmpty()) ps.setNull(7, java.sql.Types.BIGINT);
                else ps.setLong(7, ((Number) trace.get("traceCodeId")).longValue());
                ps.setString(8, deptName);
                ps.setString(9, patientNo);
                ps.setString(10, String.valueOf(product.get("productCode")));
                ps.setString(11, String.valueOf(product.get("productName")));
                ps.setBigDecimal(12, quantity);
                ps.setBigDecimal(13, amount);
                return ps;
            }, keyHolder);
        } catch (DuplicateKeyException ex) {
            if (pending!=null) throw ex;
            List<Map<String, Object>> concurrent = findExistingCharge(text(body, "sourceSystem", "AIMS"), externalChargeNo);
            if (!concurrent.isEmpty()) {
                return idempotentResult(concurrent.get(0), body);
            }
            throw ex;
        }
        Long chargeId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        if(costs!=null) costs.capture(chargeId,warehouseId,deptName,operationNo,body);
        if (pending!=null && jdbcTemplate.update("""
                UPDATE surgery_unit SET state='used',charge_id=?,trace_code_id=?,resolved_at=NOW(),resolved_by=?
                 WHERE unit_id=? AND state='pending'
                """,chargeId,pending.trace(),support.operatorId(),pending.unit())!=1)
            throw new IllegalArgumentException("跟台状态已变化");

        if (!bound) {
            SupplyChainSupport.InventoryDeductionEvent deductionEvent = support.consumeSpecificBatchEvent(
                    warehouseId, productId, ((Number) trace.get("batchId")).longValue(), BigDecimal.ONE,
                    "high_value_billing_deduct", "high_value_charge", chargeId, "billing callback deducts exact unique code");
            support.linkInventoryEventTraceCodes(deductionEvent.eventId(), List.of(
                    new InventoryEventCommand.TraceLink(((Number) trace.get("traceCodeId")).longValue(),
                            "high_value_unit", BigDecimal.ONE)));
        }
        if (!trace.isEmpty()) {
            writeBillingTrace(body, trace, externalChargeNo, deptName, patientNo, patientNameMasked, roomName);
        }

        if (!bound) {
            var bills = settlementPointService.generateForHighValueCharge(chargeId);
            if ("actual_sale".equals(trace.get("settlementMode")) && bills.isEmpty())
                throw new IllegalArgumentException("缺少有效供应商或应付生成失败，计费已回滚");
        }
        support.writeAudit("high_value_charge", "billing_callback", chargeId, chargeNo,
                "AIMS/OR billing callback confirmed high-value consumption");
        return Map.of("chargeNo", chargeNo, "amount", amount, "status", "charged", "idempotent", false);
    }

    private void writeBillingTrace(Map<String, Object> body, Map<String, Object> trace, String externalChargeNo,
                                   String deptName, String patientNo, String patientNameMasked, String roomName) {
        Long traceCodeId = ((Number) trace.get("traceCodeId")).longValue();
        String eventNo = support.nextNo("UT", "udi_trace_event", "event_no", 6);
        jdbcTemplate.update("""
                INSERT INTO udi_trace_event (
                  trace_code_id, event_no, event_type, event_name, biz_no, location_name, department_name,
                  operator_name, event_time, status, remark, sort_order
                ) VALUES (?, ?, 'high_value_billing', ?, ?, ?, ?, ?, NOW(), 'done', ?, 50)
                """, traceCodeId, eventNo, BILLING_EVENT_NAME, externalChargeNo, nullIfBlank(roomName), deptName,
                text(body, "operatorName", "AIMS/OR"),
                List.of("bound_deducted","bound_settled").contains(String.valueOf(trace.get("lifecycleStatus")))
                        ? "绑定时已扣库并生成应付，本次仅登记计费回执" : BILLING_EVENT_REMARK);
        jdbcTemplate.update("""
                UPDATE udi_trace_code
                   SET current_status = IF(current_status='bound_settled','settled','consumed'),
                       current_location = COALESCE(?, current_location),
                       current_department = ?,
                       patient_no = ?,
                       patient_name_masked = ?,
                       last_event_name = ?,
                       last_event_time = NOW()
                 WHERE trace_code_id = ?
                """, nullIfBlank(roomName), deptName, patientNo, nullIfBlank(patientNameMasked),
                BILLING_EVENT_NAME, traceCodeId);
        int consumed = jdbcTemplate.update("""
                UPDATE inventory_batch_trace_code SET lifecycle_status = IF(lifecycle_status='bound_settled','settled','consumed')
                 WHERE trace_code_id = ?
                   AND lifecycle_status IN ('signed', 'patient_bound', 'in_stock', 'requisitioned', 'bound_deducted', 'bound_settled')
                """, traceCodeId);
        if (consumed != 1) throw new IllegalArgumentException("该高值唯一码已消耗或状态已变化，不能重复计费");
    }

    private Map<String, Object> findProduct(String productCode) {
        return jdbcTemplate.queryForMap("""
                SELECT product_id AS productId, product_code AS productCode, product_name AS productName,
                       unit, purchase_price AS purchasePrice
                  FROM product WHERE product_code = ? AND deleted = 0 AND status = 1 FOR UPDATE
                """, productCode);
    }

    private Map<String, Object> findTrace(Map<String, Object> body) {
        return findTrace(body, false);
    }

    private Map<String, Object> findTrace(Map<String, Object> body, boolean forUpdate) {
        String uniqueCode = text(body, "uniqueCode", "");
        String udiCode = text(body, "udiCode", "");
        if (uniqueCode.isBlank() && udiCode.isBlank()) {
            return Map.of();
        }
        String predicate;
        List<Map<String, Object>> rows;
        if (!uniqueCode.isBlank() && !udiCode.isBlank()) {
            predicate = "unique_code = ? AND udi_code = ?";
            rows = jdbcTemplate.queryForList(traceSql(predicate) + (forUpdate ? " FOR UPDATE" : ""), uniqueCode, udiCode);
            if (rows.isEmpty()) {
                throw new IllegalArgumentException("UDI 与唯一码未指向同一高值耗材");
            }
        } else if (!uniqueCode.isBlank()) {
            predicate = "unique_code = ?";
            rows = jdbcTemplate.queryForList(traceSql(predicate) + (forUpdate ? " FOR UPDATE" : ""), uniqueCode);
        } else {
            predicate = "udi_code = ?";
            rows = jdbcTemplate.queryForList(traceSql(predicate) + (forUpdate ? " FOR UPDATE" : ""), udiCode);
        }
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("高值耗材追溯码不存在");
        }
        if (rows.size()!=1) throw new IllegalArgumentException("UDI对应多件耗材，请提供唯一码");
        if (forUpdate && !List.of("signed", "patient_bound", "in_stock", "requisitioned", "bound_deducted", "bound_settled")
                .contains(String.valueOf(rows.get(0).get("lifecycleStatus")))) {
            throw new IllegalArgumentException("该高值唯一码已消耗或状态已变化，不能重复计费");
        }
        return rows.get(0);
    }

    private static String traceSql(String predicate) {
        return """
                SELECT tc.trace_code_id AS traceCodeId, tc.udi_code AS udiCode, tc.unique_code AS uniqueCode,
                       tc.product_code AS productCode, tc.current_location AS currentLocation,
                       tc.current_department AS currentDepartment, tc.patient_no AS patientNo,
                       tc.patient_name_masked AS patientNameMasked, ibtc.batch_id AS batchId,
                       ibtc.current_warehouse_id AS currentWarehouseId, ibtc.lifecycle_status AS lifecycleStatus,
                       ib.settlement_mode AS settlementMode,
                       EXISTS(SELECT 1 FROM settlement_bill_item settled
                              WHERE settled.trace_code_id=tc.trace_code_id
                                AND settled.source_biz_type='high_value_binding' AND NOT EXISTS (SELECT 1 FROM his_refund hr WHERE hr.original_item_id=settled.item_id)) AS bindingPosted
                  FROM udi_trace_code tc
                  JOIN inventory_batch_trace_code ibtc ON ibtc.trace_code_id = tc.trace_code_id
                 JOIN inventory_batch ib ON ib.batch_id=ibtc.batch_id
                 WHERE tc.%s AND tc.trace_scope = 'high_value'
                 LIMIT 2
                """.formatted(predicate);
    }

    private List<Map<String, Object>> findExistingCharge(String sourceSystem, String externalChargeNo) {
        return jdbcTemplate.queryForList("""
                SELECT charge_no AS chargeNo, status, source_system AS sourceSystem,
                       unique_code AS uniqueCode, udi_code AS udiCode, product_code AS productCode,
                       patient_no AS patientNo, dept_name AS deptName, operation_no AS operationNo,
                       patient_dept AS patientDept,ordering_dept AS orderingDept,executing_dept AS executingDept,actual_dept AS actualDept,
                       quantity, amount
                  FROM high_value_charge
                 WHERE source_system = ? AND external_charge_no = ?
                 LIMIT 1
                """, sourceSystem, externalChargeNo);
    }

    @Autowired
    private BillingReceiptConflictService conflicts;
    @Autowired private ChargeCostService costs;

    private Map<String, Object> idempotentResult(Map<String, Object> existing, Map<String, Object> body) {
        boolean matches = text(body, "sourceSystem", "AIMS").equals(text(existing, "sourceSystem", "AIMS"));
        var kinds=new java.util.TreeSet<String>();
        if(!matches) kinds.add("sourceSystem");
        for (String field : List.of("uniqueCode", "udiCode", "productCode", "patientNo", "deptName", "operationNo","patientDept","orderingDept","executingDept","actualDept")) {
            String provided = text(body, field, "");
            if (!provided.isBlank() && !provided.equals(text(existing, field, ""))) kinds.add(field);
        }
        BigDecimal quantity = decimal(body, "quantity", null);
        if (quantity == null || quantity.compareTo(decimal(existing, "quantity", BigDecimal.ZERO)) != 0) kinds.add("quantity");
        // An omitted amount must keep the original event price, even after catalog repricing.
        BigDecimal amount = decimal(body, "amount", null);
        BigDecimal stored = decimal(existing, "amount", BigDecimal.ZERO);
        int scale = stored.stripTrailingZeros().scale() > 2 ? 4 : 2;
        if (amount != null && (amount.signum() < 0
                || amount.setScale(scale, java.math.RoundingMode.HALF_UP).compareTo(stored) != 0)) kinds.add("amount");
        if (!kinds.isEmpty()) {
            if (conflicts != null) conflicts.record(String.valueOf(existing.get("chargeNo")),kinds);
            throw new IllegalArgumentException("外部计费流水已存在，但来源系统、唯一码、患者或计费内容不一致，请核对后重试");
        }
        return Map.of(
                "chargeNo", existing.get("chargeNo"),
                "amount", decimal(existing, "amount", BigDecimal.ZERO),
                "status", existing.get("status"),
                "idempotent", true);
    }

    private static BigDecimal billingMoney(BigDecimal amount) {
        return amount.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private Long resolveWarehouseId(Map<String, Object> body, Map<String, Object> trace, Long productId, BigDecimal quantity) {
        if (trace.get("currentWarehouseId") instanceof Number warehouseId) {
            return warehouseId.longValue();
        }
        String warehouseName = text(body, "warehouseName", text(trace, "currentLocation", ""));
        if (!warehouseName.isBlank()) {
            List<Long> ids = jdbcTemplate.queryForList("""
                    SELECT warehouse_id FROM warehouse
                     WHERE warehouse_name = ? AND deleted = 0 AND status = 1
                     LIMIT 1
                    """, Long.class, warehouseName);
            if (!ids.isEmpty()) {
                return ids.get(0);
            }
        }
        String deptName = text(body, "deptName", text(trace, "currentDepartment", ""));
        if (!deptName.isBlank()) {
            List<Long> ids = jdbcTemplate.queryForList("""
                    SELECT w.warehouse_id
                      FROM warehouse w
                      JOIN sys_dept d ON d.dept_id = w.dept_id
                     WHERE d.dept_name = ? AND w.deleted = 0 AND w.status = 1
                     ORDER BY w.warehouse_id
                     LIMIT 1
                    """, Long.class, deptName);
            if (!ids.isEmpty()) {
                return ids.get(0);
            }
        }
        throw new IllegalArgumentException("warehouseName or a department warehouse mapping is required");
    }

    private String firstDeptName() {
        return jdbcTemplate.queryForObject("SELECT dept_name FROM sys_dept WHERE deleted = 0 AND status = 1 ORDER BY dept_id LIMIT 1", String.class);
    }

    private String firstProductCode() {
        return jdbcTemplate.queryForObject("SELECT product_code FROM product WHERE deleted = 0 AND status = 1 ORDER BY product_id DESC LIMIT 1", String.class);
    }

    private static String text(Map<String, Object> body, String key, String fallback) {
        Object value = body.get(key);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value).trim();
    }

    private static String nullIfBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static BigDecimal decimal(Map<String, Object> body, String key, BigDecimal fallback) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) return fallback;
        return new BigDecimal(String.valueOf(value));
    }

    private static String requiredText(Map<String, Object> body, String key) {
        String value = text(body, key, "");
        if (value.isBlank()) throw new IllegalArgumentException(key + " is required");
        return value;
    }

    private static BigDecimal requiredPositive(Map<String, Object> body, String key) {
        BigDecimal value = decimal(body, key, null);
        if (value == null) throw new IllegalArgumentException(key + " is required");
        if (value.compareTo(BigDecimal.ZERO) <= 0) throw new IllegalArgumentException(key + " must be greater than zero");
        return com.hospital.spd.common.QuantityRules.positive(value, "数量");
    }

    @Transactional
    public Map<String,Object> refund(String charge,String no) {
        if (charge==null || charge.isBlank() || no==null || no.isBlank() || no.length()>100)
            throw new IllegalArgumentException("请提供原HIS计费流水和退费流水");
        var rows=jdbcTemplate.queryForList("""
            SELECT h.charge_id,h.status,h.trace_code_id,t.batch_id,t.current_warehouse_id,b.product_id,t.lifecycle_status
              FROM high_value_charge h JOIN inventory_batch_trace_code t USING(trace_code_id)
              JOIN inventory_batch b ON b.batch_id=t.batch_id
             WHERE h.source_system='HIS' AND h.external_charge_no=? AND h.quantity=1 FOR UPDATE
            """,charge);
        if (rows.size()!=1) throw new IllegalArgumentException("未匹配唯一的HIS单件计费记录");
        var row=rows.get(0);
        long id=((Number)row.get("charge_id")).longValue();
        long trace=((Number)row.get("trace_code_id")).longValue();
        var prior=jdbcTemplate.queryForList("SELECT refund_no FROM his_refund WHERE charge_id=? FOR UPDATE",String.class,id);
        if (prior.contains(no)) return Map.of("status","refunded","idempotent",true);
        if (!prior.isEmpty() || !"charged".equals(row.get("status")) ||
            !java.util.Set.of("consumed","settled").contains(row.get("lifecycle_status")))
            throw new IllegalArgumentException("计费或实物状态冲突，请核实原退费流水");
        jdbcTemplate.update("INSERT INTO his_refund(charge_id,refund_no) VALUES (?,?)",id,no);
        long warehouse=((Number)row.get("current_warehouse_id")).longValue();
        Long event=support.receiveAvailable(warehouse,((Number)row.get("product_id")).longValue(),
                ((Number)row.get("batch_id")).longValue(),BigDecimal.ONE,"his_refund_in","his_refund",id,"HIS退费自动恢复");
        support.linkInventoryEventTraceCodes(event,List.of(new InventoryEventCommand.TraceLink(trace,"high_value_unit",BigDecimal.ONE)));
        jdbcTemplate.update("UPDATE his_refund SET restored_event_id=? WHERE charge_id=?",event,id);
        jdbcTemplate.update("UPDATE inventory_batch_trace_code SET lifecycle_status='signed' WHERE trace_code_id=?",trace);
        jdbcTemplate.update("""
            UPDATE udi_trace_code u JOIN warehouse w ON w.warehouse_id=?
            SET u.current_status='signed',u.current_location=w.warehouse_name,u.patient_no=NULL,u.patient_name_masked=NULL,
                u.last_event_name='HIS退费自动恢复',u.last_event_time=NOW() WHERE u.trace_code_id=?
            """,warehouse,trace);
        jdbcTemplate.update("UPDATE high_value_charge SET status='refunded' WHERE charge_id=?",id);
        var bills=jdbcTemplate.queryForList("""
            SELECT i.item_id,i.amount,b.supplier_id,b.settlement_mode
              FROM settlement_bill_item i JOIN settlement_bill b USING(settlement_id)
             WHERE (i.source_biz_type='high_value_charge' AND i.source_biz_id=?)
                OR (i.source_biz_type='high_value_binding' AND i.trace_code_id=?
                    AND NOT EXISTS(SELECT 1 FROM his_refund r WHERE r.original_item_id=i.item_id))
             FOR UPDATE
            """,id,trace);
        if (bills.size()>1) throw new IllegalArgumentException("原结算来源不唯一");
        for (var line:bills) {
            if (!jdbcTemplate.queryForList("SELECT id FROM finance_credit WHERE original_item_id=? AND status='approved' FOR UPDATE",
                    line.get("item_id")).isEmpty()) throw new IllegalArgumentException("原结算行已财务冲销，不能重复退费冲销");
            jdbcTemplate.update("UPDATE his_refund SET original_item_id=?,amount=? WHERE charge_id=?",line.get("item_id"),line.get("amount"),id);
            String bill=support.nextNo(com.hospital.spd.common.service.DocumentKind.SETTLEMENT_BILL);
            jdbcTemplate.update("""
                INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status)
                VALUES (?,?,DATE_FORMAT(CURRENT_DATE,'%Y-%m'),?,?,'pending_confirm')
                """,bill,line.get("supplier_id"),line.get("settlement_mode"),((BigDecimal)line.get("amount")).negate());
            jdbcTemplate.update("""
                INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,
                  quantity,unit_price,amount,goods_type,requisition_type,attribution_basis,settlement_campus)
                SELECT b.settlement_id,'his_refund',?,i.product_id,i.batch_id,-i.quantity,i.unit_price,-i.amount,
                       i.goods_type,i.requisition_type,i.attribution_basis,i.settlement_campus
                  FROM settlement_bill_item i JOIN settlement_bill b ON b.settlement_no=? WHERE i.item_id=?
                """,id,bill,line.get("item_id"));
        }
        support.writeAudit("high_value_charge","his_refund",id,no,"HIS退费自动恢复，请核对实物");
        return Map.of("status","refunded","idempotent",false);
    }

}
