package com.hospital.spd.specialty.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.supplychain.service.DepartmentRequisitionAccessService;
import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.common.service.InventoryEventCommand;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static com.hospital.spd.common.service.DocumentKind.UDI_TRACE_EVENT;

/** Coordinates the stable per-unit identity of high-value consumables across business documents. */
@Service
public class HighValueTraceFlowService {
    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final OperatorContextProvider operatorContextProvider;

    private final DepartmentRequisitionAccessService access;

    public HighValueTraceFlowService(JdbcTemplate jdbc, SupplyChainSupport stock, OperatorContextProvider operators) {
        this(jdbc, stock, operators,
                new DepartmentRequisitionAccessService(jdbc, operators));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public HighValueTraceFlowService(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                                     OperatorContextProvider operatorContextProvider,
                                     DepartmentRequisitionAccessService access) {
        this.access = access;
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.operatorContextProvider = operatorContextProvider;
    }

    public boolean isHighValue(Long productId) {
        Integer value = jdbcTemplate.queryForObject("SELECT is_high_value FROM product WHERE product_id = ?", Integer.class, productId);
        return value != null && value == 1;
    }

    public List<TraceUnit> requireUnits(Object rawCodes, BigDecimal quantity, Long productId, Long warehouseId,
                                        Collection<String> allowedStatuses) {
        int expected = exactUnits(quantity);
        List<String> codes = codes(rawCodes);
        if (codes.size() != expected) {
            throw new IllegalArgumentException("高值耗材唯一码数量必须与业务数量一致");
        }
        String placeholders = String.join(",", codes.stream().map(code -> "?").toList());
        List<Object> args = new ArrayList<>(codes);
        args.add(productId);
        args.add(warehouseId);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT tc.trace_code_id AS traceCodeId, tc.unique_code AS uniqueCode,
                       ibtc.batch_id AS batchId, ibtc.current_warehouse_id AS warehouseId,
                       ibtc.lifecycle_status AS lifecycleStatus
                  FROM udi_trace_code tc
                  JOIN inventory_batch_trace_code ibtc ON ibtc.trace_code_id = tc.trace_code_id
                  JOIN inventory_batch ib ON ib.batch_id = ibtc.batch_id
                 WHERE tc.unique_code IN (%s) AND ib.product_id = ? AND ibtc.current_warehouse_id = ?
                 FOR UPDATE
                """.formatted(placeholders), args.toArray());
        if (rows.size() != codes.size()) {
            throw new IllegalArgumentException("唯一码不存在、商品不匹配或不在当前库房");
        }
        Map<String, Map<String, Object>> byCode = rows.stream().collect(java.util.stream.Collectors.toMap(
                row -> String.valueOf(row.get("uniqueCode")), row -> row));
        List<TraceUnit> units = new ArrayList<>();
        for (String code : codes) {
            Map<String, Object> row = byCode.get(code);
            String status = String.valueOf(row.get("lifecycleStatus"));
            if (!allowedStatuses.contains(status)) {
                throw new IllegalArgumentException("唯一码“" + code + "”当前状态不允许执行该业务：" + status);
            }
            units.add(new TraceUnit(((Number) row.get("traceCodeId")).longValue(), code,
                    ((Number) row.get("batchId")).longValue()));
        }
        return units;
    }

    /** Locks high-value units selected by stable identity during picking. */
    public List<TraceUnit> requireUnitsByIds(List<Long> traceCodeIds, Long productId, Long warehouseId,
                                             Collection<String> allowedStatuses) {
        if (traceCodeIds == null || traceCodeIds.isEmpty()) {
            throw new IllegalArgumentException("请至少选择一个高值唯一码");
        }
        LinkedHashSet<Long> uniqueIds = new LinkedHashSet<>(traceCodeIds);
        if (uniqueIds.size() != traceCodeIds.size()) throw new IllegalArgumentException("高值唯一码不能重复选择");
        String placeholders = String.join(",", uniqueIds.stream().map(id -> "?").toList());
        List<Object> args = new ArrayList<>(uniqueIds);
        args.add(productId);
        args.add(warehouseId);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT tc.trace_code_id AS traceCodeId, tc.unique_code AS uniqueCode,
                       ibtc.batch_id AS batchId, ibtc.lifecycle_status AS lifecycleStatus
                  FROM udi_trace_code tc
                  JOIN inventory_batch_trace_code ibtc ON ibtc.trace_code_id = tc.trace_code_id
                  JOIN inventory_batch ib ON ib.batch_id = ibtc.batch_id
                 WHERE tc.trace_code_id IN (%s) AND ib.product_id = ? AND ibtc.current_warehouse_id = ?
                 FOR UPDATE
                """.formatted(placeholders), args.toArray());
        if (rows.size() != uniqueIds.size()) throw new IllegalArgumentException("唯一码不存在、商品不匹配或不在来源中心库");
        Map<Long, Map<String, Object>> byId = rows.stream().collect(java.util.stream.Collectors.toMap(
                row -> ((Number) row.get("traceCodeId")).longValue(), row -> row));
        List<TraceUnit> units = new ArrayList<>();
        for (Long id : uniqueIds) {
            Map<String, Object> row = byId.get(id);
            String status = String.valueOf(row.get("lifecycleStatus"));
            if (!allowedStatuses.contains(status)) {
                throw new IllegalArgumentException("唯一码“" + row.get("uniqueCode") + "”当前状态不允许拣配：" + status);
            }
            units.add(unit(row));
        }
        return units;
    }

