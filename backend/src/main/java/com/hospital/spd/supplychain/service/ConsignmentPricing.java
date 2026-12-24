package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.InventoryEventService;
import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;

/** Called under the catalog product lock in the final approval transaction. */
public final class ConsignmentPricing {
    private ConsignmentPricing() {}

    public static void revalue(JdbcTemplate db, InventoryEventService events, String applicationNo) {
        var rows = db.queryForList("""
                SELECT c.change_id, c.new_unit_price, b.batch_id, b.batch_unit_price,
                       v.warehouse_id, v.available_qty,
                       v.available_qty+v.locked_qty+v.isolated_qty+v.in_transit_qty AS affected
                  FROM catalog_price_change c
                  JOIN inventory_batch b ON b.product_id=c.product_id
                  JOIN inventory_balance v ON v.batch_id=b.batch_id
                  JOIN warehouse w ON w.warehouse_id=v.warehouse_id
                 WHERE c.application_no=? AND b.ownership_type='consignment'
                   AND b.batch_unit_price<>c.new_unit_price
                   AND (b.settlement_mode='actual_sale' OR w.warehouse_type LIKE '%一级%'
                        OR w.warehouse_type LIKE '%中心%' OR w.warehouse_type='central')
                   AND v.available_qty+v.locked_qty+v.isolated_qty+v.in_transit_qty>0
                 ORDER BY b.batch_id,v.balance_id FOR UPDATE
                """, applicationNo);
        var updated = new java.util.HashSet<Long>();
        for (var row : rows) {
            long batch = ((Number) row.get("batch_id")).longValue();
            var price = (BigDecimal) row.get("new_unit_price");
            if (updated.add(batch)) {
                db.update("UPDATE inventory_batch SET batch_unit_price=? WHERE batch_id=?", price, batch);
            }
            events.recordCatalogValuation(((Number) row.get("change_id")).longValue(), batch,
                    ((Number) row.get("warehouse_id")).longValue(), (BigDecimal) row.get("available_qty"),
                    (BigDecimal) row.get("affected"), (BigDecimal) row.get("batch_unit_price"), price, applicationNo);
        }
    }
}
