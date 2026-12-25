package com.hospital.spd.supplychain.service;

import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public final class QuotaPackageSources {
    private QuotaPackageSources() {}

    // Match packing: a missing production lot cannot prove that two system batches belong together.
    private static final String LOT_KEY = """
            COALESCE(CONCAT('lot:',NULLIF(TRIM(lot_batch.production_batch_no),'')),
                     CONCAT('batch:',lot_batch.batch_id))
            """;

    /** Correlated predicate for a quota_package_label aliased as qpl. */
    public static final String SINGLE_LOT_FOR_QPL = """
            EXISTS (
              SELECT 1 FROM quota_package_label_source lot_source
              LEFT JOIN inventory_batch lot_batch ON lot_batch.batch_id=lot_source.batch_id
              WHERE lot_source.label_id=qpl.label_id
              GROUP BY lot_source.label_id
              HAVING COUNT(*)=COUNT(lot_batch.batch_id)
                 AND COUNT(DISTINCT CAST(%s AS BINARY))=1
            )
            """.formatted(LOT_KEY);

    /** Recheck under the caller's label lock. Never rely on a list response or historical audit flags. */
    public static void requireSingleLot(JdbcTemplate jdbcTemplate, long labelId) {
        var lots = jdbcTemplate.queryForList("""
                SELECT %s
                  FROM (SELECT ? AS label_id) requested
                  LEFT JOIN quota_package_label_source lot_source ON lot_source.label_id=requested.label_id
                  LEFT JOIN inventory_batch lot_batch ON lot_batch.batch_id=lot_source.batch_id
                 ORDER BY lot_source.source_id FOR SHARE
                """.formatted(LOT_KEY), String.class, labelId);
        if (lots.stream().anyMatch(java.util.Objects::isNull))
            throw new IllegalArgumentException("定数包来源批次不完整，禁止流转");
        if (lots.stream().distinct().limit(2).count() > 1)
            throw new IllegalArgumentException("定数包混批，生产批号不一致，禁止流转。请核对实物后拆包重组");
    }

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
