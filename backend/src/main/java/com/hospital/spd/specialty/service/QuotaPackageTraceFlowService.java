package com.hospital.spd.specialty.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.supplychain.service.QuotaPackageSources;
import com.hospital.spd.supplychain.service.RequisitionOriginSql;
import com.hospital.spd.supplychain.service.SettlementPointService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.hospital.spd.common.service.DocumentKind.DEPARTMENT_CONSUMPTION;
import static com.hospital.spd.common.service.DocumentKind.UDI_TRACE_EVENT;

/**
 * Owns the stable trace identity and scan-driven lifecycle of low-value quota packages.
 */
@Service
public class QuotaPackageTraceFlowService {

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final OperatorContextProvider operatorContextProvider;
    private final SettlementPointService settlementPointService;

    public QuotaPackageTraceFlowService(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support, OperatorContext::system, new SettlementPointService(jdbcTemplate, support));
    }

    public QuotaPackageTraceFlowService(JdbcTemplate jdbcTemplate,
                                        SupplyChainSupport support,
                                        OperatorContextProvider operatorContextProvider) {
        this(jdbcTemplate, support, operatorContextProvider, new SettlementPointService(jdbcTemplate, support));
    }
    @Autowired
    public QuotaPackageTraceFlowService(JdbcTemplate jdbcTemplate,
                                        SupplyChainSupport support,
                                        OperatorContextProvider operatorContextProvider,
                                        SettlementPointService settlementPointService) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.operatorContextProvider = operatorContextProvider;
        this.settlementPointService = settlementPointService;
    }

    @Transactional
    public Long ensureTrace(Long labelId) {
        Map<String, Object> label = label(labelId, false);
        if (label.get("traceCodeId") instanceof Number number) {
            return number.longValue();
        }
        List<Map<String, Object>> sourceRows = jdbcTemplate.queryForList("""
                SELECT ib.system_batch_no AS batchNo, ib.expire_date AS expireDate
                  FROM quota_package_label_source qpls
                  JOIN inventory_batch ib ON ib.batch_id = qpls.batch_id
                 WHERE qpls.label_id = ?
                 ORDER BY ib.expire_date IS NULL, ib.expire_date, qpls.source_id
                 LIMIT 1
                """, labelId);
        Map<String, Object> source = sourceRows.isEmpty() ? Map.of() : sourceRows.get(0);
        String labelNo = String.valueOf(label.get("labelNo"));
        String currentStatus = traceStatus(String.valueOf(label.get("status")));
        jdbcTemplate.update("""
                INSERT IGNORE INTO udi_trace_code (
                  udi_code, unique_code, trace_scope, package_label_no,
                  template_code, template_name, package_quantity, package_unit, package_status,
                  product_code, product_name, spec_model, manufacturer_name, supplier_name,
                  batch_no, expire_date, current_location, current_department,
                  current_status, responsible_person, risk_level, last_event_name, last_event_time
                ) VALUES (?, ?, 'low_value_quota_pack', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'normal',
                          '定数包追溯身份建立', NOW())
                """, "QP-" + labelNo, labelNo, labelNo,
                label.get("templateCode"), label.get("templateName"), label.get("packageQuantity"), label.get("unit"),
                label.get("status"), label.get("productCode"), label.get("productName"), label.get("specModel"),
                label.get("manufacturerName"), label.get("supplierName"), source.get("batchNo"), source.get("expireDate"),
                label.get("warehouseName"), label.get("deptName"), currentStatus,
                operatorContextProvider.current().username());
        Long traceCodeId = jdbcTemplate.queryForObject("""
                SELECT trace_code_id FROM udi_trace_code
                 WHERE trace_scope = 'low_value_quota_pack' AND package_label_no = ?
                """, Long.class, labelNo);
        jdbcTemplate.update("""
                UPDATE quota_package_label SET trace_code_id = ?
                 WHERE label_id = ? AND trace_code_id IS NULL
                """, traceCodeId, labelId);
        writeTraceEvent(traceCodeId, "quota_pack_task", "定数包打包", labelNo,
                String.valueOf(label.get("warehouseName")), text(label.get("deptName")),
                "定数包标签绑定稳定唯一码", 10);
        return traceCodeId;
    }

    @Transactional
    public void transitionLabel(Long labelId, String status, String eventType, String eventName,
                                String bizNo, String locationName, String departmentName,
                                String remark, int sortOrder) {
        Long traceCodeId = ensureTrace(labelId);
        jdbcTemplate.update("""
                UPDATE udi_trace_code
                   SET current_status = ?, package_status = ?,
                       current_location = COALESCE(?, current_location),
                       current_department = COALESCE(?, current_department),
                       responsible_person = ?, last_event_name = ?, last_event_time = NOW()
                 WHERE trace_code_id = ? AND trace_scope = 'low_value_quota_pack'
                """, status, labelStatus(status), blankToNull(locationName), blankToNull(departmentName),
                operatorContextProvider.current().username(), eventName, traceCodeId);
        writeTraceEvent(traceCodeId, eventType, eventName, bizNo, locationName, departmentName, remark, sortOrder);
        int linked=jdbcTemplate.update("""
                UPDATE udi_trace_code c JOIN low_unit_package l ON l.child_trace_id=c.trace_code_id
                  JOIN udi_trace_code p ON p.trace_code_id=l.parent_trace_id
                   SET c.current_status=p.current_status,c.current_location=p.current_location,
                       c.current_department=p.current_department,c.last_event_name=p.last_event_name,
                       c.last_event_time=p.last_event_time
                 WHERE l.parent_trace_id=? AND l.released_at IS NULL
                """,traceCodeId);
        if(linked>0) jdbcTemplate.update("""
                INSERT INTO udi_trace_event(trace_code_id,event_no,event_type,event_name,biz_no,
                    location_name,department_name,operator_name,event_time,sort_order)
                SELECT child_trace_id,UUID(),?,?,?,?,?,?,NOW(),? FROM low_unit_package
                 WHERE parent_trace_id=? AND released_at IS NULL
                """,eventType,eventName,bizNo,locationName,departmentName,operatorContextProvider.current().username(),sortOrder,traceCodeId);
        if ("unpacked".equals(status)) jdbcTemplate.update("""
                UPDATE low_unit_package SET released_at=NOW(6) WHERE parent_trace_id=? AND released_at IS NULL
                """,traceCodeId);
    }

    public Map<String, Object> signTarget(String code) {
        Map<String, Object> row = findByCode(code, false);
        List<String> deliveryNos = jdbcTemplate.queryForList("""
                SELECT delivery.delivery_no
                  FROM spd_delivery_package_binding binding
                  JOIN spd_delivery_order delivery ON delivery.delivery_id = binding.delivery_id
                 WHERE binding.label_id = ?
                 ORDER BY delivery.delivery_id DESC
                 LIMIT 1
                """, String.class, row.get("labelId"));
        if (deliveryNos.isEmpty()) {
            throw new IllegalArgumentException("定数包未绑定配送单，不能签收入库");
        }
        Map<String, Object> result = new LinkedHashMap<>(row);
        result.put("deliveryNo", deliveryNos.get(0));
        return result;
    }

    @Transactional
    public void completeSign(Long labelId, String deliveryNo) {
        Map<String, Object> signed = label(labelId, true);
        assertDepartmentScope(signed);
        Long traceCodeId = ensureTrace(labelId);
        Integer completed = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM udi_trace_event
                 WHERE trace_code_id = ? AND event_type = 'department_sign' AND biz_no = ?
                """, Integer.class, traceCodeId, deliveryNo);
        if (completed != null && completed > 0) {
            return;
        }
        transitionLabel(labelId, "signed", "department_sign", "定数包扫码签收入库",
                deliveryNo, String.valueOf(signed.get("warehouseName")), text(signed.get("deptName")),
                "按定数包唯一码完成科室签收入库", 60);
    }

    @Transactional
    public Map<String, Object> consumeByCode(Map<String, Object> body) {
        String code = required(body, "code");
        Map<String, Object> initial = findByCode(code, false);
        Long labelId = ((Number) initial.get("labelId")).longValue();
        String operationId = text(body.get("operationId"));
        if (operationId != null && operationId.length() > 64) throw new IllegalArgumentException("操作号长度不能超过64位");
        Long target = body.get("tertiaryWarehouseId") instanceof Number id ? id.longValue() : null;
        return consumeLabel(labelId, code, initial, operationId, target, text(body.get("deptName")));
    }

    /** Stable mobile identity entry; keeps the current product locks, pricing and settlement workflow. */
    @Transactional
    public Map<String,Object> consumeByLabelId(Long labelId) {
        Map<String,Object> initial=label(labelId,false);
        return consumeLabel(labelId, String.valueOf(initial.get("labelNo")), initial, null, null, null);
    }

    private Map<String,Object> consumeLabel(Long labelId, String code, Map<String,Object> initial, String operationId, Long target,
                                             String requestedDeptName) {
        new com.hospital.spd.supplychain.service.QuotaPackagePricingService(jdbcTemplate)
                .lockProduct(((Number) initial.get("productId")).longValue());
        new com.hospital.spd.masterdata.service.ProductTraceabilityPolicy(jdbcTemplate)
                .requirePackageProduct(((Number) initial.get("productId")).longValue());
        Long traceCodeId = ensureTrace(labelId);
        Map<String, Object> quotaPackage = label(labelId, true);
        if (requestedDeptName != null && !requestedDeptName.equals(text(quotaPackage.get("deptName")))) {
            throw new IllegalArgumentException("消耗科室与定数包绑定科室不一致，不能跨科室消耗");
        }
        assertDepartmentScope(quotaPackage);
        if (operationId != null) {
            var previous = jdbcTemplate.queryForList("""
                    SELECT c.consumption_no AS consumptionNo, c.status, c.consume_by AS ownerId,
                           c.related_biz_id AS labelId, c.related_biz_type AS sourceType,
                           c.warehouse_id AS warehouseId, i.tertiary_warehouse_id AS targetId,
                           SUM(i.quantity) AS quantity, SUM(i.amount) AS amount
                      FROM department_consumption c JOIN department_consumption_item i ON i.consumption_id=c.consumption_id
                     WHERE c.operation_id = ?
                     GROUP BY c.consumption_id, i.tertiary_warehouse_id FOR UPDATE
                    """, operationId);
            if (!previous.isEmpty()) {
                var saved = previous.get(0);
                if (previous.size() != 1 || !"quota_package_label".equals(saved.get("sourceType"))
                        || !(saved.get("labelId") instanceof Number label) || label.longValue() != labelId
                        || !(saved.get("ownerId") instanceof Number owner)
                        || !Objects.equals(operatorContextProvider.current().userId(), owner.longValue())
                        || !Objects.equals(saved.get("warehouseId"), quotaPackage.get("warehouseId"))
                        || (target != null && (!(saved.get("targetId") instanceof Number destination)
                            || destination.longValue() != target))) {
                    throw new IllegalArgumentException("操作号已用于其他消耗请求");
                }
                return Map.of("code", code, "consumptionNo", saved.get("consumptionNo"), "idempotent", true,
                        "status", saved.get("status"), "quantity", saved.get("quantity"), "amount", saved.get("amount"),
                        "settlementEligible", "confirmed".equals(saved.get("status")));
            }
        }
        if (!"signed".equals(String.valueOf(quotaPackage.get("status")))) {
            throw new IllegalArgumentException("只有已签收入库的定数包才能扫码消耗");
        }
        QuotaPackageSources.requireSingleLot(jdbcTemplate, labelId);
        String departmentName = text(quotaPackage.get("deptName"));
        if (departmentName == null) {
            throw new IllegalArgumentException("deptName is required");
        }
        Long deptId = ((Number) quotaPackage.get("deptId")).longValue();
        Long warehouseId = ((Number) quotaPackage.get("warehouseId")).longValue();
        Long productId = ((Number) quotaPackage.get("productId")).longValue();
        Long tertiaryWarehouseId = resolveTertiaryWarehouse(deptId, warehouseId, target);
        String consumptionNo = support.nextNo(DEPARTMENT_CONSUMPTION);
        OperatorContext operator = operatorContextProvider.current();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO department_consumption (
                      consumption_no, dept_id, warehouse_id, consumption_type,
                      related_biz_type, related_biz_id, status, consume_by, operation_id
                    ) VALUES (?, ?, ?, 'quota_package_scan', 'quota_package_label', ?, 'confirmed', ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, consumptionNo);
            ps.setLong(2, deptId);
            ps.setLong(3, warehouseId);
            ps.setLong(4, labelId);
            ps.setLong(5, operator.userId());
            ps.setString(6, operationId);
            return ps;
        }, keyHolder);
        Long consumptionId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        List<Map<String, Object>> sources = jdbcTemplate.queryForList("""
                SELECT batch_id AS batchId, source_qty AS sourceQty
                  FROM quota_package_label_source
                 WHERE label_id = ?
                 ORDER BY source_id
                """, labelId);
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("定数包缺少来源批次，不能消耗");
        }
        BigDecimal amount = BigDecimal.ZERO;
        for (Map<String, Object> source : sources) {
            BigDecimal sourceQty = (BigDecimal) source.get("sourceQty");
            SupplyChainSupport.InventoryDeductionEvent deductionEvent = support.consumeSpecificBatchEvent(
                    warehouseId, productId, ((Number) source.get("batchId")).longValue(), sourceQty,
                    "quota_package_scan_out", "department_consumption", consumptionId,
                    "low-value quota package consumed by unique code");
            SupplyChainSupport.InventoryDeduction deduction = deductionEvent.deduction();
            support.linkInventoryEventTraceCodes(deductionEvent.eventId(), List.of(
                    new com.hospital.spd.common.service.InventoryEventCommand.TraceLink(
                            traceCodeId, "quota_package", sourceQty)));
            BigDecimal itemAmount = deduction.quantity().multiply(deduction.unitPrice()).setScale(2,java.math.RoundingMode.HALF_UP);
            Long tertiaryEventId = tertiaryWarehouseId == null ? null : support.receiveAvailable(
                    tertiaryWarehouseId, productId, ((Number) source.get("batchId")).longValue(), sourceQty,
                    "tertiary_in", "department_consumption", consumptionId,
                    "定数包扫码消耗解包为散货转入三级库");
            jdbcTemplate.update("""
                    INSERT INTO department_consumption_item
                      (consumption_id, product_id, batch_id, trace_code_id, quantity, unit_price, amount,
                       tertiary_warehouse_id, tertiary_in_event_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, consumptionId, productId, deduction.batchId(), traceCodeId,
                    deduction.quantity(), deduction.unitPrice(), itemAmount, tertiaryWarehouseId, tertiaryEventId);
            amount = amount.add(itemAmount);
        }
        int updated = jdbcTemplate.update("""
                UPDATE quota_package_label SET status = 'consumed', version = version + 1
                 WHERE label_id = ? AND status = 'signed'
                """, labelId);
        if (updated != 1) {
            throw new IllegalArgumentException("定数包状态已变化，请刷新后重试");
        }
        RequisitionOriginSql.captureConsumption(jdbcTemplate, consumptionId);
        settlementPointService.generateForConsumption(consumptionId);
        transitionLabel(labelId, "consumed", "department_consumption", "定数包扫码消耗",
                consumptionNo, String.valueOf(quotaPackage.get("warehouseName")), departmentName,
                "按定数包唯一码整包消耗，已进入结算待办", 70);
        String completedStatus = "consumed";
        Integer receiptSources = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM quota_package_label_source src JOIN inventory_batch b ON b.batch_id=src.batch_id
                 WHERE src.label_id=? AND b.settlement_mode='purchase_in'
                """, Integer.class, labelId);
        if (receiptSources != null && receiptSources > 0) {
            // Receipts may already be confirmed before the physical pack is consumed.
            markSettled(traceCodeId, consumptionNo);
            completedStatus = jdbcTemplate.queryForObject("SELECT status FROM quota_package_label WHERE label_id=?", String.class, labelId);
        }
        return Map.of("code", code, "consumptionNo", consumptionNo, "status", completedStatus,
                "quantity", quotaPackage.get("packageQuantity"), "amount", amount, "settlementEligible", true);
    }

    private Long resolveTertiaryWarehouse(Long deptId, Long warehouseId, Long target) {
        String warehouseType = jdbcTemplate.queryForObject(
                "SELECT warehouse_type FROM warehouse WHERE warehouse_id = ?", String.class, warehouseId);
        if (warehouseType != null && (warehouseType.contains("三级") || warehouseType.equalsIgnoreCase("tertiary"))) {
            return null;
        }
        List<Long> ids = jdbcTemplate.queryForList("""
                SELECT warehouse_id FROM warehouse
                 WHERE dept_id = ? AND deleted = 0 AND status = 1
                   AND (warehouse_type = 'tertiary' OR warehouse_type LIKE '%三级%')
                 ORDER BY warehouse_id
                """, Long.class, deptId);
        if (target != null) {
            if (!ids.contains(target)) throw new IllegalArgumentException("转入三级库未启用或不属于该科室");
            return target;
        }
        if (ids.isEmpty()) return null;
        if (ids.size() > 1) {
            throw new IllegalArgumentException("当前科室存在多个三级库，无法确定定数包解包转入目标");
        }
        return ids.get(0);
    }

    public boolean isQuotaPackageTrace(Long traceCodeId) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM udi_trace_code
                 WHERE trace_code_id = ? AND trace_scope = 'low_value_quota_pack'
                """, Integer.class, traceCodeId);
        return count != null && count > 0;
    }

    private void assertDepartmentScope(Map<String, Object> quotaPackage) {
        OperatorContext operator = operatorContextProvider.current();
        if (operator.canViewAllData()) return;
        Long targetDeptId = quotaPackage.get("deptId") instanceof Number number ? number.longValue() : null;
        if (targetDeptId == null || operator.deptId() == null || !targetDeptId.equals(operator.deptId())) {
            throw new IllegalArgumentException("只能操作当前登录科室的定数包");
        }
    }

    /** Restore a consumed package to its signed department-stock state during an approved red flush. */
    @Transactional
    public void reverseConsumption(Long labelId, String consumptionNo) {
        Map<String, Object> quotaPackage = label(labelId, true);
        String status = String.valueOf(quotaPackage.get("status"));
        if ("signed".equals(status)) {
            return;
        }
        if (!"consumed".equals(status)) {
            throw new IllegalArgumentException("只有已消耗且未结算的定数包才能反消耗");
        }
        int updated = jdbcTemplate.update("""
                UPDATE quota_package_label SET status = 'signed', version = version + 1
                 WHERE label_id = ? AND status = 'consumed'
                """, labelId);
        if (updated != 1) {
            throw new IllegalArgumentException("定数包状态已变化，请刷新后重试");
        }
        transitionLabel(labelId, "signed", "consumption_reverse", "定数包反消耗恢复",
                consumptionNo, String.valueOf(quotaPackage.get("warehouseName")),
                text(quotaPackage.get("deptName")), "科室消耗红冲，定数包恢复为已签收库存", 75);
    }

    @Transactional
    public void markSettled(Long traceCodeId, String settlementNo) {
        Map<String, Object> row = jdbcTemplate.queryForMap("""
                SELECT qpl.label_id AS labelId, qpl.status, qpl.product_id AS productId,
                       qpl.package_quantity AS packageQuantity
                  FROM quota_package_label qpl
                  JOIN udi_trace_code tc ON tc.trace_code_id = qpl.trace_code_id
                 WHERE tc.trace_code_id = ? AND tc.trace_scope = 'low_value_quota_pack'
                 FOR UPDATE
                """, traceCodeId);
        if ("settled".equals(String.valueOf(row.get("status")))) return;
        if (!"consumed".equals(String.valueOf(row.get("status")))) {
            throw new IllegalArgumentException("只有已消耗的定数包才能结算");
        }
        Long labelId = ((Number) row.get("labelId")).longValue();
        if (!allPackageSourcesConfirmed(labelId, traceCodeId, row)) return;
        jdbcTemplate.update("UPDATE quota_package_label SET status = 'settled', version = version + 1 WHERE label_id = ?",
                labelId);
        transitionLabel(labelId, "settled", "settlement_confirm", "定数包结算确认",
                settlementNo, null, null, "低值定数包完成供应商结算", 90);
    }

    /** A supplier confirmation is partial until every source's snapshotted settlement point is confirmed. */
    private boolean allPackageSourcesConfirmed(long labelId, long traceId, Map<String, Object> label) {
        List<Map<String, Object>> sources = jdbcTemplate.queryForList("""
                SELECT src.batch_id AS batchId, src.source_qty AS quantity,
                       CASE WHEN b.ownership_type='consignment' AND b.settlement_mode='department_receipt'
                            THEN 'department_consumption' ELSE b.settlement_mode END AS mode,
                       b.receiving_item_id AS receivingItemId
                  FROM quota_package_label_source src JOIN inventory_batch b ON b.batch_id = src.batch_id
                 WHERE src.label_id = ? ORDER BY src.source_id FOR SHARE
                """, labelId);
        if (sources.isEmpty()) return false;
        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT i.batch_id AS batchId, i.quantity, sb.status AS settlementStatus
                  FROM department_consumption_item i
                  JOIN department_consumption c ON c.consumption_id = i.consumption_id
                  LEFT JOIN settlement_bill_item bi ON bi.source_biz_type = 'department_consumption_item' AND bi.source_biz_id = i.item_id
                  LEFT JOIN settlement_bill sb ON sb.settlement_id = bi.settlement_id
                 WHERE c.status = 'confirmed' AND i.product_id = ?
                   AND (i.trace_code_id = ? OR (c.related_biz_type = 'quota_package_label' AND c.related_biz_id = ?))
                 ORDER BY i.item_id FOR SHARE
                """, label.get("productId"), traceId, labelId);
        Map<Long, BigDecimal> expected = new java.util.HashMap<>();
        Map<Long, String> modes = new java.util.HashMap<>();
        for (Map<String, Object> source : sources) {
            long batch = ((Number) source.get("batchId")).longValue();
            expected.merge(batch, com.hospital.spd.common.QuantityRules.positive((BigDecimal) source.get("quantity"), "来源数量"), BigDecimal::add);
            String mode = String.valueOf(source.get("mode"));
            modes.put(batch, mode);
            if ("purchase_in".equals(mode)) {
                List<String> status = jdbcTemplate.queryForList("""
                        SELECT sb.status FROM settlement_bill_item bi JOIN settlement_bill sb ON sb.settlement_id=bi.settlement_id
                         WHERE bi.source_biz_type='receiving_order_item' AND bi.source_biz_id=? FOR SHARE
                        """, String.class, source.get("receivingItemId"));
                if (status.size() != 1 || !"confirmed".equals(status.get(0))) return false;
            } else if (!"department_consumption".equals(mode)) return false;
        }
        Map<Long, BigDecimal> consumed = new java.util.HashMap<>();
        for (Map<String, Object> item : items) {
            long batch = ((Number) item.get("batchId")).longValue();
            if (!expected.containsKey(batch)) return false;
            if ("department_consumption".equals(modes.get(batch)) && !"confirmed".equals(item.get("settlementStatus"))) return false;
            consumed.merge(batch, com.hospital.spd.common.QuantityRules.positive((BigDecimal) item.get("quantity"), "消耗数量"), BigDecimal::add);
        }
        if (expected.size() != consumed.size()) return false;
        for (var entry : expected.entrySet()) {
            if (entry.getValue().compareTo(consumed.getOrDefault(entry.getKey(), BigDecimal.ZERO)) != 0) return false;
        }
        return expected.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .compareTo((BigDecimal) label.get("packageQuantity")) == 0;
    }

    private Map<String, Object> findByCode(String code, boolean forUpdate) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT qpl.label_id AS labelId, qpl.label_no AS labelNo, qpl.status,
                       qpl.product_id AS productId, qpl.trace_code_id AS traceCodeId
                  FROM quota_package_label qpl
                  LEFT JOIN udi_trace_code tc ON tc.trace_code_id = qpl.trace_code_id
                 WHERE qpl.label_no = ? OR tc.unique_code = ? OR tc.udi_code = ?
                 LIMIT 1
                """ + (forUpdate ? " FOR UPDATE" : ""), code, code, code);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("低值定数包唯一码不存在");
        }
        return rows.get(0);
    }

    private Map<String, Object> label(Long labelId, boolean forUpdate) {
        return jdbcTemplate.queryForMap("""
                SELECT qpl.label_id AS labelId, qpl.label_no AS labelNo, qpl.trace_code_id AS traceCodeId,
                       qpl.status, qpl.warehouse_id AS warehouseId, qpl.product_id AS productId,
                       qpl.package_quantity AS packageQuantity, qpt.template_code AS templateCode,
                       qpt.template_name AS templateName, p.product_code AS productCode,
                       p.product_name AS productName, p.spec_model AS specModel, p.unit,
                       m.manufacturer_name AS manufacturerName, s.supplier_name AS supplierName,
                       w.warehouse_name AS warehouseName, COALESCE(recipient.dept_id,w.dept_id) AS deptId, d.dept_name AS deptName
                  FROM quota_package_label qpl
                  JOIN quota_package_template qpt ON qpt.template_id = qpl.template_id
                  JOIN product p ON p.product_id = qpl.product_id
                  JOIN warehouse w ON w.warehouse_id = qpl.warehouse_id
                  LEFT JOIN spd_delivery_package_binding binding ON binding.active_label_id=qpl.label_id
                  LEFT JOIN spd_delivery_order delivery ON delivery.delivery_id=binding.delivery_id
                       AND ((delivery.status='signed' AND delivery.destination_warehouse_id=w.warehouse_id)
                            OR (delivery.status='picked' AND qpl.status='signed'))
                  LEFT JOIN department_requisition recipient ON recipient.requisition_no=delivery.requisition_no
                       AND recipient.warehouse_id=w.warehouse_id AND recipient.requisition_id=binding.requisition_id
                  LEFT JOIN sys_dept d ON d.dept_id = COALESCE(recipient.dept_id,w.dept_id)
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                  LEFT JOIN supplier s ON s.supplier_id = p.supplier_id
                 WHERE qpl.label_id = ?
                """ + (forUpdate ? " FOR UPDATE" : ""), labelId);
    }

    private void writeTraceEvent(Long traceCodeId, String eventType, String eventName, String bizNo,
                                 String locationName, String departmentName, String remark, int sortOrder) {
        jdbcTemplate.update("""
                INSERT INTO udi_trace_event (
                  trace_code_id, event_no, event_type, event_name, biz_no,
                  location_name, department_name, operator_name, event_time, status, remark, sort_order
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, NOW(), 'done', ?, ?)
                """, traceCodeId, support.nextNo(UDI_TRACE_EVENT), eventType, eventName, bizNo,
                blankToNull(locationName), blankToNull(departmentName),
                operatorContextProvider.current().username(), remark, sortOrder);
    }

    private static String traceStatus(String labelStatus) {
        return switch (labelStatus) {
            case "lost", "return_pending", "delivered" -> labelStatus;
            case "signed" -> "signed";
            case "consumed" -> "consumed";
            case "settled" -> "settled";
            case "void" -> "unpacked";
            default -> "in_stock";
        };
    }

    private static String labelStatus(String traceStatus) {
        return switch (traceStatus) {
            case "delivery_picked", "delivered" -> "delivered";
            case "lost", "signed", "consumed", "settled", "returned", "return_pending", "return_reserved" -> traceStatus;
            case "unpacked" -> "void";
            default -> "available";
        };
    }

    private static String required(Map<String, Object> body, String key) {
        String value = text(body.get(key));
        if (value == null) throw new IllegalArgumentException(key + " is required");
        return value;
    }

    private static String text(Object value) {
        return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value).trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
