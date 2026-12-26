package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.common.service.InventoryEventService;
import com.hospital.spd.supplychain.BatchPriceAdjustmentRequest;
import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.system.service.ApprovalFlowGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static com.hospital.spd.common.service.DocumentKind.BATCH_PRICE_ADJUSTMENT;

/** Owns batch-price changes and their immutable inventory valuation events. */
@Service
public class BatchPriceAdjustmentService {

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final OperatorContextProvider operatorContextProvider;
    private final ApprovalFlowGuard approvalFlowGuard;
    private final InventoryEventService inventoryEventService;
    private final AuditLogService auditLogService;
    private final QuotaPackagePricingService quotaPricing;

    public BatchPriceAdjustmentService(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                                       OperatorContextProvider operatorContextProvider,
                                       ApprovalFlowGuard approvalFlowGuard,
                                       InventoryEventService inventoryEventService,
                                       AuditLogService auditLogService) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.operatorContextProvider = operatorContextProvider;
        this.approvalFlowGuard = approvalFlowGuard;
        this.inventoryEventService = inventoryEventService;
        this.auditLogService = auditLogService;
        this.quotaPricing = new QuotaPackagePricingService(jdbcTemplate);
    }

    // 调价改变整个批次，只有全部持仓库房均在授权范围内时才能处理。
    private String visibleBatch(String batchColumn, List<Object> args) {
        if (operatorContextProvider.current().canViewAllData()) return "";
        StringBuilder scope = new StringBuilder(" WHERE w.warehouse_id = bal.warehouse_id");
        new com.hospital.spd.common.DataScopeService(operatorContextProvider)
                .appendScope(scope, args, "w.dept_id", null);
        return " WHERE EXISTS (SELECT 1 FROM inventory_balance bal WHERE bal.batch_id = " + batchColumn
                + ") AND NOT EXISTS (SELECT 1 FROM inventory_balance bal WHERE bal.batch_id = " + batchColumn
                + " AND NOT EXISTS (SELECT 1 FROM warehouse w" + scope + "))";
    }

    private void requireBatchScope(Object batchId) {
        if (operatorContextProvider.current().canViewAllData()) return;
        List<Object> args = new java.util.ArrayList<>();
        String where = visibleBatch("ib.batch_id", args);
        args.add(batchId);
        if (jdbcTemplate.queryForList("SELECT ib.batch_id FROM inventory_batch ib" + where
                + " AND ib.batch_id = ?", Long.class, args.toArray()).size() != 1)
            throw new org.springframework.security.access.AccessDeniedException("无权调整该批次全部库房的价格");
    }

    public record ImportLine(String systemBatchNo, BigDecimal newUnitPrice, String reason,
                             @com.fasterxml.jackson.annotation.JsonFormat(shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
                             BigDecimal oldUnitPrice, BigDecimal affectedQty) {}

    @Transactional(readOnly = true)
    public List<ImportLine> preview(List<ImportLine> lines) {
        return inspect(lines, false);
    }

    private List<ImportLine> inspect(List<ImportLine> lines, boolean lock) {
        if (lines == null || lines.isEmpty() || lines.size() > 100)
            throw new IllegalArgumentException("每次请导入 1 至 100 个批次");
        var seen = new java.util.HashSet<Object>();
        var result = new java.util.ArrayList<ImportLine>();
        for (ImportLine line : lines) {
            if (line == null) throw new IllegalArgumentException("调价明细不能为空");
            var request = new BatchPriceAdjustmentRequest(line.systemBatchNo(), line.newUnitPrice(), line.reason());
            var batch = loadBatch(request, lock);
            Object id = batch.get("batchId");
            if (!seen.add(id)) throw new IllegalArgumentException("重复批次：" + line.systemBatchNo());
            BigDecimal old = (BigDecimal) batch.get("oldUnitPrice");
            BigDecimal qty = balance(id);
            if (lock && (line.oldUnitPrice() == null || line.affectedQty() == null ||
                    old.compareTo(line.oldUnitPrice()) != 0 || qty.compareTo(line.affectedQty()) != 0))
                throw new IllegalArgumentException("价格或库存已变化，请重新预览");
            if (lock && !jdbcTemplate.queryForList(
                    "SELECT adjustment_id FROM batch_price_adjustment WHERE batch_id=? AND status='draft' FOR UPDATE",
                    Long.class, id).isEmpty())
                throw new IllegalArgumentException("批次已有调价草稿：" + line.systemBatchNo());
            result.add(new ImportLine(line.systemBatchNo().trim(), line.newUnitPrice(), line.reason(), old, qty));
        }
        return result;
    }

    @Transactional
    public List<Map<String, Object>> importDrafts(List<ImportLine> lines) {
        return inspect(lines, true).stream().map(line -> create(new BatchPriceAdjustmentRequest(
                line.systemBatchNo(), line.newUnitPrice(), line.reason()))).toList();
    }

    private Map<String,Object> loadBatch(BatchPriceAdjustmentRequest request, boolean lock) {
        if (request.systemBatchNo() == null || request.systemBatchNo().isBlank()) {
            throw new IllegalArgumentException("系统批次号不能为空");
        }
        if (request.newUnitPrice() == null || request.newUnitPrice().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("新批次单价必须大于 0");
        }
        if (request.newUnitPrice().scale() > 6 || request.newUnitPrice().precision() - request.newUnitPrice().scale() > 14)
            throw new IllegalArgumentException("单价最多 14 位整数和 6 位小数");
        if (request.reason() != null && request.reason().length() > 500)
            throw new IllegalArgumentException("调价原因不能超过 500 字");
        Map<String, Object> batch;
        try {
            batch = jdbcTemplate.queryForMap("""
                SELECT batch_id AS batchId, system_batch_no AS systemBatchNo,
                       batch_unit_price AS oldUnitPrice
                  FROM inventory_batch
                 WHERE system_batch_no = ?
                """ + (lock ? " FOR UPDATE" : ""), request.systemBatchNo().trim());
        } catch (org.springframework.dao.EmptyResultDataAccessException ex) {
            throw new IllegalArgumentException("未找到系统批次：" + request.systemBatchNo());
        }
        requireBatchScope(batch.get("batchId"));
        if (lock) jdbcTemplate.queryForList("SELECT balance_id FROM inventory_balance WHERE batch_id = ? FOR UPDATE",
                Long.class, batch.get("batchId"));
        return batch;
    }

    private BigDecimal balance(Object batchId) {
        return jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(available_qty + locked_qty + in_transit_qty + isolated_qty), 0) FROM inventory_balance WHERE batch_id = ?",
                BigDecimal.class, batchId);
    }

    @Transactional
    public Map<String, Object> create(BatchPriceAdjustmentRequest request) {
        var batch = loadBatch(request, false);
        BigDecimal affectedQty = balance(batch.get("batchId"));
        String adjustmentNo = support.nextNo(BATCH_PRICE_ADJUSTMENT);
        jdbcTemplate.update("""
                INSERT INTO batch_price_adjustment (
                  adjustment_no, batch_id, old_unit_price, new_unit_price, affected_qty, reason, status
                ) VALUES (?, ?, ?, ?, ?, ?, 'draft')
                """, adjustmentNo, batch.get("batchId"), batch.get("oldUnitPrice"), request.newUnitPrice(),
                affectedQty, text(request.reason()));
        Long adjustmentId = jdbcTemplate.queryForObject(
                "SELECT adjustment_id FROM batch_price_adjustment WHERE adjustment_no = ?", Long.class, adjustmentNo);
        auditLogService.record("batch_price_adjustment", "create", adjustmentId, adjustmentNo, "创建批次调价单");
        return Map.of("adjustmentNo", adjustmentNo, "affectedQty", affectedQty);
    }

    @Transactional
    public Map<String, Object> approve(String adjustmentNo) {
        OperatorContext operator = operatorContextProvider.current();
        Map<String, Object> adjustment = jdbcTemplate.queryForMap("""
                SELECT adjustment_id AS adjustmentId, batch_id AS batchId,
                       old_unit_price AS oldUnitPrice, new_unit_price AS newUnitPrice, reason, status
                  FROM batch_price_adjustment
                 WHERE adjustment_no = ?
                 FOR UPDATE
                """, adjustmentNo);
        requireBatchScope(adjustment.get("batchId"));
        if (!"draft".equals(String.valueOf(adjustment.get("status")))) {
            throw new IllegalArgumentException("调价单已处理");
        }
        if (!approvalFlowGuard.recordDecision("batch-price-adjustment", "price-adjustment-approval", adjustmentNo, null, null, true))
            return Map.of("adjustmentNo", adjustmentNo, "status", "draft", "approvalRecorded", true);
        Long batchId = ((Number) adjustment.get("batchId")).longValue();
        Long productId = jdbcTemplate.queryForObject("SELECT product_id FROM inventory_batch WHERE batch_id = ?", Long.class, batchId);
        if (productId == null) throw new IllegalArgumentException("批次未关联商品");
        quotaPricing.lockProducts(List.of(productId));
        BigDecimal currentPrice = jdbcTemplate.queryForObject(
                "SELECT batch_unit_price FROM inventory_batch WHERE batch_id = ? FOR UPDATE",
                BigDecimal.class, batchId);
        if (currentPrice == null || currentPrice.compareTo((BigDecimal) adjustment.get("oldUnitPrice")) != 0) {
            throw new IllegalArgumentException("批次价格已变化，请重新创建调价申请");
        }
        jdbcTemplate.queryForList("SELECT balance_id FROM inventory_balance WHERE batch_id = ? FOR UPDATE", batchId);
        BigDecimal oldPrice = (BigDecimal) adjustment.get("oldUnitPrice");
        BigDecimal newPrice = (BigDecimal) adjustment.get("newUnitPrice");
        jdbcTemplate.update("UPDATE inventory_batch SET batch_unit_price = ? WHERE batch_id = ?", newPrice, batchId);
        int affectedPackages = quotaPricing.refreshAfterBatchAdjustment(batchId, productId);
        Long adjustmentId = ((Number) adjustment.get("adjustmentId")).longValue();
        jdbcTemplate.update("""
                UPDATE batch_price_adjustment SET affected_qty = (
                  SELECT COALESCE(SUM(available_qty + locked_qty + in_transit_qty + isolated_qty), 0)
                    FROM inventory_balance WHERE batch_id = ?
                ) WHERE adjustment_id = ?
                """, batchId, adjustmentId);
        List<Long> eventIds = inventoryEventService.recordValuationEvents(adjustmentId, batchId, oldPrice, newPrice,
                "批次调价：" + adjustmentNo);
        int updated = jdbcTemplate.update("UPDATE batch_price_adjustment SET status = 'approved', approve_time = NOW(), approve_by = ? WHERE adjustment_id = ? AND status = 'draft'",
                operator.userId(), adjustmentId);
        if (updated != 1) throw new IllegalArgumentException("调价单已处理");
        auditLogService.record("batch_price_adjustment", "approve", adjustmentId, adjustmentNo,
                "批次调价审批通过，生成价值流水 " + eventIds.size() + " 条，更新未结算定数包 " + affectedPackages + " 个");
        return Map.of("adjustmentNo", adjustmentNo, "status", "approved", "valuationEventCount", eventIds.size(),
                "affectedPackages", affectedPackages);
    }

    public Map<String, Object> list(Map<String, String> params) {
        PageRequest page = PageRequest.from(params);
        List<Object> args = new java.util.ArrayList<>();
        String scope = visibleBatch("pa.batch_id", args);
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM batch_price_adjustment pa" + scope, Long.class, args.toArray());
        args.add(page.size());
        args.add(page.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT pa.adjustment_no AS adjustmentNo, ib.system_batch_no AS systemBatchNo, ib.initial_stock AS initialStock,
                       pa.old_unit_price AS oldUnitPrice, pa.new_unit_price AS newUnitPrice,
                       pa.affected_qty AS affectedQty, pa.status, pa.reason,
                       DATE_FORMAT(pa.create_time, '%Y-%m-%d %H:%i') AS createTime
                  FROM batch_price_adjustment pa
                  JOIN inventory_batch ib ON ib.batch_id = pa.batch_id
                """ + scope + """
                 ORDER BY pa.create_time DESC
                 LIMIT ? OFFSET ?
                """, args.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, page);
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