    public void bindRequisition(Long requisitionId, Long itemId, List<TraceUnit> units, String requisitionNo,
                                String departmentName) {
        for (TraceUnit unit : units) {
            // Only a verified timeout release permits reusing the current binding. Events and reservations retain history.
            int rebound=jdbcTemplate.update("""
                UPDATE department_requisition_trace_code r
                  JOIN spd_delivery_trace_code t ON t.trace_code_id=r.trace_code_id
                  JOIN spd_delivery_order d ON d.delivery_id=t.delivery_id
                   SET r.requisition_id=?,r.requisition_item_id=?,r.create_time=NOW()
                 WHERE r.trace_code_id=? AND d.status='released' AND t.recalled=1
                """,requisitionId,itemId,unit.traceCodeId());
            if (rebound==0) jdbcTemplate.update("INSERT INTO department_requisition_trace_code (requisition_id, requisition_item_id, trace_code_id) VALUES (?, ?, ?)",
                    requisitionId, itemId, unit.traceCodeId());
            transition(unit, null, "requisitioned", "department_requisition", "科室申领", requisitionNo,
                    null, departmentName, "高值耗材唯一码已绑定申领单", 30);
        }
    }

    public void releaseRejectedRequisition(Long requisitionId, String requisitionNo) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT tc.trace_code_id AS traceCodeId, tc.unique_code AS uniqueCode, ibtc.batch_id AS batchId
                  FROM department_requisition_trace_code rtc
                  JOIN udi_trace_code tc ON tc.trace_code_id = rtc.trace_code_id
                  JOIN inventory_batch_trace_code ibtc ON ibtc.trace_code_id = rtc.trace_code_id
                 WHERE rtc.requisition_id = ? AND ibtc.lifecycle_status = 'requisitioned'
                 FOR UPDATE
                """, requisitionId);
        for (Map<String, Object> row : rows) {
            transition(unit(row), null, "in_stock", "requisition_rejected", "申领驳回释放", requisitionNo,
                    null, null, "申领驳回，唯一码恢复可用库存", 31);
        }
    }

    public void bindDelivery(Long deliveryId, List<TraceUnit> units, String deliveryNo, String departmentName) {
        for (TraceUnit unit : units) {
            int rebound=jdbcTemplate.update("""
                UPDATE spd_delivery_trace_code t JOIN spd_delivery_order d ON d.delivery_id=t.delivery_id
                   SET t.delivery_id=?,t.recalled=0,t.create_time=NOW()
                 WHERE t.trace_code_id=? AND d.status='released' AND t.recalled=1
                """,deliveryId,unit.traceCodeId());
            if (rebound==0) jdbcTemplate.update("INSERT INTO spd_delivery_trace_code (delivery_id, trace_code_id) VALUES (?, ?)",
                    deliveryId, unit.traceCodeId());
            transition(unit, null, "delivery_picked", "picking_delivery", "高值耗材拣配", deliveryNo,
                    null, departmentName, "高值耗材唯一码已绑定配送单", 40);
        }
    }

    public int signDelivery(Long deliveryId, String deliveryNo, Long productId, Long sourceWarehouseId,
                            Long destinationWarehouseId, String destinationName, String departmentName) {
        return signDelivery(deliveryId, deliveryNo, productId, sourceWarehouseId,
                destinationWarehouseId, destinationName, departmentName, null);
    }

    public int signDelivery(Long deliveryId, String deliveryNo, Long productId, Long sourceWarehouseId,
                            Long destinationWarehouseId, String destinationName, String departmentName,
                            List<Long> traceCodeIds) {
        boolean selected = traceCodeIds != null && !traceCodeIds.isEmpty();
        String filter = selected
                ? " AND tc.trace_code_id IN (" + String.join(",", java.util.Collections.nCopies(traceCodeIds.size(), "?")) + ")"
                : "";
        List<Object> args = new ArrayList<>();
        args.add(deliveryId);
        args.add(sourceWarehouseId);
        if (selected) args.addAll(traceCodeIds);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT tc.trace_code_id AS traceCodeId, tc.unique_code AS uniqueCode, ibtc.batch_id AS batchId
                  FROM spd_delivery_trace_code dtc
                  JOIN udi_trace_code tc ON tc.trace_code_id = dtc.trace_code_id
                  JOIN inventory_batch_trace_code ibtc ON ibtc.trace_code_id = tc.trace_code_id
                 WHERE dtc.delivery_id = ? AND dtc.recalled = 0 AND ibtc.current_warehouse_id = ? AND ibtc.lifecycle_status = 'delivery_picked'
                """ + filter + " FOR UPDATE", args.toArray());
        for (Map<String, Object> row : rows) {
            TraceUnit unit = unit(row);
            support.transferSpecificBatch(sourceWarehouseId, destinationWarehouseId, productId, unit.batchId(), BigDecimal.ONE,
                    "spd_delivery_order", deliveryId, "high-value delivery sign transfers exact unique code");
            transition(unit, destinationWarehouseId, "signed", "department_sign", "科室签收", deliveryNo,
                    destinationName, departmentName, "高值耗材按唯一码签收入科室库房", 50);
        }
        return rows.size();
    }

    /** Returns an unsigned high-value unit to the source warehouse and releases its delivery binding. */
    @Transactional
    public void returnPickedUnit(Long deliveryId, Long traceCodeId, Long warehouseId, String deliveryNo,
                                 String departmentName) {
        int released = jdbcTemplate.update("""
                UPDATE spd_delivery_trace_code SET recalled = 1
                 WHERE delivery_id = ? AND trace_code_id = ?
                """, deliveryId, traceCodeId);
        if (released != 1) {
            throw new IllegalArgumentException("高值唯一码未绑定该配送单，不能退回");
        }
        jdbcTemplate.update("""
                UPDATE inventory_batch_trace_code SET lifecycle_status = 'in_stock'
                 WHERE trace_code_id = ? AND lifecycle_status = 'delivery_picked'
                """, traceCodeId);
        jdbcTemplate.update("""
                UPDATE udi_trace_code SET current_status = 'in_stock', last_event_name = '部分签收退回',
                       last_event_time = NOW()
                 WHERE trace_code_id = ?
                """, traceCodeId);
        jdbcTemplate.update("""
                INSERT INTO udi_trace_event (
                  trace_code_id, event_no, event_type, event_name, biz_no, location_name, department_name,
                  operator_name, event_time, status, remark, sort_order
                ) VALUES (?, ?, 'delivery_partial_return', '部分签收退回', ?, NULL, ?, ?, NOW(), 'done',
                          '高值唯一码未签收，退回一级库可用', 45)
                """, traceCodeId, support.nextNo("UT", "udi_trace_event", "event_no", 6), deliveryNo, departmentName,
                operatorContextProvider.current().username());
    }

    /** Marks a reserved high-value unit as signed after its locked stock has been consumed. */
    @Transactional
    public void markSignedUnit(Long traceCodeId, Long productId, Long sourceWarehouseId, String deliveryNo,
                               Long destinationWarehouseId, String destinationName, String departmentName) {
        TraceUnit unit = requireUnitsByIds(List.of(traceCodeId), productId, sourceWarehouseId,
                List.of("delivery_picked")).get(0);
        transition(unit, destinationWarehouseId, "signed", "department_sign", "科室签收", deliveryNo,
                destinationName, departmentName, "高值耗材按唯一码签收入科室库房", 50);
    }

    /** Moves a signed high-value unit to a tertiary warehouse without generating consumption or settlement. */
    @Transactional
    public void markTertiaryTransfer(Long traceCodeId, Long productId, Long sourceWarehouseId,
                                     Long tertiaryWarehouseId, String departmentName, String consumptionNo,
                                     String patientNo, String patientNameMasked) {
        TraceUnit unit = requireUnitsByIds(List.of(traceCodeId), productId, sourceWarehouseId,
                List.of("signed")).get(0);
        transition(unit, tertiaryWarehouseId, "signed", "tertiary_transfer", "领用转入三级库", consumptionNo,
                null, departmentName, "高值耗材未绑定患者，领用转入三级库，不做结算", 45);
        if (patientNo != null && !patientNo.isBlank()) {
            insertPatientBinding(traceCodeId, patientNo, patientNameMasked, departmentName, null);
        }
    }

    public BigDecimal consumeUnits(List<TraceUnit> units, Long consumptionId, String consumptionNo,
                                   Long productId, Long warehouseId, String departmentName,
                                   String patientNo, String patientNameMasked) {
        BigDecimal amount = BigDecimal.ZERO;
        for (TraceUnit unit : units) {
            SupplyChainSupport.InventoryDeductionEvent deductionEvent = support.consumeSpecificBatchEvent(
                    warehouseId, productId, unit.batchId(), BigDecimal.ONE,
                    "department_consumption_out", "department_consumption", consumptionId,
                    "high-value department consumption by unique code");
            SupplyChainSupport.InventoryDeduction deduction = deductionEvent.deduction();
            support.linkInventoryEventTraceCodes(deductionEvent.eventId(), List.of(
                    new InventoryEventCommand.TraceLink(unit.traceCodeId(), "high_value_unit", BigDecimal.ONE)));
            BigDecimal itemAmount = deduction.unitPrice();
            jdbcTemplate.update("""
                    INSERT INTO department_consumption_item
                      (consumption_id, product_id, batch_id, trace_code_id, quantity, unit_price, amount)
                    VALUES (?, ?, ?, ?, 1, ?, ?)
                    """, consumptionId, productId, unit.batchId(), unit.traceCodeId(), deduction.unitPrice(), itemAmount);
            if (patientNo != null && !patientNo.isBlank()) {
                insertPatientBinding(unit.traceCodeId(), patientNo, patientNameMasked, departmentName, null);
            }
            transition(unit, warehouseId, "consumed", "department_consumption", "科室消耗", consumptionNo,
                    null, departmentName, patientNo == null || patientNo.isBlank() ? "高值耗材按唯一码消耗" : "高值耗材绑定患者后消耗", 70);
            updatePatient(unit.traceCodeId(), patientNo, patientNameMasked);
            amount = amount.add(itemAmount);
        }
        return amount;
    }

    @Transactional
    public Map<String, Object> bindPatient(Map<String, Object> body) {
        String patientNo = required(body, "patientNo");
        String unique = java.util.Objects.toString(body.get("uniqueCode"),"").trim();
        String udi = java.util.Objects.toString(body.get("udiCode"),"").trim();
        if (unique.isBlank() && udi.isBlank()) throw new IllegalArgumentException("请扫描高值唯一码或UDI码");
        String masked = text(body.get("patientNameMasked"));
        String room = text(body.get("roomName"));
        String sql = """
                SELECT tc.trace_code_id AS traceCodeId, tc.unique_code AS uniqueCode, ibtc.batch_id AS batchId,
                       ibtc.lifecycle_status AS lifecycleStatus, tc.patient_no AS patientNo,
                       ibtc.current_warehouse_id AS warehouseId, ib.product_id AS productId,
                       w.dept_id AS deptId, d.dept_name AS deptName, ib.settlement_mode AS mode
                  FROM udi_trace_code tc
                  JOIN inventory_batch_trace_code ibtc ON ibtc.trace_code_id=tc.trace_code_id
                  JOIN inventory_batch ib ON ib.batch_id=ibtc.batch_id
                  JOIN warehouse w ON w.warehouse_id=ibtc.current_warehouse_id AND w.deleted=0 AND w.status=1
                  JOIN sys_dept d ON d.dept_id=w.dept_id AND d.deleted=0 AND d.status=1
                 WHERE tc.trace_scope='high_value' AND (?='' OR tc.unique_code=?)
                   AND (?='' OR tc.udi_code=?) LIMIT 2
                """;
        var candidates = jdbcTemplate.queryForList(sql, unique, unique, udi, udi);
        if (candidates.size()!=1) throw new IllegalArgumentException("未定位唯一科室在库实例，请核对唯一码和UDI码");
        long product = ((Number)candidates.get(0).get("productId")).longValue();
        jdbcTemplate.queryForObject("SELECT product_id FROM product WHERE product_id=? FOR UPDATE",Long.class,product);
        var locked = jdbcTemplate.queryForList(sql+" FOR UPDATE", unique, unique, udi, udi);
        if (locked.size()!=1 || !locked.get(0).get("traceCodeId").equals(candidates.get(0).get("traceCodeId"))
                || ((Number)locked.get(0).get("productId")).longValue()!=product)
            throw new IllegalArgumentException("实例已变化，请重新扫描");
        var row = locked.get(0);
        access.requireDepartment(((Number)row.get("deptId")).longValue());
        String dept = String.valueOf(row.get("deptName"));
        if (text(body.get("deptName"))!=null && !dept.equals(text(body.get("deptName"))))
            throw new IllegalArgumentException("绑定科室与实例所在库房不符");
        String status = String.valueOf(row.get("lifecycleStatus"));
        TraceUnit unit = unit(row);
        if (List.of("patient_bound","bound_deducted","bound_settled").contains(status) && patientNo.equals(row.get("patientNo")))
            return Map.of("uniqueCode",row.get("uniqueCode"),"patientNo",patientNo,"status",status,"idempotent",true);
        if (!List.of("signed","in_stock").contains(status) || !"actual_sale".equals(row.get("mode"))
                || (text(row.get("patientNo"))!=null && !patientNo.equals(row.get("patientNo"))))
            throw new IllegalArgumentException("唯一码状态、患者或结算方式不允许绑定");
        Long trace = unit.traceCodeId();
        insertPatientBinding(trace,patientNo,masked,dept,room);
        transition(unit,null,"patient_bound","patient_binding","绑定患者",patientNo,room,dept,"待计费回传",60);
        updatePatient(trace,patientNo,masked);
        support.writeAudit("high_value_binding","bind",trace,String.valueOf(row.get("uniqueCode")),"绑定患者，待计费回传");
        return Map.of("uniqueCode",row.get("uniqueCode"),"patientNo",patientNo,"status","patient_bound","settlements",List.of());
    }

    public void markSettled(Long traceCodeId, String settlementNo) {
        if (traceCodeId == null) return;
        Map<String, Object> row = jdbcTemplate.queryForMap("""
                SELECT tc.trace_code_id AS traceCodeId, tc.unique_code AS uniqueCode, ibtc.batch_id AS batchId, ibtc.lifecycle_status AS lifecycleStatus
                  FROM udi_trace_code tc JOIN inventory_batch_trace_code ibtc ON ibtc.trace_code_id = tc.trace_code_id
                 WHERE tc.trace_code_id = ? FOR UPDATE
                """, traceCodeId);
        transition(unit(row), null, "bound_deducted".equals(row.get("lifecycleStatus")) ? "bound_settled" : "settled", "settlement_confirm", "结算确认", settlementNo,
                null, null, "高值耗材唯一码完成供应商结算", 90);
    }

    public void reverseTertiaryTransfer(Long traceId, Long productId, Long batchId, Long tertiaryId,
                                        Long sourceId, String consumptionNo) {
        TraceUnit unit = requireUnitsByIds(List.of(traceId), productId, tertiaryId, List.of("signed")).get(0);
        if (!batchId.equals(unit.batchId())) throw new IllegalArgumentException("唯一码所属批次已变化，不能撤回领用");
        transition(unit, sourceId, "signed", "tertiary_reverse", "撤回三级库领用", consumptionNo,
                null, null, "按原领用单退回二级库", 46);
    }

    public void restoreSignedConsumption(Long traceCodeId, Long productId, Long warehouseId, String consumptionNo) {
        TraceUnit unit = requireUnitsByIds(List.of(traceCodeId), productId, warehouseId, List.of("consumed")).get(0);
        transition(unit, warehouseId, "signed", "consumption_reverse", "科室反消耗",
                consumptionNo, null, null, "高值耗材唯一码恢复科室库存", 80);
    }

    private void transition(TraceUnit unit, Long warehouseId, String status, String eventType, String eventName,
                            String bizNo, String locationName, String departmentName, String remark, int sortOrder) {
        jdbcTemplate.update("""
                UPDATE inventory_batch_trace_code
                   SET current_warehouse_id = COALESCE(?, current_warehouse_id), lifecycle_status = ?
                 WHERE trace_code_id = ?
                """, warehouseId, status, unit.traceCodeId());
        jdbcTemplate.update("""
                UPDATE udi_trace_code SET current_status = ?, current_location = COALESCE(?, current_location),
                       current_department = COALESCE(?, current_department), responsible_person = ?,
                       last_event_name = ?, last_event_time = NOW() WHERE trace_code_id = ?
                """, status, locationName, departmentName, operatorContextProvider.current().username(), eventName, unit.traceCodeId());
        jdbcTemplate.update("""
                INSERT INTO udi_trace_event
                  (trace_code_id, event_no, event_type, event_name, biz_no, location_name, department_name,
                   operator_name, event_time, status, remark, sort_order)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, NOW(), 'done', ?, ?)
                """, unit.traceCodeId(), support.nextNo(UDI_TRACE_EVENT), eventType, eventName, bizNo,
                locationName, departmentName, operatorContextProvider.current().username(), remark, sortOrder);
    }

    private void insertPatientBinding(Long traceCodeId, String patientNo, String patientNameMasked,
                                      String departmentName, String locationName) {
        jdbcTemplate.update("""
                INSERT INTO udi_trace_patient_binding
                  (trace_code_id, patient_no, patient_name_masked, department_name, location_name, binding_status)
                VALUES (?, ?, ?, ?, ?, 'bound')
                """, traceCodeId, patientNo, patientNameMasked, departmentName, locationName);
    }

    private void updatePatient(Long traceCodeId, String patientNo, String patientNameMasked) {
        if (patientNo == null || patientNo.isBlank()) return;
        jdbcTemplate.update("UPDATE udi_trace_code SET patient_no = ?, patient_name_masked = ? WHERE trace_code_id = ?",
                patientNo, patientNameMasked, traceCodeId);
    }

    private static TraceUnit unit(Map<String, Object> row) {
        return new TraceUnit(((Number) row.get("traceCodeId")).longValue(), String.valueOf(row.get("uniqueCode")),
                ((Number) row.get("batchId")).longValue());
    }

    private static int exactUnits(BigDecimal quantity) {
        try {
            return quantity.intValueExact();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("高值耗材业务数量必须为整数");
        }
    }

    private static List<String> codes(Object raw) {
        LinkedHashSet<String> values = new LinkedHashSet<>();
        if (raw instanceof Collection<?> collection) {
            collection.forEach(value -> addCodes(values, value));
        } else {
            addCodes(values, raw);
        }
        return List.copyOf(values);
    }

    private static void addCodes(LinkedHashSet<String> target, Object raw) {
        if (raw == null) return;
        for (String value : String.valueOf(raw).split("[,，\\s]+")) {
            if (!value.isBlank()) target.add(value.trim());
        }
    }

    private static String required(Map<String, Object> body, String key) {
        String value = text(body.get(key));
        if (value == null || value.isBlank()) throw new IllegalArgumentException(key + " is required");
        return value;
    }

    private static String text(Object value) {
        return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value).trim();
    }

    public record TraceUnit(Long traceCodeId, String uniqueCode, Long batchId) {}
}
