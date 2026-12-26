package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.InventoryEventCommand;
import com.hospital.spd.common.service.InventoryEventService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Owns inventory balance mutations and the matching immutable inventory events.
 */
@Service
@Transactional
public class InventoryMovementService {

    private static final String INSUFFICIENT_INVENTORY_MESSAGE =
            "可用库存不足，不能扣减为负数";

    private final JdbcTemplate jdbcTemplate;
    private final InventoryEventService inventoryEventService;

    public InventoryMovementService(JdbcTemplate jdbcTemplate, InventoryEventService inventoryEventService) {
        this.jdbcTemplate = jdbcTemplate;
        this.inventoryEventService = inventoryEventService;
    }

    public Long receiveAvailable(Long warehouseId, Long productId, Long batchId, BigDecimal quantity,
                                 String eventType, String sourceType, Long sourceId, String remark) {
        return receiveAvailable(warehouseId, productId, batchId, quantity, eventType, sourceType, sourceId, remark, null);
    }

    public Long receiveAvailable(Long warehouseId, Long productId, Long batchId, BigDecimal quantity,
                                 String eventType, String sourceType, Long sourceId, String remark, String requisitionType) {
        return receiveAtLocation(warehouseId,productId,batchId,quantity,eventType,sourceType,sourceId,remark,requisitionType,null);
    }

    public Long receiveAtLocation(Long warehouseId, Long productId, Long batchId, BigDecimal quantity,
                                  String eventType, String sourceType, Long sourceId, String remark, String requisitionType, Long locationId) {
        requirePositive(quantity);
        if (locationId!=null && jdbcTemplate.queryForList("""
                SELECT bal.balance_id FROM inventory_balance bal
                  JOIN warehouse_location loc ON loc.location_id=bal.location_id AND loc.warehouse_id=bal.warehouse_id
                   AND loc.status=1 AND loc.deleted=0 AND (loc.product_id IS NULL OR loc.product_id=bal.product_id)
                 WHERE bal.warehouse_id=? AND bal.product_id=? AND bal.batch_id=? AND bal.location_id=? FOR UPDATE
                """,Long.class,warehouseId,productId,batchId,locationId).size()!=1)
            throw new IllegalArgumentException("原扣库货位已变更，请核对后退费");
        // Returned stock can circulate again without reopening procurement.
        jdbcTemplate.update("""
                UPDATE product SET status=1
                 WHERE product_id=? AND deleted=0 AND status=0 AND purchase_stopped_at IS NOT NULL
                """,productId);
        jdbcTemplate.update("""
                INSERT INTO inventory_balance (
                  warehouse_id, location_id, product_id, batch_id, available_qty, locked_qty, in_transit_qty, isolated_qty
                ) VALUES (?, ?, ?, ?, ?, 0, 0, 0)
                ON DUPLICATE KEY UPDATE available_qty = available_qty + VALUES(available_qty)
                """, warehouseId, locationId, productId, batchId, quantity);
        Map<String, Object> balance = jdbcTemplate.queryForMap("""
                SELECT balance_id AS balanceId, available_qty AS availableQty
                 FROM inventory_balance
                 WHERE warehouse_id = ? AND location_id <=> ? AND product_id = ? AND batch_id = ?
                 ORDER BY balance_id DESC
                 LIMIT 1
                 FOR UPDATE
                """, warehouseId, locationId, productId, batchId);
        Long eventId = inventoryEventService.record(new InventoryEventCommand(eventType, sourceType, sourceId,
                warehouseId, productId, batchId, quantity, (BigDecimal) balance.get("availableQty"),
                remark, List.of(), locationId, requisitionType));
        jdbcTemplate.update("UPDATE inventory_balance SET last_event_id = ? WHERE balance_id = ?",
                eventId, balance.get("balanceId"));
        return eventId;
    }

