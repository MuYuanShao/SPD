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
    public static final String DEPARTMENT_RECEIPT = "department_receipt";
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
        List<String> bills = new ArrayList<>(createBills(PURCHASE_IN, lockedSourceRows("""
                SELECT ib.supplier_id AS supplierId, DATE_FORMAT(ro.receive_time, '%Y-%m') AS settlementPeriod,
                       'receiving_order_item' AS sourceBizType, roi.item_id AS sourceBizId, ro.warehouse_id AS triggerWarehouse,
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
                """, "roi.product_id", receivingOrderId)));
        // Direct department receipts are posted through the primary warehouse and a transfer.
        bills.addAll(departmentReceipts("receiving_order", receivingOrderId));
        return List.copyOf(bills);
    }

    // An individual signed stock movement, not an order or a whole batch, is the billing identity.
    private static final String RECEIPTS = """
            SELECT ib.supplier_id AS supplierId, DATE_FORMAT(e.event_time,'%Y-%m') AS settlementPeriod,
                   'department_receipt' AS sourceBizType, e.event_id AS sourceBizId, e.warehouse_id AS triggerWarehouse,
                   ib.product_id AS productId, ib.batch_id AS batchId, d.requisition_type AS requisitionType,
                   e.qty_change AS quantity, ib.batch_unit_price AS unitPrice,
                   e.qty_change * ib.batch_unit_price AS amount
              FROM inventory_event e
              JOIN inventory_batch ib ON ib.batch_id=e.batch_id AND ib.product_id=e.product_id
              JOIN warehouse w ON w.warehouse_id=e.warehouse_id
              LEFT JOIN spd_delivery_order d ON e.source_biz_type='spd_delivery_order' AND d.delivery_id=e.source_biz_id
             WHERE ib.ownership_type='consignment' AND ib.settlement_mode IN ('department_receipt','department_consumption')
               AND e.qty_change>0
               AND (w.warehouse_type LIKE '%二级%' OR w.warehouse_type LIKE '%科室库%')
               AND w.warehouse_type NOT LIKE '%三级%'
               AND ((e.source_biz_type='spd_delivery_order' AND e.event_type='delivery_sign_in' AND d.status='signed')
                 OR (e.source_biz_type='receiving_order' AND e.event_type='warehouse_transfer_in'
                     AND ib.receiving_order_id=e.source_biz_id))
            """;

    @Transactional
    public List<String> generateForSignedLooseDelivery(Long deliveryId) {
        return departmentReceipts("spd_delivery_order", deliveryId);
    }

    private List<String> departmentReceipts(String source, Long id) {
        var rows = lockedSourceRows(RECEIPTS + " AND e.source_biz_type=? AND e.source_biz_id=? ORDER BY e.event_id",
                "ib.product_id", source, id);
        return createBills(DEPARTMENT_RECEIPT, rows);
    }

    @Transactional
    public List<String> generateForConsumption(Long consumptionId) {
        return createBills(DEPARTMENT_CONSUMPTION, lockedSourceRows("""
                SELECT ib.supplier_id AS supplierId, DATE_FORMAT(dc.consume_time, '%Y-%m') AS settlementPeriod,
                       'department_consumption_item' AS sourceBizType, dci.item_id AS sourceBizId, dc.warehouse_id AS triggerWarehouse,
                       dci.product_id AS productId, EXISTS(SELECT 1 FROM product current_product WHERE current_product.product_id=dci.product_id AND current_product.is_high_value=1) AS catalogHighValue, dci.batch_id AS batchId, dci.trace_code_id AS traceCodeId, EXISTS(SELECT 1 FROM inventory_batch_trace_code trace WHERE trace.batch_id=ib.batch_id) AS highValueBatch,
                       dci.quantity-COALESCE(peer.paid,0) AS quantity, dci.unit_price AS unitPrice,
                       dci.amount-COALESCE(peer.paid,0)*dci.unit_price AS amount, dci.requisition_type AS requisitionType
                  FROM department_consumption dc
                  JOIN department_consumption_item_net dci ON dci.consumption_id = dc.consumption_id
                  JOIN inventory_batch ib ON ib.batch_id = dci.batch_id
                  LEFT JOIN peer_consumption_share peer ON peer.item_id=dci.item_id
                 WHERE dc.consumption_id = ? AND dc.status = 'confirmed'
                   AND ((peer.item_id IS NOT NULL AND peer.paid<dci.quantity)
                        OR (ib.settlement_mode = 'department_consumption' AND ib.ownership_type <> 'consignment')
                        OR (ib.ownership_type='consignment' AND dc.related_biz_type='quota_package_label'
                            AND ib.settlement_mode IN ('department_consumption','department_receipt'))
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
                       (SELECT ev.warehouse_id FROM inventory_event ev WHERE ev.source_biz_type='high_value_charge'
                         AND ev.source_biz_id=hvc.charge_id AND ev.batch_id=ib.batch_id
                         AND ev.event_type='high_value_billing_deduct' ORDER BY ev.event_id DESC LIMIT 1) AS triggerWarehouse,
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
                       WHERE bound.source_biz_type='high_value_binding' AND bound.trace_code_id=hvc.trace_code_id AND NOT EXISTS (SELECT 1 FROM his_refund hr WHERE hr.original_item_id=bound.item_id))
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
            case DEPARTMENT_RECEIPT -> RECEIPTS + " AND e.event_time >= ? AND e.event_time < ? ";
            case PURCHASE_IN -> """
                    SELECT ib.supplier_id AS supplierId, DATE_FORMAT(ro.receive_time, '%Y-%m') AS settlementPeriod,
                           'receiving_order_item' AS sourceBizType, roi.item_id AS sourceBizId, ro.warehouse_id AS triggerWarehouse,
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
                           'department_consumption_item' AS sourceBizType, dci.item_id AS sourceBizId, dc.warehouse_id AS triggerWarehouse,
                           dci.product_id AS productId, EXISTS(SELECT 1 FROM product current_product WHERE current_product.product_id=dci.product_id AND current_product.is_high_value=1) AS catalogHighValue, dci.batch_id AS batchId, dci.trace_code_id AS traceCodeId, EXISTS(SELECT 1 FROM inventory_batch_trace_code trace WHERE trace.batch_id=ib.batch_id) AS highValueBatch,
                           dci.quantity-COALESCE(peer.paid,0) AS quantity, dci.unit_price AS unitPrice,
                       dci.amount-COALESCE(peer.paid,0)*dci.unit_price AS amount, dci.requisition_type AS requisitionType,
                           EXISTS (SELECT 1 FROM settlement_bill_item sbi
                                    WHERE sbi.source_biz_type = 'department_consumption_item'
                                      AND sbi.source_biz_id = dci.item_id) AS alreadySettled
                      FROM department_consumption dc
                      JOIN department_consumption_item_net dci ON dci.consumption_id = dc.consumption_id
                      JOIN inventory_batch ib ON ib.batch_id = dci.batch_id
                  LEFT JOIN peer_consumption_share peer ON peer.item_id=dci.item_id
                     WHERE dc.status = 'confirmed'
                       AND ((peer.item_id IS NOT NULL AND peer.paid<dci.quantity)
                        OR (ib.settlement_mode = 'department_consumption' AND ib.ownership_type <> 'consignment')
                            OR (ib.ownership_type='consignment' AND dc.related_biz_type='quota_package_label'
                                AND ib.settlement_mode IN ('department_consumption','department_receipt'))
                            OR (dc.related_biz_type = 'manual_high_value' AND ib.settlement_mode = 'actual_sale'))
                       AND dc.consume_time >= ? AND dc.consume_time < ?
                    """;
            case ACTUAL_SALE -> """
                    SELECT ib.supplier_id AS supplierId, DATE_FORMAT(hvc.charge_time, '%Y-%m') AS settlementPeriod,
                           'high_value_charge' AS sourceBizType, hvc.charge_id AS sourceBizId,
                       (SELECT ev.warehouse_id FROM inventory_event ev WHERE ev.source_biz_type='high_value_charge'
                         AND ev.source_biz_id=hvc.charge_id AND ev.batch_id=ib.batch_id
                         AND ev.event_type='high_value_billing_deduct' ORDER BY ev.event_id DESC LIMIT 1) AS triggerWarehouse,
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
                       WHERE bound.source_biz_type='high_value_binding' AND bound.trace_code_id=hvc.trace_code_id AND NOT EXISTS (SELECT 1 FROM his_refund hr WHERE hr.original_item_id=bound.item_id)) AND ib.settlement_mode = 'actual_sale'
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
                       'high_value_binding' sourceBizType,e.warehouse_id triggerWarehouse, e.source_biz_id sourceBizId,ib.product_id productId,
                       ib.batch_id batchId, e.source_biz_id traceCodeId, 1.0000 quantity,ib.batch_unit_price unitPrice,
                       ib.batch_unit_price amount,1 highValueBatch, __ORIGIN__ requisitionType
                  FROM inventory_batch ib JOIN inventory_event e ON e.batch_id=ib.batch_id
                 WHERE ib.batch_id=? AND ib.settlement_mode='actual_sale' AND e.event_id=?
                   AND e.source_biz_type='high_value_binding' AND e.source_biz_id=?
                   AND ib.batch_unit_price IS NOT NULL AND ib.batch_unit_price>=0 FOR UPDATE
                """.replace("__ORIGIN__", RequisitionOriginSql.signedTrace("e.source_biz_id","e.event_time",
                        "delivery.destination_warehouse_id=e.warehouse_id")),batch,event,trace));
    }

    void settleCount(long sheet) {
        var events=jdbcTemplate.queryForList("""
            SELECT e.event_id eventId,e.warehouse_id triggerWarehouse,e.product_id productId,e.batch_id batchId,
                   b.supplier_id supplierId,b.batch_unit_price unitPrice,DATE_FORMAT(NOW(),'%Y-%m') settlementPeriod,
                   i.responsibility,-e.qty_change lost,e.location_id locationId
              FROM inventory_event e JOIN inventory_batch b ON b.batch_id=e.batch_id
              JOIN inventory_stocktaking_item i ON i.stocktaking_id=e.source_biz_id AND i.product_id=e.product_id
                    AND (i.batch_id IS NULL OR i.batch_id=e.batch_id)
             WHERE e.source_biz_type='inventory_stocktaking' AND e.source_biz_id=? AND e.event_type='stocktaking_loss'
               AND b.ownership_type='consignment' AND e.qty_change<0 ORDER BY e.event_id FOR UPDATE
            """,sheet);
        List<Map<String,Object>> due=new java.util.ArrayList<>();
        for (var e:events) {
            BigDecimal lost=(BigDecimal)e.get("lost");
            BigDecimal paid=jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(qty),0) FROM loose_settled_delta
                 WHERE warehouse_id=? AND batch_id=? AND location_id <=> ?
                """,BigDecimal.class,e.get("triggerWarehouse"),e.get("batchId"),e.get("locationId")).max(BigDecimal.ZERO).min(lost);
            jdbcTemplate.update("INSERT INTO loose_settled_issue(event_id,settled_qty) VALUES (?,?)",e.get("eventId"),paid);
            BigDecimal qty=lost.subtract(paid);
            if (qty.signum()==0 || "supplier".equals(e.get("responsibility"))) continue;
            if (!List.of("hospital","department").contains(java.util.Objects.toString(e.get("responsibility"),"")))
                throw new IllegalArgumentException("未结算寄售盘亏必须明确责任方");
            if (e.get("supplierId")==null || !(e.get("unitPrice") instanceof BigDecimal price))
                throw new IllegalArgumentException("盘亏批次缺少供应商或单价");
            e.put("sourceBizType","stocktaking_loss");
            e.put("sourceBizId",e.get("eventId"));
            e.put("quantity",qty);
            e.put("amount",qty.multiply(price));
            due.add(e);
        }
        if (!due.isEmpty() && createBills("stocktaking_loss",due).isEmpty())
            throw new IllegalStateException("散货盘亏结算未生成");
    }

    List<String> settleLoss(long lossId) {
        var rows = jdbcTemplate.queryForList("""
                SELECT b.supplier_id supplierId, DATE_FORMAT(h.loss_time,'%Y-%m') settlementPeriod,
                       'inventory_instance_loss' sourceBizType,h.warehouse_id triggerWarehouse, l.line_id sourceBizId, h.product_id productId,
                       l.batch_id batchId, h.trace_code_id traceCodeId, l.quantity, l.unit_price unitPrice,
                       l.amount, IF(h.label_id IS NULL,'high_value','quota_package') goodsType,
                       (h.label_id IS NULL) highValueBatch
                  FROM inventory_instance_loss_line l JOIN inventory_instance_loss h USING(loss_id)
                  JOIN inventory_batch b ON b.batch_id=l.batch_id
                 WHERE l.loss_id=? AND (h.responsibility IS NULL OR h.responsibility<>'supplier') AND l.existing_settlement_item_id IS NULL FOR UPDATE
                """, lossId);
        if (rows.isEmpty()) return List.of();
        if (rows.stream().anyMatch(row -> !(row.get("supplierId") instanceof Number)))
            throw new IllegalArgumentException("盘亏批次缺少供应商，无法补生成结算单");
        var bills = createBills("stocktaking_loss", rows);
        if (bills.isEmpty()) throw new IllegalStateException("盘亏结算未生成");
        return bills;
    }

    void reagent(long bottle) {
        var eligible=jdbcTemplate.queryForList("""
                SELECT ib.supplier_id supplierId,DATE_FORMAT(CURRENT_DATE,'%Y-%m') settlementPeriod,
                       'reagent_bottle' sourceBizType,r.bottle_id sourceBizId,r.warehouse_id triggerWarehouse,
                       ib.product_id productId,ib.batch_id batchId,CAST(1 AS DECIMAL(18,4)) quantity,
                       ib.batch_unit_price unitPrice,ib.batch_unit_price amount
                  FROM reagent_bottle r JOIN inventory_batch ib ON ib.batch_id=r.batch_id
                 WHERE r.bottle_id=? AND ib.settlement_mode='reagent' AND ib.ownership_type='consignment'
                   AND ib.supplier_id IS NOT NULL FOR UPDATE
                """,bottle);
        if (eligible.size()!=1 || createBills("reagent",eligible).isEmpty())
            throw new IllegalArgumentException("请核对试剂批次、供应商及寄售属性");
    }

    private List<String> createBills(String settlementPoint, List<Map<String, Object>> eligible) {
        return createBills(settlementPoint, eligible, "auto_generate");
    }

    private List<String> createBills(String settlementPoint, List<Map<String, Object>> eligible, String auditAction) {
        if (DEPARTMENT_RECEIPT.equals(settlementPoint) && eligible.stream().anyMatch(row ->
                !(row.get("supplierId") instanceof Number) || !(row.get("unitPrice") instanceof BigDecimal price)
                        || price.signum() < 0)) {
            throw new IllegalArgumentException("科室签收批次缺少供应商或有效结算单价");
        }
        eligible = eligible.stream()
                .filter(row -> row.get("supplierId") instanceof Number
                        && row.get("sourceBizType") != null && row.get("sourceBizId") instanceof Number
                        && row.get("settlementPeriod") != null && !truthy(row.get("alreadySettled")))
                .toList();
        if (eligible.isEmpty()) {
            return List.of();
        }
        if (ACTUAL_SALE.equals(settlementPoint) || DEPARTMENT_CONSUMPTION.equals(settlementPoint)) {
            var batches = eligible.stream().map(row -> row.get("batchId")).filter(Number.class::isInstance)
                    .map(value -> ((Number)value).longValue()).distinct().toList();
            if (!batches.isEmpty()) {
                String marks = String.join(",", java.util.Collections.nCopies(batches.size(), "?"));
                var inherited = new java.util.HashSet<>(jdbcTemplate.queryForList("""
                        SELECT x.replacement_batch_id FROM free_exchange x
                          JOIN settlement_bill_item i ON i.item_id=x.original_item_id
                         WHERE x.trace_code_id IS NOT NULL AND x.replacement_batch_id IN (%s)
                           AND NOT EXISTS (SELECT 1 FROM his_refund r WHERE r.original_item_id=i.item_id)
                         FOR SHARE
                        """.formatted(marks), Long.class, batches.toArray()));
                eligible = eligible.stream().filter(row -> !(row.get("batchId") instanceof Number batch)
                        || !inherited.contains(batch.longValue())).toList();
                if (eligible.isEmpty()) return List.of();
            }
        }
        eligible = quotaPricing.settlementRows(settlementPoint, eligible);
        eligible = eligible.stream().map(row -> {
            Map<String, Object> normalized = new LinkedHashMap<>(row);
            normalized.put("quantity", com.hospital.spd.common.QuantityRules.positive((BigDecimal) row.get("quantity"), "结算数量"));
            normalized.put("amount", ((BigDecimal) row.get("amount")).setScale(2, java.math.RoundingMode.HALF_UP));
            return normalized;
        }).toList();
        var options = jdbcTemplate.queryForList("""
                SELECT config_key,JSON_UNQUOTE(config_value) setting FROM system_config
                 WHERE config_type='parameter' AND scope_type='global' AND scope_id='default'
                   AND config_key IN ('settlement.campus_basis','settlement.campus_grouping')
                   AND deleted=0 AND status=1 AND effective_time<=NOW()
                   AND (expire_time IS NULL OR expire_time>NOW()) FOR SHARE
                """);
        String basis = "receipt";
        boolean separate = false;
        for (var option : options) {
            if ("settlement.campus_basis".equals(option.get("config_key"))) basis = (String)option.get("setting");
            else separate = "campus".equals(option.get("setting"));
        }
        var campuses = new java.util.HashMap<Long,String>();
        boolean trigger = "trigger".equals(basis);
        var ids = new java.util.TreeSet<Long>();
        for (var row : eligible) {
            if (campusKey(row,trigger) instanceof Number id) ids.add(id.longValue());
        }
        if (!ids.isEmpty()) {
            String sql = switch (basis) {
                case "trigger" -> "SELECT warehouse_id id, campus_name campus FROM warehouse WHERE warehouse_id";
                case "purchase" -> "SELECT batch_id id, purchase_campus campus FROM settlement_batch_campus WHERE batch_id";
                case "receipt" -> "SELECT batch_id id, receipt_campus campus FROM settlement_batch_campus WHERE batch_id";
                default -> throw new IllegalArgumentException("结算院区归属配置无效");
            };
            String placeholders = String.join(",",java.util.Collections.nCopies(ids.size(),"?"));
            for (var info : jdbcTemplate.queryForList(sql+" IN ("+placeholders+")",ids.toArray())) {
                String campus = Objects.toString(info.get("campus"),"").trim();
                if (!campus.isEmpty()) campuses.put(number(info.get("id")),campus);
            }
        }
        Map<GroupKey, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        for (Map<String, Object> row : eligible) {
            Object keyId = campusKey(row,trigger);
            String campus = keyId instanceof Number n ? campuses.getOrDefault(n.longValue(),"未归属") : "未归属";
            row.put("settlementCampus",campus);
            GroupKey key = new GroupKey(number(row.get("supplierId")), String.valueOf(row.get("settlementPeriod")),
                    separate ? campus : null);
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
                          quantity, unit_price, amount, goods_type, requisition_type,attribution_basis,settlement_campus
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, settlementId, row.get("sourceBizType"), row.get("sourceBizId"), row.get("productId"),
                        row.get("batchId"), row.get("traceCodeId"), row.get("quantity"),
                        row.get("unitPrice"), row.get("amount"), snapshotGoodsType(row), row.get("requisitionType"),basis,row.get("settlementCampus"));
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

    private static Object campusKey(Map<String,Object> row, boolean trigger) {
        return row.get(trigger ? "triggerWarehouse" : "batchId");
    }

    private record GroupKey(Long supplierId, String period, String campus) {
    }
}
