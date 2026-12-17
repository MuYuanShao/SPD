package com.hospital.spd.supplychain.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/** Caller holds the stocktaking document lock throughout each operation. */
final class StocktakingScanner {
    private final JdbcTemplate db;

    StocktakingScanner(JdbcTemplate db) {
        this.db = db;
    }

    private static final String HIGH = """
            SELECT i.item_id AS itemId, t.trace_code_id AS traceId, CAST(1 AS DECIMAL(18,4)) AS qty
              FROM inventory_stocktaking s
              JOIN inventory_stocktaking_item i ON i.stocktaking_id = s.stocktaking_id AND i.scan_mode = 'high'
              JOIN inventory_batch b ON b.product_id = i.product_id AND (i.batch_id IS NULL OR i.batch_id = b.batch_id)
              JOIN inventory_batch_trace_code bt ON bt.batch_id = b.batch_id AND bt.current_warehouse_id = s.warehouse_id
              JOIN udi_trace_code t ON t.trace_code_id = bt.trace_code_id AND t.trace_scope = 'high_value'
              LEFT JOIN receiving_order_item r ON r.item_id = b.receiving_item_id
             WHERE s.stocktaking_id = ?
               AND t.current_status IN ('in_stock','requisitioned','signed','patient_bound')
               AND bt.lifecycle_status IN ('in_stock','requisitioned','signed','patient_bound')
               AND EXISTS (SELECT 1 FROM inventory_balance bal WHERE bal.batch_id = b.batch_id
                   AND bal.warehouse_id = s.warehouse_id AND bal.product_id = i.product_id
                   AND bal.location_id IS NULL AND bal.available_qty > 0)
            """;

    private static final String QUOTA = """
            SELECT i.item_id AS itemId, t.trace_code_id AS traceId, q.package_quantity AS qty
              FROM inventory_stocktaking s
              JOIN inventory_stocktaking_item i ON i.stocktaking_id = s.stocktaking_id AND i.scan_mode = 'quota'
              JOIN quota_package_label q ON q.product_id = i.product_id AND q.warehouse_id = s.warehouse_id
              JOIN udi_trace_code t ON t.trace_code_id = q.trace_code_id AND t.trace_scope = 'low_value_quota_pack'
             WHERE s.stocktaking_id = ? AND q.status IN ('pending_print','available','signed') AND q.package_quantity > 0
            """;

    Map<String, Object> scan(long sheetId, String input, long operatorId) {
        if (input == null || input.isBlank() || input.length() > 512) throw new IllegalArgumentException("请扫描有效条码");
        String code = input.strip();
        String match = " AND (BINARY t.unique_code = ? OR BINARY t.udi_code = ? OR ";
        List<Map<String, Object>> hits = new ArrayList<>(db.queryForList(HIGH + match +
                "BINARY COALESCE(NULLIF(t.udi_code,''), r.udi_code) = ?) LIMIT 2 FOR SHARE", sheetId, code, code, code));
        hits.addAll(db.queryForList(QUOTA + match + "BINARY q.label_no = ?) LIMIT 2 FOR SHARE", sheetId, code, code, code));
        if (hits.isEmpty()) throw new IllegalArgumentException("未匹配本单在库实例，请核对库房、商品范围和条码状态");
        if (hits.size() > 1) throw new IllegalArgumentException("条码对应多个实例，请改扫单件唯一码或定数包码");
        var hit = hits.get(0);
        Object item = hit.get("itemId");
        Object trace = hit.get("traceId");
        if (!db.queryForList("SELECT scan_id FROM inventory_stocktaking_scan WHERE stocktaking_id = ? AND trace_code_id = ? AND revoked_at IS NULL",
                sheetId, trace).isEmpty()) throw new IllegalArgumentException("该实例已扫码，未重复计数");
        db.update("""
                INSERT INTO inventory_stocktaking_scan(stocktaking_id, item_id, trace_code_id, scanned_code, quantity, operator_id)
                VALUES (?, ?, ?, ?, ?, ?)
                """, sheetId, item, trace, code, hit.get("qty"), operatorId);
        BigDecimal total = db.queryForObject("SELECT SUM(quantity) FROM inventory_stocktaking_scan WHERE item_id = ? AND revoked_at IS NULL", BigDecimal.class, item);
        db.update("UPDATE inventory_stocktaking_item SET actual_qty = ?, diff_qty = ? - system_qty WHERE item_id = ?", total, total, item);
        return Map.of("scanId", db.queryForObject("SELECT LAST_INSERT_ID()", Long.class), "itemId", item, "actualQty", total, "quantity", hit.get("qty"), "code", code);
    }

    List<Map<String, Object>> missing(long sheetId) {
        String filter = """
                AND NOT EXISTS (SELECT 1 FROM inventory_stocktaking_scan sc
                    WHERE sc.stocktaking_id = s.stocktaking_id AND sc.active_trace_id = t.trace_code_id)
                """;
        return db.queryForList(HIGH.replace("AS traceId", "AS traceId, t.unique_code AS code") + filter
                + " UNION ALL " + QUOTA.replace("AS traceId", "AS traceId, q.label_no AS code") + filter
                + " ORDER BY itemId, traceId", sheetId, sheetId);
    }

    void verify(long sheetId, Map<String, Object> item) {
        if (((BigDecimal) item.get("diffQty")).signum() != 0)
            throw new IllegalArgumentException("扫码明细存在差异，请先核对具体实例，不能按散货调整");
        String source = "high".equals(item.get("scanMode")) ? HIGH : QUOTA;
        var expected = db.queryForList(source + " AND i.item_id = ? FOR SHARE", sheetId, item.get("itemId"));
        var scans = db.queryForList("SELECT trace_code_id AS traceId, quantity AS qty FROM inventory_stocktaking_scan WHERE item_id = ? AND revoked_at IS NULL FOR SHARE",
                item.get("itemId"));
        var remaining = new java.util.HashMap<Object, BigDecimal>();
        BigDecimal total = BigDecimal.ZERO;
        for (var row : scans) {
            BigDecimal qty = (BigDecimal) row.get("qty");
            remaining.put(row.get("traceId"), qty);
            total = total.add(qty);
        }
        for (var row : expected) {
            BigDecimal qty = remaining.remove(row.get("traceId"));
            if (qty == null || qty.compareTo((BigDecimal) row.get("qty")) != 0)
                throw new IllegalArgumentException("在库实例与扫码记录不一致，请重新核对");
        }
        if (!remaining.isEmpty() || total.compareTo((BigDecimal) item.get("actualQty")) != 0)
            throw new IllegalArgumentException("扫码记录已失效，请重新盘点");
    }
}
