package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.hospital.spd.common.service.DocumentKind.SETTLEMENT_BILL;

/**
 * Creates supplier settlement data when the inventory batch's snapshotted settlement point is reached.
 */
@Service
public class SettlementPointService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.hospital.spd.integration.McpPhase3Outbox phase3Outbox;


    public static final String PURCHASE_IN = "purchase_in";
    public static final String DEPARTMENT_CONSUMPTION = "department_consumption";
    public static final String ACTUAL_SALE = "actual_sale";

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final QuotaPackagePricingService quotaPricing;

    public SettlementPointService(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.quotaPricing = new QuotaPackagePricingService(jdbcTemplate);
    }

    @Transactional
    public List<String> generateForReceivingOrder(Long receivingOrderId) {
        return createBills(PURCHASE_IN, lockedSourceRows("""
                SELECT ib.supplier_id AS supplierId, DATE_FORMAT(ro.receive_time, '%Y-%m') AS settlementPeriod,
                       'receiving_order_item' AS sourceBizType, roi.item_id AS sourceBizId,
                       roi.product_id AS productId, EXISTS(SELECT 1 FROM product current_product WHERE current_product.product_id=roi.product_id AND current_product.is_high_value=1) AS catalogHighValue, ib.batch_id AS batchId, NULL AS traceCodeId, EXISTS(SELECT 1 FROM inventory_batch_trace_code trace WHERE trace.batch_id=ib.batch_id) AS highValueBatch,
                       roi.qualified_quantity AS quantity, ib.batch_unit_price AS unitPrice,
                       roi.qualified_quantity * ib.batch_unit_price AS amount
                  FROM receiving_order ro
                  JOIN receiving_order_item roi ON roi.receiving_order_id = ro.receiving_order_id
                  JOIN inventory_batch ib ON ib.receiving_item_id = roi.item_id
                 WHERE ro.receiving_order_id = ? AND ro.receiving_status = 'approved'
                   AND ib.settlement_mode = 'purchase_in'
                   AND roi.qualified_quantity > 0
                   AND NOT EXISTS (
                     SELECT 1 FROM settlement_bill_item sbi
                      WHERE sbi.source_biz_type = 'receiving_order_item' AND sbi.source_biz_id = roi.item_id
                   )
                 ORDER BY ib.supplier_id, roi.item_id
                """, "roi.product_id", receivingOrderId));
    }

    @Transactional
    public List<String> generateForConsumption(Long consumptionId) {
        return createBills(DEPARTMENT_CONSUMPTION, lockedSourceRows("""
                SELECT ib.supplier_id AS supplierId, DATE_FORMAT(dc.consume_time, '%Y-%m') AS settlementPeriod,
                       'department_consumption_item' AS sourceBizType, dci.item_id AS sourceBizId,
                       dci.product_id AS productId, EXISTS(SELECT 1 FROM product current_product WHERE current_product.product_id=dci.product_id AND current_product.is_high_value=1) AS catalogHighValue, dci.batch_id AS batchId, dci.trace_code_id AS traceCodeId, EXISTS(SELECT 1 FROM inventory_batch_trace_code trace WHERE trace.batch_id=ib.batch_id) AS highValueBatch,
                       dci.quantity, dci.unit_price AS unitPrice, dci.amount, dci.requisition_type AS requisitionType
                  FROM department_consumption dc
                  JOIN department_consumption_item dci ON dci.consumption_id = dc.consumption_id
                  JOIN inventory_batch ib ON ib.batch_id = dci.batch_id
                 WHERE dc.consumption_id = ? AND dc.status = 'confirmed'
                   AND (ib.settlement_mode = 'department_consumption'
                        OR (dc.related_biz_type = 'manual_high_value' AND ib.settlement_mode = 'actual_sale'))
                   AND NOT EXISTS (
                     SELECT 1 FROM settlement_bill_item sbi
                      WHERE sbi.source_biz_type = 'department_consumption_item'
                        AND sbi.source_biz_id = dci.item_id
                   )
                 ORDER BY ib.supplier_id, dci.item_id
                """, "dci.product_id", consumptionId));
    }

    @Transactional
    public List<String> generateForHighValueCharge(Long chargeId) {
        return createBills(ACTUAL_SALE, lockedSourceRows("""
                SELECT ib.supplier_id AS supplierId, DATE_FORMAT(hvc.charge_time, '%Y-%m') AS settlementPeriod,
                       'high_value_charge' AS sourceBizType, hvc.charge_id AS sourceBizId,
                       ib.product_id AS productId, ib.batch_id AS batchId, hvc.trace_code_id AS traceCodeId,
                       hvc.quantity,
                       CASE WHEN EXISTS(SELECT 1 FROM udi_trace_patient_binding pb WHERE pb.trace_code_id=hvc.trace_code_id)
                            THEN ib.batch_unit_price ELSE hvc.amount / NULLIF(hvc.quantity,0) END AS unitPrice,
                       CASE WHEN EXISTS(SELECT 1 FROM udi_trace_patient_binding pb WHERE pb.trace_code_id=hvc.trace_code_id)
                            THEN ib.batch_unit_price * hvc.quantity ELSE hvc.amount END AS amount, __REQUISITION_TYPE__ AS requisitionType
                  FROM high_value_charge hvc
                  JOIN inventory_batch_trace_code ibtc ON ibtc.trace_code_id = hvc.trace_code_id
                  JOIN inventory_batch ib ON ib.batch_id = ibtc.batch_id
                 WHERE hvc.charge_id = ? AND hvc.status = 'charged'
                   AND NOT EXISTS (SELECT 1 FROM settlement_bill_item bound
                       WHERE bound.source_biz_type='high_value_binding' AND bound.trace_code_id=hvc.trace_code_id)
                   AND ib.settlement_mode = 'actual_sale'
                   AND NOT EXISTS (
                     SELECT 1 FROM settlement_bill_item sbi
                      WHERE sbi.source_biz_type = 'high_value_charge' AND sbi.source_biz_id = hvc.charge_id
                   )
                 ORDER BY hvc.charge_id
                """.replace("__REQUISITION_TYPE__", RequisitionOriginSql.HIGH_VALUE_CHARGE_TYPE), "ib.product_id", chargeId));
    }

    /**
     * Generates only settlement details missing for an already completed business source.
     * Source rows are locked and the database source unique key remains the final concurrency guard.
     */
    @Transactional
    public Map<String, Object> generateMissing(ManualSettlementGenerationRequest request) {
        validateManualRequest(request);
        List<Object> args = new ArrayList<>();
        args.add(request.startDate());
        args.add(request.endDate().plusDays(1));
        String sql = manualSourceSql(request.settlementMode());
        if (request.supplierId() != null) {
            sql += " AND ib.supplier_id = ?";
            args.add(request.supplierId());
        }
        sql += " ORDER BY ib.supplier_id, sourceBizId";
        String productColumn = request.settlementMode() == SettlementMode.PURCHASE_IN ? "roi.product_id"
                : request.settlementMode() == SettlementMode.DEPARTMENT_CONSUMPTION ? "dci.product_id" : "ib.product_id";
        List<Map<String, Object>> candidates = lockedSourceRows(sql, productColumn, args.toArray());
        List<Map<String, Object>> missing = candidates.stream()
                .filter(row -> !truthy(row.get("alreadySettled")))
                .toList();
        List<String> settlementNos = createBills(request.settlementMode().code(), missing, "manual_generate");
        return Map.of(
                "settlementNos", settlementNos,
                "billCount", settlementNos.size(),
                "detailCount", missing.size(),
                "skippedExistingCount", candidates.size() - missing.size()
        );
    }

    /** Discover without source locks, lock sorted products, then current-read only those products' sources. */
    private List<Map<String, Object>> lockedSourceRows(String sql, String productColumn, Object... args) {
        List<Map<String, Object>> discovered = jdbcTemplate.queryForList(sql, args);
        List<Long> products = discovered.stream().map(row -> row.get("productId"))
                .filter(Number.class::isInstance).map(value -> ((Number) value).longValue()).distinct().sorted().toList();
        if (products.isEmpty()) return List.of();
        quotaPricing.lockProducts(products);
        // These literals are database-owned Long IDs, never request text. Keep concurrent new products for the next run.
        String ids = products.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        int order = sql.lastIndexOf("ORDER BY");
        String where = order < 0 ? sql : sql.substring(0, order);
        String ordering = order < 0 ? "" : sql.substring(order);
        List<Map<String, Object>> locked = jdbcTemplate.queryForList(
                where + " AND " + productColumn + " IN (" + ids + ") " + ordering + " FOR UPDATE", args);
        List<Map<String, Object>> current = new ArrayList<>();
        for (Map<String, Object> row : locked) {
            Map<String, Object> copy = new LinkedHashMap<>(row);
            List<Long> billed = jdbcTemplate.queryForList("""
                    SELECT item_id FROM settlement_bill_item
                     WHERE source_biz_type = ? AND source_biz_id = ? FOR SHARE
                    """, Long.class, row.get("sourceBizType"), row.get("sourceBizId"));
            copy.put("alreadySettled", !billed.isEmpty());
            current.add(copy);
        }
        return current;
    }

    private static void validateManualRequest(ManualSettlementGenerationRequest request) {
        if (request == null || request.settlementMode() == null
                || request.startDate() == null || request.endDate() == null) {
            throw new IllegalArgumentException("settlement mode and date range are required");
        }
        long days = ChronoUnit.DAYS.between(request.startDate(), request.endDate());
        if (days < 0) throw new IllegalArgumentException("end date must not precede start date");
        if (days > 30) throw new IllegalArgumentException("settlement date range cannot exceed 31 days");
    }

    private static String manualSourceSql(SettlementMode mode) {
        return switch (mode) {
            case PURCHASE_IN -> """
                    SELECT ib.supplier_id AS supplierId, DATE_FORMAT(ro.receive_time, '%Y-%m') AS settlementPeriod,
                           'receiving_order_item' AS sourceBizType, roi.item_id AS sourceBizId,
                           roi.product_id AS productId, EXISTS(SELECT 1 FROM product current_product WHERE current_product.product_id=roi.product_id AND current_product.is_high_value=1) AS catalogHighValue, ib.batch_id AS batchId, NULL AS traceCodeId, EXISTS(SELECT 1 FROM inventory_batch_trace_code trace WHERE trace.batch_id=ib.batch_id) AS highValueBatch,
                           roi.qualified_quantity AS quantity, ib.batch_unit_price AS unitPrice,
                           roi.qualified_quantity * ib.batch_unit_price AS amount,
                           EXISTS (SELECT 1 FROM settlement_bill_item sbi
                                    WHERE sbi.source_biz_type = 'receiving_order_item'
                                      AND sbi.source_biz_id = roi.item_id) AS alreadySettled
                      FROM receiving_order ro
                      JOIN receiving_order_item roi ON roi.receiving_order_id = ro.receiving_order_id
                      JOIN inventory_batch ib ON ib.receiving_item_id = roi.item_id
                     WHERE ro.receiving_status = 'approved' AND ib.settlement_mode = 'purchase_in'
                       AND roi.qualified_quantity > 0 AND ro.receive_time >= ? AND ro.receive_time < ?
                    """;
            case DEPARTMENT_CONSUMPTION -> """
                    SELECT ib.supplier_id AS supplierId, DATE_FORMAT(dc.consume_time, '%Y-%m') AS settlementPeriod,
                           'department_consumption_item' AS sourceBizType, dci.item_id AS sourceBizId,
                           dci.product_id AS productId, EXISTS(SELECT 1 FROM product current_product WHERE current_product.product_id=dci.product_id AND current_product.is_high_value=1) AS catalogHighValue, dci.batch_id AS batchId, dci.trace_code_id AS traceCodeId, EXISTS(SELECT 1 FROM inventory_batch_trace_code trace WHERE trace.batch_id=ib.batch_id) AS highValueBatch,
                           dci.quantity, dci.unit_price AS unitPrice, dci.amount, dci.requisition_type AS requisitionType,
                           EXISTS (SELECT 1 FROM settlement_bill_item sbi
                                    WHERE sbi.source_biz_type = 'department_consumption_item'
                                      AND sbi.source_biz_id = dci.item_id) AS alreadySettled
                      FROM department_consumption dc
                      JOIN department_consumption_item dci ON dci.consumption_id = dc.consumption_id
                      JOIN inventory_batch ib ON ib.batch_id = dci.batch_id
                     WHERE dc.status = 'confirmed'
                       AND (ib.settlement_mode = 'department_consumption'
                            OR (dc.related_biz_type = 'manual_high_value' AND ib.settlement_mode = 'actual_sale'))
                       AND dc.consume_time >= ? AND dc.consume_time < ?
                    """;
            case ACTUAL_SALE -> """
                    SELECT ib.supplier_id AS supplierId, DATE_FORMAT(hvc.charge_time, '%Y-%m') AS settlementPeriod,
                           'high_value_charge' AS sourceBizType, hvc.charge_id AS sourceBizId,
                           ib.product_id AS productId, ib.batch_id AS batchId, hvc.trace_code_id AS traceCodeId,
                           hvc.quantity, CASE WHEN EXISTS(SELECT 1 FROM udi_trace_patient_binding pb WHERE pb.trace_code_id=hvc.trace_code_id)
                            THEN ib.batch_unit_price ELSE hvc.amount / NULLIF(hvc.quantity,0) END AS unitPrice,
                           CASE WHEN EXISTS(SELECT 1 FROM udi_trace_patient_binding pb WHERE pb.trace_code_id=hvc.trace_code_id)
                            THEN ib.batch_unit_price * hvc.quantity ELSE hvc.amount END AS amount, __REQUISITION_TYPE__ AS requisitionType,
                           EXISTS (SELECT 1 FROM settlement_bill_item sbi
                                    WHERE sbi.source_biz_type = 'high_value_charge'
                                      AND sbi.source_biz_id = hvc.charge_id) AS alreadySettled
                      FROM high_value_charge hvc
                      JOIN inventory_batch_trace_code ibtc ON ibtc.trace_code_id = hvc.trace_code_id
                      JOIN inventory_batch ib ON ib.batch_id = ibtc.batch_id
                     WHERE hvc.status = 'charged'
                   AND NOT EXISTS (SELECT 1 FROM settlement_bill_item bound
                       WHERE bound.source_biz_type='high_value_binding' AND bound.trace_code_id=hvc.trace_code_id) AND ib.settlement_mode = 'actual_sale'
                       AND hvc.charge_time >= ? AND hvc.charge_time < ?
                    """.replace("__REQUISITION_TYPE__", RequisitionOriginSql.HIGH_VALUE_CHARGE_TYPE);
        };
    }

    /** Called while the product and the individual unit are locked by the binding transaction. */
    public List<String> generateForPatientBinding(long trace, long batch, long event) {
        if (!jdbcTemplate.queryForList("""
                SELECT item_id FROM settlement_bill_item WHERE trace_code_id=?
                    OR (batch_id=? AND source_biz_type='receiving_order_item') FOR UPDATE
                """,Long.class,trace,batch).isEmpty()) throw new IllegalArgumentException("实例已有结算记录，请核查");
        return createBills(ACTUAL_SALE, jdbcTemplate.queryForList("""
                SELECT ib.supplier_id supplierId,DATE_FORMAT(e.event_time,'%Y-%m') settlementPeriod,
                       'high_value_binding' sourceBizType, e.source_biz_id sourceBizId,ib.product_id productId,
                       ib.batch_id batchId, e.source_biz_id traceCodeId, 1.0000 quantity,ib.batch_unit_price unitPrice,
                       ib.batch_unit_price amount,1 highValueBatch, __ORIGIN__ requisitionType
                  FROM inventory_batch ib JOIN inventory_event e ON e.batch_id=ib.batch_id
                 WHERE ib.batch_id=? AND ib.settlement_mode='actual_sale' AND e.event_id=?
                   AND e.source_biz_type='high_value_binding' AND e.source_biz_id=?
                   AND ib.batch_unit_price IS NOT NULL AND ib.batch_unit_price>=0 FOR UPDATE
                """.replace("__ORIGIN__", RequisitionOriginSql.signedTrace("e.source_biz_id","e.event_time",
                        "delivery.destination_warehouse_id=e.warehouse_id")),batch,event,trace));
    }

    List<String> settleLoss(long lossId) {
        var rows = jdbcTemplate.queryForList("""
                SELECT b.supplier_id supplierId, DATE_FORMAT(h.loss_time,'%Y-%m') settlementPeriod,
                       'inventory_instance_loss' sourceBizType, l.line_id sourceBizId, h.product_id productId,
                       l.batch_id batchId, h.trace_code_id traceCodeId, l.quantity, l.unit_price unitPrice,
                       l.amount, IF(h.label_id IS NULL,'high_value','quota_package') goodsType,
                       (h.label_id IS NULL) highValueBatch
                  FROM inventory_instance_loss_line l JOIN inventory_instance_loss h USING(loss_id)
                  JOIN inventory_batch b ON b.batch_id=l.batch_id
                 WHERE l.loss_id=? AND l.existing_settlement_item_id IS NULL FOR UPDATE
                """, lossId);
        if (rows.isEmpty()) return List.of();
        if (rows.stream().anyMatch(row -> !(row.get("supplierId") instanceof Number)))
            throw new IllegalArgumentException("盘亏批次缺少供应商，无法补生成结算单");
        var bills = createBills("stocktaking_loss", rows);
        if (bills.isEmpty()) throw new IllegalStateException("盘亏结算未生成");
        return bills;
    }

    private List<String> createBills(String settlementPoint, List<Map<String, Object>> eligible) {
        return createBills(settlementPoint, eligible, "auto_generate");
    }

    private List<String> createBills(String settlementPoint, List<Map<String, Object>> eligible, String auditAction) {
        eligible = eligible.stream()
                .filter(row -> row.get("supplierId") instanceof Number
                        && row.get("sourceBizType") != null && row.get("sourceBizId") instanceof Number
                        && row.get("settlementPeriod") != null && !truthy(row.get("alreadySettled")))
                .toList();
        if (eligible.isEmpty()) {
            return List.of();
        }
        eligible = quotaPricing.settlementRows(settlementPoint, eligible);
        eligible = eligible.stream().map(row -> {
            Map<String, Object> normalized = new LinkedHashMap<>(row);
            normalized.put("quantity", com.hospital.spd.common.QuantityRules.positive((BigDecimal) row.get("quantity"), "结算数量"));
            normalized.put("amount", ((BigDecimal) row.get("amount")).setScale(4, java.math.RoundingMode.HALF_UP));
            return normalized;
        }).toList();
        Map<GroupKey, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        for (Map<String, Object> row : eligible) {
            GroupKey key = new GroupKey(number(row.get("supplierId")), String.valueOf(row.get("settlementPeriod")));
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
        }

        List<String> settlementNos = new ArrayList<>();
        for (Map.Entry<GroupKey, List<Map<String, Object>>> entry : groups.entrySet()) {
            BigDecimal totalAmount = entry.getValue().stream()
                    .map(row -> (BigDecimal) row.get("amount"))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            String settlementNo = support.nextNo(SETTLEMENT_BILL);
            KeyHolder keyHolder = new GeneratedKeyHolder();
            jdbcTemplate.update(connection -> {
                PreparedStatement ps = connection.prepareStatement("""
                        INSERT INTO settlement_bill (
                          settlement_no, supplier_id, settlement_period, settlement_mode, total_amount, status
                        ) VALUES (?, ?, ?, ?, ?, 'pending_confirm')
                        """, Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, settlementNo);
                ps.setLong(2, entry.getKey().supplierId());
                ps.setString(3, entry.getKey().period());
                ps.setString(4, settlementPoint);
                ps.setBigDecimal(5, totalAmount);
                return ps;
            }, keyHolder);
            Long settlementId = Objects.requireNonNull(keyHolder.getKey()).longValue();
            for (Map<String, Object> row : entry.getValue()) {
                jdbcTemplate.update("""
                        INSERT INTO settlement_bill_item (
                          settlement_id, source_biz_type, source_biz_id, product_id, batch_id, trace_code_id,
                          quantity, unit_price, amount, goods_type, requisition_type
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, settlementId, row.get("sourceBizType"), row.get("sourceBizId"), row.get("productId"),
                        row.get("batchId"), row.get("traceCodeId"), row.get("quantity"),
                        row.get("unitPrice"), row.get("amount"), snapshotGoodsType(row), row.get("requisitionType"));
            }
            if (phase3Outbox != null) phase3Outbox.captureSettlement(settlementId);
            String adverb = "manual_generate".equals(auditAction) ? "manually" : "automatically";
            support.writeAudit("settlement_bill", auditAction, settlementId, settlementNo,
                    "settlement generated " + adverb + " at " + settlementPoint);
            settlementNos.add(settlementNo);
        }
        return List.copyOf(settlementNos);
    }

    private static String snapshotGoodsType(Map<String, Object> row) {
        if ("high_value_charge".equals(row.get("sourceBizType"))) return "high_value";
        if ("quota_package".equals(row.get("goodsType"))) return "quota_package";
        if (truthy(row.get("highValueBatch"))) return "high_value";
        return truthy(row.get("catalogHighValue")) ? "unknown" : "loose";
    }

    private static Long number(Object value) {
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException("settlement source supplier is required");
        }
        return number.longValue();
    }

    private static boolean truthy(Object value) {
        if (value instanceof Boolean bool) return bool;
        if (value instanceof Number number) return number.intValue() != 0;
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private record GroupKey(Long supplierId, String period) {
    }
}
