package com.hospital.spd.supplychain.service;

import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

final class QuotaPackageSources {
    private QuotaPackageSources() {}

    /** Lock every row, including an orphan source, before restoring any loose stock. */
    static List<Map<String, Object>> lockedSources(JdbcTemplate jdbcTemplate, Map<String, Object> label) {
        List<Map<String, Object>> sources = jdbcTemplate.queryForList("""
                SELECT qpls.batch_id AS batchId, qpls.source_qty AS sourceQty, qpls.warehouse_id AS warehouseId,
                       ib.product_id AS batchProductId
                  FROM quota_package_label_source qpls
                  LEFT JOIN inventory_batch ib ON ib.batch_id=qpls.batch_id
                 WHERE qpls.label_id = ?
                 ORDER BY qpls.source_id FOR UPDATE
                """, label.get("labelId"));
        if (sources.isEmpty()) throw new IllegalStateException("定数包标签缺少来源批次，不能恢复库存");
        BigDecimal total = BigDecimal.ZERO;
        for (var source : sources) {
            if (!(source.get("sourceQty") instanceof BigDecimal qty) || qty.signum() <= 0
                    || !(source.get("batchProductId") instanceof Number product)
                    || product.longValue() != ((Number) label.get("productId")).longValue()
                    || !(source.get("warehouseId") instanceof Number warehouse)
                    || warehouse.longValue() != ((Number) label.get("warehouseId")).longValue()) {
                throw new IllegalStateException("定数包来源数量、商品批次或所属库房异常，不能恢复库存");
            }
            total = total.add(qty);
        }
        if (total.compareTo((BigDecimal) label.get("packageQuantity")) != 0) {
            throw new IllegalStateException("定数包来源合计与包内数量不符，不能恢复库存");
        }
        return sources;
    }
}
