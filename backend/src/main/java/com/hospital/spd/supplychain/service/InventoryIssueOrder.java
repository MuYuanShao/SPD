package com.hospital.spd.supplychain.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;


/** 散货候选排序。明确指定批次、唯一码和盘亏不走此规则。 */
final class InventoryIssueOrder {
    private InventoryIssueOrder() {}

    private static final String FIFO = """
            EXISTS (SELECT 1 FROM system_config cfg
                     WHERE cfg.config_type='parameter' AND cfg.scope_type='global' AND cfg.scope_id='default'
                       AND cfg.config_key='inventory.issue_strategy' AND cfg.deleted=0 AND cfg.status=1
                       AND cfg.effective_time<=NOW() AND (cfg.expire_time IS NULL OR cfg.expire_time>NOW())
                       AND JSON_UNQUOTE(cfg.config_value)='FIFO')
            """;


    static final String SQL = """
            CASE WHEN %s THEN bal.balance_id ELSE 0 END,
            ib.expire_date IS NULL, ib.expire_date, bal.balance_id
            """.formatted(FIFO);

    static final String PORTIONS = """
            ib.production_batch_no AS lotNo, ib.expire_date AS lotExpiry,
            %s AS strictFifo, ib.ownership_type AS issueOwner,
            CASE WHEN ib.ownership_type='hospital_owned' THEN bal.available_qty
                 ELSE GREATEST(0, COALESCE((SELECT SUM(d.qty) FROM loose_settled_delta d
                         WHERE d.warehouse_id=bal.warehouse_id AND d.batch_id=bal.batch_id
                           AND d.location_id <=> bal.location_id),0) - bal.locked_qty)
            END AS settledQty
            """.formatted(FIFO);

    private record Lot(String number, Object expiry) {}

    // 对同批号同效期内的实物数量重排。仅将已结算部分前移，剩余部分保持原入库次序。
    static List<Map<String,Object>> portions(List<Map<String,Object>> rows, String quantityKey) {
        Map<Lot,List<Map<String,Object>>> priority = new HashMap<>();
        List<Map<String,Object>> result = new ArrayList<>();
        for (var row : rows) {
            Object fifo = row.get("strictFifo");
            if (Boolean.TRUE.equals(fifo) || fifo instanceof Number n && n.intValue()!=0) return rows;
            if (!(row.get("lotNo") instanceof String no) || no.isBlank()) continue;
            BigDecimal settled = (BigDecimal) row.get("settledQty");
            if (settled == null || settled.signum()<=0) continue;
            BigDecimal qty = (BigDecimal) row.get(quantityKey);
            var part = new HashMap<>(row);
            part.put(quantityKey, qty.min(settled));
            priority.computeIfAbsent(new Lot(no,row.get("lotExpiry")), k -> new ArrayList<>()).add(part);
        }
        for (var row : rows) {
            if (!(row.get("lotNo") instanceof String no) || no.isBlank()) {
                result.add(row);
                continue;
            }
            var first = priority.remove(new Lot(no,row.get("lotExpiry")));
            if (first != null) result.addAll(first);
            BigDecimal qty = (BigDecimal) row.get(quantityKey);
            BigDecimal settled = (BigDecimal) row.getOrDefault("settledQty", BigDecimal.ZERO);
            if (qty.compareTo(settled)>0) {
                var remainder = new HashMap<>(row);
                remainder.put(quantityKey, qty.subtract(settled));
                remainder.put("settledQty",BigDecimal.ZERO);
                result.add(remainder);
            }
        }
        return result;
    }
}
