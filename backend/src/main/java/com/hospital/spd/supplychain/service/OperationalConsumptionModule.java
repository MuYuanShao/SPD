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
        String deptName = requireText(body, "deptName");
        String warehouseName = requireText(body, "warehouseName");
        String productCode = requireText(body, "productCode");
        BigDecimal quantity = requirePositive(body, "quantity");
        Map<String, Object> destination = resolveDestination(body, deptName, warehouseName);
        Long deptId = ((Number) destination.get("deptId")).longValue();
        Long warehouseId = ((Number) destination.get("warehouseId")).longValue();
        new DepartmentRequisitionAccessService(jdbcTemplate, operatorContextProvider).requireDepartment(deptId);
        Map<String, Object> product = findProduct(productCode);
        Long productId = ((Number) product.get("productId")).longValue();
        boolean highValue = product.get("highValue") instanceof Number flag && flag.intValue() == 1;
        if (highValue && (!(body.get("uniqueCode") instanceof String code) || code.isBlank())) {
            throw new IllegalArgumentException("请先扫描高值耗材唯一码，再登记科室消耗");
        }
        var units = highValue ? highValueTraceFlowService.requireUnits(
                List.of(requireText(body, "uniqueCode")), quantity, productId, warehouseId, List.of("signed")) : List.<HighValueTraceFlowService.TraceUnit>of();
        OperatorContext operator = operatorContextProvider.current();
        String consumptionNo = support.nextNo(DEPARTMENT_CONSUMPTION);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO department_consumption (
                      consumption_no, dept_id, warehouse_id, consumption_type, related_biz_type, status, consume_by
                    ) VALUES (?, ?, ?, 'department_consumption', ?, 'confirmed', ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, consumptionNo);
            ps.setLong(2, deptId);
            ps.setLong(3, warehouseId);
            ps.setString(4, highValue ? MANUAL_HIGH_VALUE : "inventory");
            ps.setLong(5, operator.userId());
            return ps;
        }, keyHolder);
        Long consumptionId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        if (highValue) {
            BigDecimal amount = highValueTraceFlowService.consumeUnits(
                    units, consumptionId, consumptionNo, productId, warehouseId, deptName, null, null);
            RequisitionOriginSql.captureConsumption(jdbcTemplate, consumptionId);
            List<String> settlementNos = settlementPointService.generateForConsumption(consumptionId);
            return Map.of("consumptionNo", consumptionNo, "amount", amount, "settlementNos", settlementNos);
        }
        List<SupplyChainSupport.InventoryDeduction> deductions = support.consumeAvailableFifo(
                warehouseId, ((Number) product.get("productId")).longValue(), quantity,
                "department_consumption_out", "department_consumption", consumptionId,
                "department consumption confirmed");
        BigDecimal amount = BigDecimal.ZERO;
        for (SupplyChainSupport.InventoryDeduction deduction : deductions) {
            BigDecimal itemAmount = deduction.quantity().multiply(deduction.unitPrice());
            jdbcTemplate.update("""
                    INSERT INTO department_consumption_item (
                      consumption_id, product_id, batch_id, quantity, unit_price, amount, inventory_issue_event_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, consumptionId, product.get("productId"), deduction.batchId(), deduction.quantity(),
                    deduction.unitPrice(), itemAmount, deduction.eventId());
            amount = amount.add(itemAmount);
        }
        RequisitionOriginSql.captureConsumption(jdbcTemplate, consumptionId);
        settlementPointService.generateForConsumption(consumptionId);
        return Map.of("consumptionNo", consumptionNo, "amount", amount);
    }

    @Transactional
    public Map<String, Object> reverseConsumption(String consumptionNo) {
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
                       related_biz_type AS relatedBizType, related_biz_id AS relatedBizId
                  FROM department_consumption
                 WHERE consumption_no = ?
                 FOR UPDATE
                """, consumptionNo);
        } catch (EmptyResultDataAccessException e) {
            throw new IllegalArgumentException("原消耗单不存在，请刷新后重新选择");
        }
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
        // Lock all related bills before inspecting status; a concurrent confirmation must serialize here.
        List<Map<String, Object>> settlements = jdbcTemplate.queryForList("""
                SELECT sb.settlement_id AS settlementId, sb.status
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
        if (settlements.stream().anyMatch(row -> "confirmed".equals(row.get("status")))) {
            throw new IllegalArgumentException("该消耗已确认结算，不能直接反消耗。请联系财务核对原结算单并处理");
        }
        for (Map<String, Object> bill : settlements) {
            List<Long> invoices = jdbcTemplate.queryForList("SELECT invoice_id FROM supplier_invoice WHERE settlement_id = ? FOR UPDATE", Long.class, bill.get("settlementId"));
            if (!invoices.isEmpty()) throw new IllegalArgumentException("该消耗结算单已关联发票，不能直接反消耗。请联系财务核对关联发票和结算单并处理");
        }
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
                       requisition_type AS requisitionType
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
        for (Map<String, Object> item : items) {
            BigDecimal quantity = (BigDecimal) item.get("quantity");
            long productId = ((Number) item.get("productId")).longValue();
            long batchId = ((Number) item.get("batchId")).longValue();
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
            if ((quotaPackage || manualHighValue) && traceId != null) {
                support.linkInventoryEventTraceCodes(eventId,
                        List.of(new InventoryEventCommand.TraceLink(traceId, manualHighValue ? "high_value_unit" : "quota_package", quantity)));
            }
        }
        int updated = jdbcTemplate.update("UPDATE department_consumption SET status = 'reversed' WHERE consumption_no = ? AND status = 'confirmed'", consumptionNo);
        if (updated != 1) {
            throw new IllegalArgumentException("消耗记录已被处理，请刷新后重试");
        }
        String reverseNo = support.nextNo(CONSUMPTION_RED_FLUSH);
        jdbcTemplate.update("""
                INSERT INTO consumption_red_flush (flush_no, source_consumption_no, flush_type, status, remark)
                VALUES (?, ?, 'reverse_consumption', 'approved', 'reverse consumption red flush')
                """, reverseNo, consumptionNo);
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
                       w.warehouse_name AS warehouseName, w.warehouse_id AS warehouseId, w.dept_id AS deptId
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
            appendConsumptionQuantities(row);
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
            appendConsumptionQuantities(row);
            return row;
        }

        throw new IllegalArgumentException("未找到该定数包码/UDI/唯一码对应的商品");
    }

    /**
     * 追加「已消耗数量」与「还可消耗数量」。
     *
     * 【口径】
     *   已消耗数量 = 该商品在该库房**已确认、尚未反消耗**的消耗明细数量之和
     *                （status = 'confirmed'；被反消耗的单 status = 'reversed'，
     *                其数量已退回库存，因此不再计入已消耗）。
     *   还可消耗数量 = 该商品在该库房的库存可用量（inventory_balance.available_qty 之和）。
     *
     * 【为什么放在 resolve 里】
     *   登记消耗前，用户需要先看到「还剩多少可以消耗」，
     *   否则只能登记失败后才知道数量不对。数量必须来自真实账本，
     *   不能由前端根据已登记数据自行推算。
     */
    private void appendConsumptionQuantities(Map<String, Object> row) {
        String productCode = row.get("productCode") == null ? null : String.valueOf(row.get("productCode"));
        if (productCode == null || productCode.isBlank()) return;
        Long warehouseId = row.get("warehouseId") instanceof Number id ? id.longValue() : null;
        Long deptId = row.get("deptId") instanceof Number id ? id.longValue() : null;

        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new java.util.ArrayList<>();
        where.append(" AND dci.product_id = (SELECT product_id FROM product WHERE product_code = ? AND deleted = 0 LIMIT 1)");
        args.add(productCode);
        if (warehouseId != null) {
            where.append(" AND dc.warehouse_id = ?");
            args.add(warehouseId);
        } else if (deptId != null) {
            where.append(" AND dc.dept_id = ?");
            args.add(deptId);
        }
        BigDecimal consumed = jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(dci.quantity), 0)
                  FROM department_consumption dc
                  JOIN department_consumption_item dci ON dci.consumption_id = dc.consumption_id
                """ + where + " AND dc.status = 'confirmed'", BigDecimal.class, args.toArray());

        StringBuilder balanceWhere = new StringBuilder(" WHERE bal.product_id = (SELECT product_id FROM product WHERE product_code = ? AND deleted = 0 LIMIT 1)");
        List<Object> balanceArgs = new java.util.ArrayList<>();
        balanceArgs.add(productCode);
        if (warehouseId != null) {
            balanceWhere.append(" AND bal.warehouse_id = ?");
            balanceArgs.add(warehouseId);
        }
        BigDecimal available = jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(bal.available_qty), 0)
                  FROM inventory_balance bal
                """ + balanceWhere, BigDecimal.class, balanceArgs.toArray());

        row.put("consumedQty", consumed == null ? BigDecimal.ZERO : consumed);
        row.put("availableQty", available == null ? BigDecimal.ZERO : available);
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
                SELECT w.warehouse_id AS warehouseId, d.dept_id AS deptId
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