    public List<InventoryDeduction> consumeAvailableFifo(Long warehouseId, Long productId, BigDecimal requiredQty,
                                                         String eventType, String sourceType, Long sourceId,
                                                         String remark) {
        requirePositive(requiredQty);
        // Lock complete packages before balances, matching package sign/consume lock order.
        // These base quantities are present in available_qty but are not loose stock.
        List<Map<String, Object>> packageSources = jdbcTemplate.queryForList("""
                SELECT src.batch_id AS batchId, src.source_qty AS reservedQty
                  FROM quota_package_label label
                  JOIN quota_package_label_source src ON src.label_id = label.label_id
                 WHERE label.warehouse_id = ? AND label.product_id = ? AND label.status = 'signed'
                 ORDER BY label.label_id, src.source_id
                 FOR UPDATE
                """, warehouseId, productId);
        Map<Long, BigDecimal> packagedByBatch = new java.util.HashMap<>();
        for (Map<String, Object> source : packageSources) {
            packagedByBatch.merge(((Number) source.get("batchId")).longValue(),
                    (BigDecimal) source.get("reservedQty"), BigDecimal::add);
        }
        List<Map<String, Object>> balances = jdbcTemplate.queryForList("""
                SELECT bal.balance_id AS balanceId, bal.batch_id AS batchId, bal.available_qty AS availableQty,
                       bal.location_id AS locationId,
                       ib.batch_unit_price AS unitPrice, %s
                  FROM inventory_balance bal
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id
                 WHERE bal.warehouse_id = ? AND bal.product_id = ? AND bal.available_qty > 0
                 %s
                  ORDER BY %s
                 FOR UPDATE
                """.formatted(InventoryIssueOrder.PORTIONS, "stocktaking_loss".equals(eventType) ? "" : "AND (ib.expire_date IS NULL OR ib.expire_date >= CURRENT_DATE)",
                        "stocktaking_loss".equals(eventType) ? "ib.initial_stock DESC, ib.expire_date IS NULL, ib.expire_date, ib.batch_id" : InventoryIssueOrder.SQL), warehouseId, productId);
        balances = balances.stream().map(balance -> {
            Map<String, Object> loose = new java.util.HashMap<>(balance);
            if (balance.get("locationId") == null) {
                BigDecimal reserved = packagedByBatch.getOrDefault(
                        ((Number) balance.get("batchId")).longValue(), BigDecimal.ZERO);
                loose.put("availableQty", ((BigDecimal) balance.get("availableQty"))
                        .subtract(reserved).max(BigDecimal.ZERO));
            }
            return loose;
        }).filter(balance -> ((BigDecimal) balance.get("availableQty")).signum() > 0).toList();
        if (!"stocktaking_loss".equals(eventType)) balances = InventoryIssueOrder.portions(balances,"availableQty");
        BigDecimal totalAvailable = balances.stream()
                .map(balance -> (BigDecimal) balance.get("availableQty"))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (totalAvailable.compareTo(requiredQty) < 0) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
        BigDecimal remaining = requiredQty;
        List<InventoryDeduction> deductions = new ArrayList<>();
        for (Map<String, Object> balance : balances) {
            if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
                break;
            }
            BigDecimal availableQty = (BigDecimal) balance.get("availableQty");
            BigDecimal deductQty = availableQty.min(remaining);
            Object balanceId = balance.get("balanceId");
            int affected = jdbcTemplate.update("""
                    UPDATE inventory_balance
                       SET available_qty = available_qty - ?
                     WHERE balance_id = ? AND available_qty >= ?
                    """, deductQty, balanceId, deductQty);
            if (affected != 1) {
                throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
            }
            BigDecimal qtyAfter = jdbcTemplate.queryForObject(
                    "SELECT available_qty FROM inventory_balance WHERE balance_id = ?",
                    BigDecimal.class,
                    balanceId);
            Long batchId = ((Number) balance.get("batchId")).longValue();
            Long locationId = balance.get("locationId") instanceof Number id ? id.longValue() : null;
            Long eventId = inventoryEventService.record(new InventoryEventCommand(eventType, sourceType, sourceId,
                    warehouseId, productId, batchId, deductQty.negate(), qtyAfter, remark, List.of(), locationId, null));
            finalizeBalanceMutation(balanceId, eventId);
            if ("consignment".equals(balance.get("issueOwner")) && !"stocktaking_loss".equals(eventType)) {
                BigDecimal settled = ((BigDecimal) balance.get("settledQty")).min(deductQty);
                jdbcTemplate.update("INSERT INTO loose_settled_issue(event_id,settled_qty) VALUES (?,?)",eventId,settled);
            }
            deductions.add(new InventoryDeduction(batchId, deductQty, (BigDecimal) balance.get("unitPrice"), eventId));
            remaining = remaining.subtract(deductQty);
        }
        if (remaining.compareTo(BigDecimal.ZERO) > 0) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
        return deductions;
    }

    public List<InventoryDeduction> transferAvailableFifo(Long sourceWarehouseId, Long destinationWarehouseId,
                                                           Long productId, BigDecimal quantity,
                                                           String sourceType, Long sourceId, String remark) {
        if (sourceWarehouseId.equals(destinationWarehouseId)) {
            throw new IllegalArgumentException("source and destination warehouses must be different");
        }
        InstitutionTransferService.checkMovement(jdbcTemplate,sourceWarehouseId,destinationWarehouseId,
                productId,quantity,sourceType,sourceId);
        List<InventoryDeduction> deductions = consumeAvailableFifo(sourceWarehouseId, productId, quantity,
                "warehouse_transfer_out", sourceType, sourceId, remark);
        for (InventoryDeduction deduction : deductions) {
            Long inbound = receiveAvailable(destinationWarehouseId, productId, deduction.batchId(), deduction.quantity(),
                    "warehouse_transfer_in", sourceType, sourceId, remark);
            jdbcTemplate.update("UPDATE loose_settled_issue SET transfer_in_event_id=? WHERE event_id=?", inbound, deduction.eventId());
        }
        return deductions;
    }
    public InventoryDeduction consumeSpecificBatch(Long warehouseId, Long productId, Long batchId, BigDecimal quantity,
                                                    String eventType, String sourceType, Long sourceId, String remark) {
        return consumeSpecificBatchEvent(warehouseId, productId, batchId, quantity,
                eventType, sourceType, sourceId, remark).deduction();
    }

    public InventoryDeductionEvent consumeSpecificBatchEvent(Long warehouseId, Long productId, Long batchId,
                                                    BigDecimal quantity, String eventType, String sourceType,
                                                    Long sourceId, String remark) {
        requirePositive(quantity);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT bal.balance_id AS balanceId, bal.available_qty AS availableQty,
                       ib.batch_unit_price AS unitPrice
                  FROM inventory_balance bal
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id
                 WHERE bal.warehouse_id = ? AND bal.product_id = ? AND bal.batch_id = ?
                 %s
                  LIMIT 1
                 FOR UPDATE
                """.formatted("tertiary_loose_return".equals(sourceType)
                        ? "AND bal.location_id IS NULL AND (ib.expire_date IS NULL OR ib.expire_date >= CURRENT_DATE)"
                        : "recall_event".equals(sourceType) && "warehouse_transfer_out".equals(eventType)
                        ? "AND bal.location_id IS NULL" : "AND (ib.expire_date IS NULL OR ib.expire_date >= CURRENT_DATE)"), warehouseId, productId, batchId);
        return deductSelected(rows, warehouseId, productId, batchId, quantity, eventType, sourceType, sourceId, remark);
    }

    InventoryDeductionEvent writeOffExpiredBalance(long balanceId, long warehouseId, long productId, long batchId,
                                                   BigDecimal quantity, long lossId, String remark) {
        requirePositive(quantity);
        var rows = jdbcTemplate.queryForList("""
                SELECT bal.balance_id AS balanceId, bal.location_id AS locationId, ib.batch_unit_price AS unitPrice
                  FROM inventory_balance bal JOIN inventory_batch ib ON ib.batch_id=bal.batch_id
                 WHERE bal.balance_id=? AND bal.warehouse_id=? AND bal.product_id=? AND bal.batch_id=?
                   AND ib.expire_date<CURRENT_DATE AND bal.available_qty=? FOR UPDATE
                """,balanceId,warehouseId,productId,batchId,quantity);
        return deductSelected(rows, warehouseId, productId, batchId, quantity, "stocktaking_loss", "expiry_loss", lossId, remark);
    }

    private InventoryDeductionEvent deductSelected(List<Map<String,Object>> rows, Long warehouseId, Long productId,
                                                   Long batchId, BigDecimal quantity, String eventType,
                                                   String sourceType, Long sourceId, String remark) {
        if (rows.isEmpty()) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
        Map<String, Object> balance = rows.get(0);
        Long balanceId = ((Number) balance.get("balanceId")).longValue();
        int affected = jdbcTemplate.update("""
                UPDATE inventory_balance
                   SET available_qty = available_qty - ?
                 WHERE balance_id = ? AND available_qty >= ?
                """, quantity, balanceId, quantity);
        if (affected != 1) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
        BigDecimal qtyAfter = jdbcTemplate.queryForObject(
                "SELECT available_qty FROM inventory_balance WHERE balance_id = ?", BigDecimal.class, balanceId);
        Long locationId = balance.get("locationId") instanceof Number n ? n.longValue() : null;
        Long eventId = inventoryEventService.record(new InventoryEventCommand(eventType, sourceType, sourceId,
                warehouseId, productId, batchId, quantity.negate(), qtyAfter, remark, List.of(), locationId, null));
        finalizeBalanceMutation(balanceId, eventId);
        return new InventoryDeductionEvent(
                new InventoryDeduction(batchId, quantity, (BigDecimal) balance.get("unitPrice")), eventId);
    }

    public InventoryDeduction transferSpecificBatch(Long sourceWarehouseId, Long destinationWarehouseId,
                                                     Long productId, Long batchId, BigDecimal quantity,
                                                     String sourceType, Long sourceId, String remark) {
        if (sourceWarehouseId.equals(destinationWarehouseId)) {
            throw new IllegalArgumentException("source and destination warehouses must be different");
        }
        InstitutionTransferService.checkMovement(jdbcTemplate,sourceWarehouseId,destinationWarehouseId,
                productId,quantity,null,null);
        InventoryDeduction deduction = consumeSpecificBatch(sourceWarehouseId, productId, batchId, quantity,
                "warehouse_transfer_out", sourceType, sourceId, remark);
        receiveAvailable(destinationWarehouseId, productId, batchId, quantity,
                "warehouse_transfer_in", sourceType, sourceId, remark);
        return deduction;
    }

    public List<InventoryReservation> reserveAvailableFifo(Long warehouseId, Long productId, BigDecimal requiredQty) {
        requirePositive(requiredQty);
        List<Map<String, Object>> balances = jdbcTemplate.queryForList("""
                SELECT bal.balance_id AS balanceId, bal.batch_id AS batchId, bal.available_qty AS availableQty,
                       ib.batch_unit_price AS unitPrice, %s
                  FROM inventory_balance bal
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id
                 WHERE bal.warehouse_id = ? AND bal.product_id = ? AND bal.available_qty > 0
                 AND ib.product_id = bal.product_id
                 AND (ib.expire_date IS NULL OR ib.expire_date >= CURRENT_DATE)
                  ORDER BY %s
                 FOR UPDATE
                """.formatted(InventoryIssueOrder.PORTIONS, InventoryIssueOrder.SQL), warehouseId, productId);
        balances = InventoryIssueOrder.portions(balances,"availableQty");
        BigDecimal remaining = requiredQty;
        List<InventoryReservation> reservations = new ArrayList<>();
        for (Map<String, Object> balance : balances) {
            if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
                break;
            }
            BigDecimal availableQty = (BigDecimal) balance.get("availableQty");
            BigDecimal reserveQty = availableQty.min(remaining);
            Object balanceId = balance.get("balanceId");
            int affected = jdbcTemplate.update("""
                    UPDATE inventory_balance
                       SET available_qty = available_qty - ?, locked_qty = locked_qty + ?
                     WHERE balance_id = ? AND available_qty >= ?
                    """, reserveQty, reserveQty, balanceId, reserveQty);
            if (affected != 1) {
                throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
            }
            reservations.add(new InventoryReservation(
                    ((Number) balanceId).longValue(),
                    ((Number) balance.get("batchId")).longValue(),
                    reserveQty,
                    (BigDecimal) balance.get("unitPrice")));
            remaining = remaining.subtract(reserveQty);
        }
        if (remaining.compareTo(BigDecimal.ZERO) > 0) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
        return reservations;
    }

    /** Reserves available stock from one specific batch; used by delivery picking. */
    public InventoryReservation reserveSpecificBatch(Long warehouseId, Long productId, Long batchId, BigDecimal quantity) {
        requirePositive(quantity);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT bal.balance_id AS balanceId, bal.available_qty AS availableQty,
                       ib.batch_unit_price AS unitPrice, ib.expire_date AS expireDate
                  FROM inventory_balance bal
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id
                 WHERE bal.warehouse_id = ? AND bal.product_id = ? AND bal.batch_id = ?
                 LIMIT 1
                 FOR UPDATE
                """, warehouseId, productId, batchId);
        if (rows.isEmpty()) throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        Map<String, Object> balance = rows.get(0);
        if (balance.get("expireDate") instanceof java.sql.Date expire && expire.before(new java.sql.Date(System.currentTimeMillis()))) {
            throw new IllegalArgumentException("来源批次已过期，不能拣配");
        }
        Long balanceId = ((Number) balance.get("balanceId")).longValue();
        int affected = jdbcTemplate.update("""
                UPDATE inventory_balance
                   SET available_qty = available_qty - ?, locked_qty = locked_qty + ?
                 WHERE balance_id = ? AND available_qty >= ?
                """, quantity, quantity, balanceId, quantity);
        if (affected != 1) throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        return new InventoryReservation(balanceId, batchId, quantity, (BigDecimal) balance.get("unitPrice"));
    }

    /**
     * Isolates available inventory from one specific batch: available quantity moves to isolated.
     */
    public InventoryDeduction isolateSpecificBatch(Long warehouseId, Long productId, Long batchId, BigDecimal quantity,
                                                    String sourceType, Long sourceId, String remark) {
        requirePositive(quantity);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT bal.balance_id AS balanceId, bal.available_qty AS availableQty,
                       ib.batch_unit_price AS unitPrice
                  FROM inventory_balance bal
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id
                 WHERE bal.warehouse_id = ? AND bal.product_id = ? AND bal.batch_id = ?
                   AND bal.location_id IS NULL
                 LIMIT 1
                 FOR UPDATE
                """, warehouseId, productId, batchId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
        Map<String, Object> balance = rows.get(0);
        Long balanceId = ((Number) balance.get("balanceId")).longValue();
        int affected = jdbcTemplate.update("""
                UPDATE inventory_balance
                   SET available_qty = available_qty - ?, isolated_qty = isolated_qty + ?
                 WHERE balance_id = ? AND available_qty >= ?
                """, quantity, quantity, balanceId, quantity);
        if (affected != 1) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
        BigDecimal qtyAfter = jdbcTemplate.queryForObject(
                "SELECT available_qty FROM inventory_balance WHERE balance_id = ?", BigDecimal.class, balanceId);
        Long eventId = recordEvent("recall_isolate", sourceType, sourceId, warehouseId, productId,
                batchId, quantity.negate(), qtyAfter, remark);
        finalizeBalanceMutation(balanceId, eventId);
        return new InventoryDeduction(batchId, quantity, (BigDecimal) balance.get("unitPrice"));
    }

    public List<InventoryDeduction> isolateAvailableFifo(Long warehouseId, Long productId, BigDecimal requiredQty,
                                                          String sourceType, Long sourceId, String remark) {
        requirePositive(requiredQty);
        List<Map<String, Object>> balances = jdbcTemplate.queryForList("""
                SELECT bal.balance_id AS balanceId, bal.batch_id AS batchId, bal.available_qty AS availableQty,
                       ib.batch_unit_price AS unitPrice
                  FROM inventory_balance bal
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id
                 WHERE bal.warehouse_id = ? AND bal.product_id = ? AND bal.available_qty > 0
                 ORDER BY ib.expire_date IS NULL, ib.expire_date, ib.batch_id
                 FOR UPDATE
                """, warehouseId, productId);
        BigDecimal remaining = requiredQty;
        List<InventoryDeduction> isolated = new ArrayList<>();
        for (Map<String, Object> balance : balances) {
            if (remaining.compareTo(BigDecimal.ZERO) <= 0) break;
            BigDecimal quantity = ((BigDecimal) balance.get("availableQty")).min(remaining);
            Long balanceId = ((Number) balance.get("balanceId")).longValue();
            int affected = jdbcTemplate.update("""
                    UPDATE inventory_balance
                       SET available_qty = available_qty - ?, isolated_qty = isolated_qty + ?
                     WHERE balance_id = ? AND available_qty >= ?
                    """, quantity, quantity, balanceId, quantity);
            if (affected != 1) throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
            BigDecimal qtyAfter = jdbcTemplate.queryForObject(
                    "SELECT available_qty FROM inventory_balance WHERE balance_id = ?", BigDecimal.class, balanceId);
            Long batchId = ((Number) balance.get("batchId")).longValue();
            Long eventId = recordEvent("recall_isolate", sourceType, sourceId, warehouseId, productId,
                    batchId, quantity.negate(), qtyAfter, remark);
            finalizeBalanceMutation(balanceId, eventId);
            isolated.add(new InventoryDeduction(batchId, quantity, (BigDecimal) balance.get("unitPrice")));
            remaining = remaining.subtract(quantity);
        }
        if (remaining.compareTo(BigDecimal.ZERO) > 0) throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        return isolated;
    }

    public Long adjustAvailable(Long balanceId, Long warehouseId, Long productId, Long batchId, BigDecimal quantityChange,
                                String eventType, String sourceType, Long sourceId, String remark) {
        if (quantityChange == null || quantityChange.compareTo(BigDecimal.ZERO) == 0) {
            throw new IllegalArgumentException("inventory adjustment quantity must not be zero");
        }
        com.hospital.spd.common.QuantityRules.whole(quantityChange, "库存调整数量");
        Map<String, Object> balance = jdbcTemplate.queryForMap("""
                SELECT available_qty AS availableQty
                  FROM inventory_balance
                 WHERE balance_id = ?
                 FOR UPDATE
                """, balanceId);
        BigDecimal currentQty = (BigDecimal) balance.get("availableQty");
        if (currentQty.add(quantityChange).compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
        int affected = jdbcTemplate.update("""
                UPDATE inventory_balance
                   SET available_qty = available_qty + ?
                 WHERE balance_id = ? AND available_qty + ? >= 0
                """, quantityChange, balanceId, quantityChange);
        if (affected != 1) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
        BigDecimal qtyAfter = jdbcTemplate.queryForObject(
                "SELECT available_qty FROM inventory_balance WHERE balance_id = ?",
                BigDecimal.class,
                balanceId);
        Long eventId = recordEvent(eventType, sourceType, sourceId, warehouseId, productId,
                batchId, quantityChange, qtyAfter, remark);
        finalizeBalanceMutation(balanceId, eventId);
        return eventId;
    }

    public Long consumeLocked(Long balanceId, Long warehouseId, Long productId, Long batchId, BigDecimal quantity,
                              String eventType, String sourceType, Long sourceId, String remark) {
        requirePositive(quantity);
        List<Long> expired = jdbcTemplate.queryForList("SELECT batch_id FROM inventory_batch WHERE batch_id = ? AND expire_date < CURRENT_DATE FOR SHARE", Long.class, batchId);
        if (!expired.isEmpty() && !"stock_return_order".equals(sourceType)) {
            throw new IllegalArgumentException("来源批次已过期，不能确认打包");
        }
        int affected = jdbcTemplate.update("""
                UPDATE inventory_balance
                   SET locked_qty = locked_qty - ?
                 WHERE balance_id = ? AND locked_qty >= ?
                """, quantity, balanceId, quantity);
        if (affected != 1) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
        BigDecimal qtyAfter = jdbcTemplate.queryForObject(
                "SELECT available_qty FROM inventory_balance WHERE balance_id = ?",
                BigDecimal.class,
                balanceId);
        Long locationId = jdbcTemplate.queryForObject(
                "SELECT location_id FROM inventory_balance WHERE balance_id = ?", Long.class, balanceId);
        Long eventId = inventoryEventService.record(new InventoryEventCommand(eventType, sourceType, sourceId,
                warehouseId, productId, batchId, quantity.negate(), qtyAfter, remark, List.of(), locationId, null));
        finalizeBalanceMutation(balanceId, eventId);
        return eventId;
    }

    public void releaseLockedToAvailable(Long balanceId, BigDecimal quantity) {
        requirePositive(quantity);
        int affected = jdbcTemplate.update("""
                UPDATE inventory_balance
                   SET available_qty = available_qty + ?, locked_qty = locked_qty - ?
                 WHERE balance_id = ? AND locked_qty >= ?
                """, quantity, quantity, balanceId, quantity);
        if (affected != 1) {
            throw new IllegalArgumentException(INSUFFICIENT_INVENTORY_MESSAGE);
        }
    }

    private void finalizeBalanceMutation(Object balanceId, Long eventId) {
        int deleted = jdbcTemplate.update("""
                DELETE FROM inventory_balance
                 WHERE balance_id = ?
                   AND available_qty = 0
                   AND locked_qty = 0
                   AND in_transit_qty = 0
                   AND isolated_qty = 0
                """, balanceId);
        if (deleted == 0) {
            jdbcTemplate.update("UPDATE inventory_balance SET last_event_id = ? WHERE balance_id = ?",
                    eventId, balanceId);
        }
    }

    private Long recordEvent(String eventType, String sourceType, Long sourceId, Long warehouseId, Long productId,
                             Long batchId, BigDecimal qtyChange, BigDecimal qtyAfter, String remark) {
        return inventoryEventService.record(InventoryEventCommand.quantity(eventType, sourceType, sourceId,
                warehouseId, productId, batchId, qtyChange, qtyAfter, remark));
    }

    public void linkEventTraceCodes(Long eventId, List<InventoryEventCommand.TraceLink> traceLinks) {
        inventoryEventService.linkTraceCodes(eventId, traceLinks);
    }

    private static void requirePositive(BigDecimal quantity) {
        com.hospital.spd.common.QuantityRules.positive(quantity, "库存数量");
        if (quantity == null || quantity.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("inventory quantity must be greater than zero");
        }
    }

    public record InventoryDeduction(Long batchId, BigDecimal quantity, BigDecimal unitPrice, Long eventId) {
        public InventoryDeduction(Long batchId, BigDecimal quantity, BigDecimal unitPrice) {
            this(batchId, quantity, unitPrice, null);
        }
    }

    public record InventoryDeductionEvent(InventoryDeduction deduction, Long eventId) {
    }

    public record InventoryReservation(Long balanceId, Long batchId, BigDecimal quantity, BigDecimal unitPrice) {
    }
}
