package com.hospital.spd.supplychain.service;
import com.hospital.spd.specialty.service.HighValueTraceFlowService;
import com.hospital.spd.specialty.service.QuotaPackageTraceFlowService;

import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.OperatorContextProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.hospital.spd.common.SqlHelper.nullIfBlank;
import static com.hospital.spd.common.service.DocumentKind.DELIVERY_ORDER;

/**
 * Owns delivery creation and signing inside Operational Closure.
 */
@Service
public class OperationalDeliveryModule {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ReagentService reagents;

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final HighValueTraceFlowService traceFlowService;
    private final QuotaPackageTraceFlowService quotaPackageTraceFlowService;
    private final DepartmentRequisitionAccessService accessService;
    private final SettlementPointService settlements;

    public OperationalDeliveryModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support,
                new HighValueTraceFlowService(jdbcTemplate, support, OperatorContext::system),
                new QuotaPackageTraceFlowService(jdbcTemplate, support),
                new DepartmentRequisitionAccessService(jdbcTemplate, OperatorContext::system));
    }

    OperationalDeliveryModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                              QuotaPackageTraceFlowService quotaPackageTraceFlowService) {
        this(jdbcTemplate, support,
                new HighValueTraceFlowService(jdbcTemplate, support, OperatorContext::system),
                quotaPackageTraceFlowService,
                new DepartmentRequisitionAccessService(jdbcTemplate, OperatorContext::system));
    }

    public OperationalDeliveryModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                                     HighValueTraceFlowService traceFlowService,
                                     QuotaPackageTraceFlowService quotaPackageTraceFlowService,
                                     DepartmentRequisitionAccessService accessService) {
        this(jdbcTemplate, support, traceFlowService, quotaPackageTraceFlowService, accessService,
                new SettlementPointService(jdbcTemplate, support));
    }

    @Autowired
    public OperationalDeliveryModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                                     HighValueTraceFlowService traceFlowService,
                                     QuotaPackageTraceFlowService quotaPackageTraceFlowService,
                                     DepartmentRequisitionAccessService accessService, SettlementPointService settlements) {
        this.settlements = settlements;
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.traceFlowService = traceFlowService;
        this.quotaPackageTraceFlowService = quotaPackageTraceFlowService;
        this.accessService = accessService;
    }

    @Transactional
    public Map<String, Object> createDelivery(Map<String, Object> body) {
        throw new IllegalArgumentException("旧配送创建入口已停用，请从已审批申领明细选择定数包、散货或高值唯一码进行拣配");
    }

    /**
     * 拣配唯一码货源：展示申请明细绑定的唯一码/UDI（配对申请单申请的商品明细类型），
     * 仅列出未配送的在库/已申领唯一码。
     */
    public Map<String, Object> availableUniqueCodes(Map<String, String> params) {
        accessService.requirePermission("department-requisition:pick");
        Long itemId = longValue(params.get("itemId"));
        if (itemId == null) {
            return Map.of("rows", List.of());
        }
        requireItemAccess(itemId);
        requireWaveClaim(itemId);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT utc.trace_code_id AS traceCodeId, utc.unique_code AS uniqueCode,
                       COALESCE(utc.udi_code, '-') AS udiCode, ib.system_batch_no AS batchNo,
                       DATE_FORMAT(ib.expire_date, '%Y-%m-%d') AS expireDate
                  FROM department_requisition_item dri
                  JOIN department_requisition dr ON dr.requisition_id = dri.requisition_id
                  JOIN inventory_batch ib ON ib.product_id = dri.product_id
                  JOIN inventory_batch_trace_code ibtc ON ibtc.batch_id = ib.batch_id
                       AND ibtc.current_warehouse_id = dr.source_warehouse_id
                  JOIN udi_trace_code utc ON utc.trace_code_id = ibtc.trace_code_id
                 WHERE dri.item_id = ? AND dr.status IN ('approved', 'partial_picked')
                   AND dri.item_type IN ('high_value', 'unique_code')
                   AND utc.current_status = 'in_stock' AND ibtc.lifecycle_status = 'in_stock'
                   AND NOT EXISTS (
                     SELECT 1 FROM spd_delivery_trace_code dt JOIN spd_delivery_order old ON old.delivery_id=dt.delivery_id
                      WHERE dt.trace_code_id = utc.trace_code_id AND old.status<>'released'
                   )
                 ORDER BY ib.expire_date IS NULL, ib.expire_date, utc.trace_code_id
                """, itemId);
        return Map.of("rows", rows);
    }

    /** Binds selected high-value units at picking time and supports partial fulfillment. */
    @Transactional
    public Map<String, Object> confirmHighValuePicking(Long itemId, List<Long> traceCodeIds) {
        accessService.requirePermission("department-requisition:pick");
        Map<String, Object> item = jdbcTemplate.queryForMap("""
                SELECT dr.requisition_id AS requisitionId, dr.requisition_no AS requisitionNo,
                       dr.dept_id AS deptId, dr.source_warehouse_id AS sourceWarehouseId,
                       sd.dept_name AS deptName, sw.warehouse_name AS sourceWarehouseName,
                       dri.item_id AS itemId, dri.product_id AS productId, dri.quantity,
                       dri.item_type AS itemType, p.product_code AS productCode, p.product_name AS productName
                  FROM department_requisition dr
                  JOIN department_requisition_item dri ON dri.requisition_id = dr.requisition_id
                  JOIN sys_dept sd ON sd.dept_id = dr.dept_id
                  JOIN warehouse sw ON sw.warehouse_id = dr.source_warehouse_id
                  JOIN product p ON p.product_id = dri.product_id
                 WHERE dri.item_id = ? AND dr.status IN ('approved', 'partial_picked')
                 FOR UPDATE
                """, itemId);
        Long deptId = ((Number) item.get("deptId")).longValue();
        accessService.requireDepartment(deptId);
        requireDeliveryRoute(String.valueOf(item.get("requisitionNo")));
        if (!List.of("high_value", "unique_code").contains(String.valueOf(item.get("itemType")))) {
            throw new IllegalArgumentException("该申请明细不是高值耗材");
        }
        BigDecimal requested = (BigDecimal) item.get("quantity");
        BigDecimal picked = pickedQuantity(itemId);
        BigDecimal current = BigDecimal.valueOf(traceCodeIds.size());
        if (current.signum() <= 0 || picked.add(current).compareTo(requested) > 0) {
            throw new IllegalArgumentException("本次唯一码数量超过申领剩余数量");
        }
        Long productId = ((Number) item.get("productId")).longValue();
        Long sourceWarehouseId = ((Number) item.get("sourceWarehouseId")).longValue();
        List<HighValueTraceFlowService.TraceUnit> units = traceFlowService.requireUnitsByIds(
                traceCodeIds, productId, sourceWarehouseId, List.of("in_stock"));
        String requisitionNo = String.valueOf(item.get("requisitionNo"));
        String deliveryNo = support.nextNo(DELIVERY_ORDER);
        Long deliveryId = insertDelivery("unique_code", deliveryNo, requisitionNo, itemId,
                new DeliveryRouteNames(String.valueOf(item.get("deptName")), String.valueOf(item.get("sourceWarehouseName"))),
                new DeliveryGoods(String.valueOf(item.get("productCode")), String.valueOf(item.get("productName")), current));
        for (HighValueTraceFlowService.TraceUnit unit : units) {
            SupplyChainSupport.InventoryReservation reservation = support.reserveSpecificBatch(
                    sourceWarehouseId, productId, unit.batchId(), BigDecimal.ONE);
            jdbcTemplate.update("""
                    INSERT INTO spd_delivery_reservation
                      (delivery_id, warehouse_id, product_id, batch_id, balance_id, trace_code_id, quantity, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'reserved')
                    """, deliveryId, sourceWarehouseId, productId, unit.batchId(), reservation.balanceId(),
                    unit.traceCodeId(), BigDecimal.ONE);
            support.writeAudit("department_requisition", "reserve_high_value",
                    ((Number) item.get("requisitionId")).longValue(), requisitionNo,
                    "预占高值唯一码：" + unit.traceCodeId());
        }
        traceFlowService.bindRequisition(((Number) item.get("requisitionId")).longValue(), itemId, units,
                requisitionNo, String.valueOf(item.get("deptName")));
        traceFlowService.bindDelivery(deliveryId, units, deliveryNo, String.valueOf(item.get("deptName")));
        jdbcTemplate.update("UPDATE department_requisition_item SET picked_quantity = picked_quantity + ? WHERE item_id = ?",
                current, itemId);
        updateRequisitionPickStatus(((Number) item.get("requisitionId")).longValue());
        support.writeAudit("department_requisition", "pick_high_value",
                ((Number) item.get("requisitionId")).longValue(), requisitionNo,
                "高值耗材拣配，配送单：" + deliveryNo + "，数量：" + current);
        return Map.of("deliveryNo", deliveryNo, "status", "picked", "pickedQuantity", current,
                "remainingQuantity", requested.subtract(picked).subtract(current));
    }

    /**
     * 拣配散货货源：一级库（中心库）中该申请商品的无货位可用余额，按批次展示。
     */
    public Map<String, Object> availableLooseStock(Map<String, String> params) {
        accessService.requirePermission("department-requisition:pick");
        Long itemId = longValue(params.get("itemId"));
        String warehouseName = params.getOrDefault("warehouseName", "").trim();
        if (itemId == null) {
            return Map.of("rows", List.of());
        }
        requireItemAccess(itemId);
        requireWaveClaim(itemId);
        List<Object> args = new ArrayList<>();
        args.add(itemId);
        args.add(itemId);
        StringBuilder filters = new StringBuilder("""
                 AND w.warehouse_id = (SELECT dr.source_warehouse_id FROM department_requisition dr
                      JOIN department_requisition_item i ON i.requisition_id=dr.requisition_id WHERE i.item_id = ?)
                 AND bal.product_id = (SELECT product_id FROM department_requisition_item WHERE item_id = ?)
                """);
        if (!warehouseName.isBlank()) {
            filters.append(" AND w.warehouse_name = ?");
            args.add(warehouseName);
        }
        return Map.of("rows", LooseStockQuery.fetch(jdbcTemplate, null, filters, args).rows());
    }

    /**
     * 散货拣配确认：按申请明细从一级库散货中扣减库存并生成配送单，
     * 配送单记录唯一单据号与关联申请明细。
     */
    @Transactional
    public Map<String, Object> confirmLoosePicking(Map<String, Object> body) {
        accessService.requirePermission("department-requisition:pick");
        String requisitionNo = text(body, "requisitionNo", "");
        Long itemId = longValue(body.get("itemId"));
        String warehouseName = text(body, "warehouseName", "");
        BigDecimal quantity = decimal(body, "quantity", null);
        String requestKey = text(body, "requestKey", "");
        com.hospital.spd.common.QuantityRules.positive(quantity, "拣配数量");
        if (requisitionNo.isBlank() || itemId == null || warehouseName.isBlank()
                || quantity == null || quantity.signum() <= 0) {
            throw new IllegalArgumentException("申领单号、申领明细、来源库房和正数拣配数量不能为空");
        }
        Map<String, Object> requisition = findRequisitionItemForPicking(requisitionNo, itemId);
        Map<String, Object> savedRoute = requireDeliveryRoute(requisitionNo);
        if (!"loose".equals(requisition.get("itemType"))) {
            throw new IllegalArgumentException("该申领明细不是散货模式");
        }
        Long warehouseId = ((Number) savedRoute.get("sourceWarehouseId")).longValue();
        if (!warehouseName.equals(savedRoute.get("sourceWarehouseName"))) {
            throw new IllegalArgumentException("所选来源库与申领保存的来源库不一致");
        }
        Long requisitionId = ((Number) requisition.get("requisitionId")).longValue();
        Long productId = ((Number) requisition.get("productId")).longValue();
        String deptName = String.valueOf(requisition.get("deptName"));
        BigDecimal requested = (BigDecimal) requisition.get("quantity");
        BigDecimal picked = pickedQuantity(itemId);
        if (picked.add(quantity).compareTo(requested) > 0) {
            throw new IllegalArgumentException("拣配数量超过申领明细剩余数量");
        }
        Map<String, Object> product = findProductByProductId(productId);
        if (!requestKey.isBlank()) {
            List<Map<String, Object>> existing = jdbcTemplate.queryForList("""
                    SELECT delivery_no AS deliveryNo, status, quantity
                      FROM spd_delivery_order WHERE request_key = ? LIMIT 1
                    """, requestKey);
            if (!existing.isEmpty()) {
                return Map.of("deliveryNo", existing.get(0).get("deliveryNo"),
                        "status", existing.get(0).get("status"),
                        "quantity", existing.get(0).get("quantity"), "idempotent", true);
            }
        }
        String deliveryNo = support.nextNo(DELIVERY_ORDER);
        Long deliveryId = insertDelivery("loose", deliveryNo, requisitionNo, itemId,
                new DeliveryRouteNames(deptName, warehouseName),
                new DeliveryGoods(String.valueOf(product.get("productCode")), String.valueOf(product.get("productName")), quantity));
        if (!requestKey.isBlank()) {
            try {
                jdbcTemplate.update("UPDATE spd_delivery_order SET request_key = ? WHERE delivery_id = ?", requestKey, deliveryId);
            } catch (org.springframework.dao.DuplicateKeyException duplicate) {
                Map<String, Object> existing = jdbcTemplate.queryForMap(
                        "SELECT delivery_no AS deliveryNo, status, quantity FROM spd_delivery_order WHERE request_key = ?", requestKey);
                return Map.of("deliveryNo", existing.get("deliveryNo"), "status", existing.get("status"),
                        "quantity", existing.get("quantity"), "idempotent", true);
            }
        }
        reserveActualLooseStock(warehouseId, productId, quantity, deliveryId, itemId, deliveryNo);
        updateRequisitionPickStatus(requisitionId);
        support.writeAudit("delivery", "confirm_loose_picking", deliveryId, deliveryNo,
                "picked loose stock for requisition " + requisitionNo);
        return Map.of("deliveryNo", deliveryNo, "status", "picked", "quantity", quantity);
    }

    private void reserveActualLooseStock(Long warehouseId, Long productId, BigDecimal quantity, Long deliveryId,
                                         Long itemId, String deliveryNo) {
        List<Map<String, Object>> balances = jdbcTemplate.queryForList("""
                SELECT bal.balance_id AS balanceId, bal.batch_id AS batchId,
                       GREATEST(bal.available_qty - COALESCE(packaged.package_qty, 0), 0) AS looseQty, %s
                  FROM inventory_balance bal
                  LEFT JOIN (
                    SELECT qpl.warehouse_id, qpl.product_id, src.batch_id, SUM(src.source_qty) AS package_qty
                      FROM quota_package_label qpl
                      JOIN quota_package_label_source src ON src.label_id = qpl.label_id
                     WHERE qpl.status = 'signed'
                     GROUP BY qpl.warehouse_id, qpl.product_id, src.batch_id
                  ) packaged ON bal.location_id IS NULL AND packaged.warehouse_id = bal.warehouse_id
                    AND packaged.product_id = bal.product_id AND packaged.batch_id = bal.batch_id
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id
                 WHERE bal.warehouse_id = ? AND bal.product_id = ? AND (bal.location_id IS NULL OR EXISTS (
                        SELECT 1 FROM warehouse_location loc WHERE loc.location_id=bal.location_id
                          AND loc.warehouse_id=bal.warehouse_id AND loc.status=1 AND loc.deleted=0
                          AND (loc.product_id IS NULL OR loc.product_id=bal.product_id)
                          AND loc.location_type NOT REGEXP '待验|待检|隔离|不合格|quarantine|pending|reject'))
                   AND (ib.expire_date IS NULL OR ib.expire_date >= CURRENT_DATE)
                 HAVING looseQty > 0
                 ORDER BY %s
                 FOR UPDATE
                """.formatted(InventoryIssueOrder.PORTIONS, InventoryIssueOrder.SQL), warehouseId, productId);
        balances = InventoryIssueOrder.portions(balances,"looseQty");
        var earlier = jdbcTemplate.queryForList("""
                SELECT i.item_id,i.quantity FROM department_requisition_item i
                  JOIN department_requisition r ON r.requisition_id=i.requisition_id
                  JOIN department_requisition_item mine ON mine.item_id=?
                  JOIN department_requisition m ON m.requisition_id=mine.requisition_id
                 WHERE r.source_warehouse_id=? AND i.product_id=? AND i.item_type='loose'
                   AND r.status IN ('approved','partial_picked')
                   AND (COALESCE(r.approve_time,'1000-01-01'),r.requisition_id,i.item_id)
                     < (COALESCE(m.approve_time,'1000-01-01'),m.requisition_id,mine.item_id)
                 ORDER BY r.approve_time,r.requisition_id,i.item_id FOR UPDATE
                """,itemId,warehouseId,productId);
        BigDecimal available = balances.stream().map(row -> (BigDecimal)row.get("looseQty"))
                .reduce(BigDecimal.ZERO,BigDecimal::add);
        for (var demand : earlier) {
            var issued = jdbcTemplate.queryForList("""
                    SELECT quantity FROM spd_delivery_order
                     WHERE requisition_item_id=? AND delivery_type='loose' AND status<>'released' FOR UPDATE
                    """,BigDecimal.class,demand.get("item_id"));
            BigDecimal outstanding = ((BigDecimal)demand.get("quantity"))
                    .subtract(issued.stream().reduce(BigDecimal.ZERO,BigDecimal::add)).max(BigDecimal.ZERO);
            available = available.subtract(outstanding);
            if (available.compareTo(quantity)<0) throw new IllegalArgumentException("可用库存需优先满足更早审批的缺货申领");
        }
        BigDecimal remaining = quantity;
        for (Map<String, Object> balance : balances) {
            if (remaining.signum() <= 0) break;
            BigDecimal deduct = ((BigDecimal) balance.get("looseQty")).min(remaining);
            Long batchId = ((Number) balance.get("batchId")).longValue();
            Long balanceId = ((Number) balance.get("balanceId")).longValue();
            if (jdbcTemplate.update("""
                    UPDATE inventory_balance SET available_qty=available_qty-?,locked_qty=locked_qty+?
                     WHERE balance_id=? AND warehouse_id=? AND product_id=? AND batch_id=? AND available_qty>=?
                    """, deduct, deduct, balanceId, warehouseId, productId, batchId, deduct) != 1) {
                throw new IllegalArgumentException("货位可用库存不足，请重新拣货");
            }
            jdbcTemplate.update("""
                    INSERT INTO spd_delivery_reservation
                      (delivery_id, warehouse_id, product_id, batch_id, balance_id, quantity, status)
                    VALUES (?, ?, ?, ?, ?, ?, 'reserved')
                    """, deliveryId, warehouseId, productId, batchId, balanceId, deduct);
            support.writeAudit("delivery", "reserve_loose_stock", deliveryId, deliveryNo,
                    "预占一级库散货：批次 " + batchId + "，数量 " + deduct.toPlainString());
            remaining = remaining.subtract(deduct);
        }
        if (remaining.signum() > 0) {
            throw new IllegalArgumentException("可用散货库存不足，定数包库存不能按散货拣配");
        }
    }

    public Map<String, Object> pickingRequisitions(Map<String, String> params) {
        accessService.requirePermission("department-requisition:pick");
        StringBuilder scope = new StringBuilder(" WHERE dr.status IN ('approved', 'partial_picked')");
        List<Object> scopeArgs = new ArrayList<>();
        accessService.appendScope(scope, scopeArgs, "dr.dept_id", "dr.applicant_id");
        String deptCode = params.getOrDefault("deptCode", "").trim();
        if (!deptCode.isEmpty()) {
            scope.append(" AND sd.dept_code = ?");
            scopeArgs.add(deptCode);
        }
        appendPickingApprovalDates(scope, scopeArgs, params);
        String pickingSql = """
                SELECT dr.requisition_no AS requisitionNo,
                       dr.requisition_id AS requisitionId,
                       dr.requisition_type AS requisitionType,
                       COALESCE(requisition_option.option_label, dr.requisition_type) AS requisitionTypeLabel,
                       sd.dept_name AS deptName,
                       source.warehouse_name AS sourceWarehouseName,
                       p.product_code AS productCode,
                       p.product_name AS productName,
                       dri.item_id AS itemId,
                       dri.wave_no AS waveNo, wt.task_no AS taskNo,
                       dr.source_warehouse_id AS sourceWarehouseId, dri.quota_template_id AS templateId,
                       COALESCE(wu.username,CAST(dri.wave_owner AS CHAR)) AS claimant,
                       dri.wave_owner AS waveOwner,
                       dri.quantity AS requisitionQty,
                       dri.quota_template_version AS templateVersion,
                       dri.quota_package_quantity AS packageQuantity, dri.quota_package_unit AS packageUnit,
                       CASE WHEN dri.quota_package_quantity > 0 THEN
                         GREATEST(dri.quantity - COALESCE(picked.picked_qty, 0), 0) / dri.quota_package_quantity
                         ELSE NULL END AS remainingPackageCount,
                       COALESCE(dri.item_type, CASE WHEN p.is_high_value = 1 THEN 'unique_code'
                                                    WHEN p.is_quota_managed = 1 THEN 'quota_package'
                                                    ELSE 'loose' END) AS itemType,
                       COALESCE(picked.picked_qty, 0) AS pickedQty,
                       GREATEST(dri.quantity - COALESCE(picked.picked_qty, 0), 0) AS remainingQty,
                       dr.status,
                       DATE_FORMAT(dr.approve_time, '%Y-%m-%d %H:%i:%s') AS requisitionCreatedAt,
                       CASE WHEN dr.status = 'partial_picked' THEN (
                           SELECT DATE_FORMAT(MAX(outgoing.create_time), '%Y-%m-%d %H:%i:%s')
                             FROM spd_delivery_order outgoing
                            WHERE outgoing.requisition_no = dr.requisition_no
                              AND outgoing.status IN ('picked', 'signed')
                       ) END AS partialPickingCompletedAt,
                       DATE_FORMAT(dr.apply_time, '%Y-%m-%d %H:%i') AS applyTime
                  FROM department_requisition dr
                """ + RequisitionRoute.JOINS + """
                  LEFT JOIN sys_field_option requisition_option ON requisition_option.field_key = 'requisition_type'
                    AND requisition_option.option_value = dr.requisition_type
                  JOIN department_requisition_item dri ON dri.requisition_id = dr.requisition_id
                  LEFT JOIN shortage_replenishment_task wt ON wt.task_id=dri.shortage_task_id
                  LEFT JOIN sys_user wu ON wu.user_id=dri.wave_owner
                  JOIN product p ON p.product_id = dri.product_id
                  LEFT JOIN (
                    SELECT requisition_item_id, SUM(picked_qty) AS picked_qty
                      FROM (
                        SELECT requisition_item_id, SUM(package_quantity) AS picked_qty
                          FROM spd_delivery_package_binding WHERE recalled = 0
                           AND returned = 0
                         GROUP BY requisition_item_id
                        UNION ALL
                        SELECT rt.requisition_item_id, COUNT(*) AS picked_qty
                          FROM department_requisition_trace_code rt
                          JOIN spd_delivery_trace_code dt ON dt.trace_code_id = rt.trace_code_id AND dt.recalled = 0
                         GROUP BY rt.requisition_item_id
                        UNION ALL
                        SELECT requisition_item_id, SUM(quantity) AS picked_qty
                          FROM spd_delivery_order
                         WHERE (delivery_type = 'loose' OR (refusal_action='close' AND verified_at IS NOT NULL))
                           AND status<>'released' AND requisition_item_id IS NOT NULL
                         GROUP BY requisition_item_id
                      ) picked_sources
                     GROUP BY requisition_item_id
                  ) picked ON picked.requisition_item_id = dri.item_id
                """ + scope + """
                 HAVING remainingQty > 0
                 ORDER BY dr.approve_time, dr.requisition_id, dri.item_id
                """;
        List<Map<String, Object>> rows = scopeArgs.isEmpty()
                ? jdbcTemplate.queryForList(pickingSql)
                : jdbcTemplate.queryForList(pickingSql, scopeArgs.toArray());
        Long actor=support.operatorId();
        rows.forEach(row->{
            if(row.get("waveOwner") instanceof Number owner) row.put("mine",actor!=null && owner.longValue()==actor);
        });
        return Map.of("rows", rows);
    }

    private void appendPickingApprovalDates(StringBuilder sql, List<Object> args, Map<String, String> params) {
        String from = params.getOrDefault("dateFrom", "").trim();
        String to = params.getOrDefault("dateTo", "").trim();
        try {
            var start = from.isEmpty() ? null : java.time.LocalDate.parse(from);
            var end = to.isEmpty() ? null : java.time.LocalDate.parse(to);
            if (start != null && end != null && start.isAfter(end)) {
                throw new IllegalArgumentException("开始日期不能晚于结束日期");
            }
            if (start != null) {
                sql.append(" AND dr.approve_time >= ?");
                args.add(start.atStartOfDay());
            }
            if (end != null) {
                sql.append(" AND dr.approve_time < ?");
                args.add(end.plusDays(1).atStartOfDay());
            }
        } catch (java.time.DateTimeException e) {
            throw new IllegalArgumentException("请输入有效的审批日期", e);
        }
    }

    public Map<String, Object> availablePackageLabels(Map<String, String> params) {
        accessService.requirePermission("department-requisition:pick");
        String requisitionNo = params.getOrDefault("requisitionNo", "").trim();
        Long itemId = longValue(params.get("itemId"));
        String warehouseName = params.getOrDefault("warehouseName", "").trim();
        if (requisitionNo.isBlank() || itemId == null) {
            return Map.of("rows", List.of());
        }
        requireItemAccess(itemId);
        requireWaveClaim(itemId);
        List<Object> args = new ArrayList<>();
        args.add(requisitionNo);
        args.add(itemId);
        StringBuilder where = new StringBuilder("""
                 WHERE dr.requisition_no = ?
                   AND dri.item_id = ?
                   AND qpl.status = 'available'
                   AND qpl.product_id = dri.product_id
                   AND dri.item_type = 'quota_package'
                   AND qpl.template_id = dri.quota_template_id
                   AND qpl.package_quantity = dri.quota_package_quantity
                   AND qpl.warehouse_id = dr.source_warehouse_id
                   AND w.deleted = 0 AND w.status = 1
                   AND EXISTS (SELECT 1 FROM quota_package_template t
                     JOIN quota_package_template_item ti ON ti.template_id = t.template_id
                     WHERE t.template_id = qpl.template_id AND t.version_no = dri.quota_template_version
                       AND ti.product_id = dri.product_id AND ti.deleted = 0 AND ti.unit = dri.quota_package_unit)
                   AND NOT EXISTS (
                     SELECT 1 FROM spd_delivery_package_binding b WHERE b.label_id = qpl.label_id AND b.recalled = 0 AND b.returned = 0
                   )
                   AND (w.warehouse_type LIKE '%一级%' OR w.warehouse_type LIKE '%中心%')
                """);
        where.append(" AND ").append(QuotaPackageSources.SINGLE_LOT_FOR_QPL);
        if (!warehouseName.isBlank()) {
            where.append(" AND w.warehouse_name = ?");
            args.add(warehouseName);
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT qpl.label_no AS labelNo,
                       w.warehouse_name AS warehouseName,
                       w.warehouse_type AS warehouseType,
                       p.product_code AS productCode,
                       p.product_name AS productName,
                       qpl.package_quantity AS packageQuantity,
                       DATE_FORMAT(qpl.create_time, '%Y-%m-%d %H:%i') AS createTime,
                       DATE_FORMAT(qpl.update_time, '%Y-%m-%d %H:%i:%s') AS updateTime
                  FROM department_requisition dr
                  JOIN department_requisition_item dri ON dri.requisition_id = dr.requisition_id
                  JOIN quota_package_label qpl ON qpl.product_id = dri.product_id
                  JOIN warehouse w ON w.warehouse_id = qpl.warehouse_id
                  JOIN product p ON p.product_id = qpl.product_id
                """ + where + " ORDER BY qpl.create_time, qpl.label_id LIMIT 200", args.toArray());
        return Map.of("rows", rows);
    }

    /**
     * 定数包明细：标签基础信息、来源批次、绑定去向与事件流水，
     * 供拣配配送页面点击定数包时查看明细（而非汇总数量）。
     */
    public Map<String, Object> packageLabelDetail(String labelNo) {
        List<Map<String, Object>> labels = jdbcTemplate.queryForList("""
                SELECT qpl.label_id AS labelId, qpl.label_no AS labelNo, qpl.status,
                       qpl.package_quantity AS packageQuantity, qpl.print_count AS printCount,
                       p.product_code AS productCode, p.product_name AS productName,
                       p.spec_model AS specModel, p.unit,
                       qpt.template_code AS templateCode, qpt.template_name AS templateName,
                       w.warehouse_name AS warehouseName, w.warehouse_type AS warehouseType,
                       DATE_FORMAT(qpl.create_time, '%Y-%m-%d %H:%i') AS createTime,
                       DATE_FORMAT(qpl.update_time, '%Y-%m-%d %H:%i:%s') AS updateTime
                  FROM quota_package_label qpl
                  JOIN product p ON p.product_id = qpl.product_id
                  LEFT JOIN quota_package_template qpt ON qpt.template_id = qpl.template_id
                  LEFT JOIN warehouse w ON w.warehouse_id = qpl.warehouse_id
                 WHERE qpl.label_no = ?
                 LIMIT 1
                """, labelNo.trim());
        if (labels.isEmpty()) {
            throw new IllegalArgumentException("定数包标签不存在");
        }
        Map<String, Object> detail = labels.get(0);
        Long labelId = ((Number) detail.get("labelId")).longValue();
        List<Map<String, Object>> sources = jdbcTemplate.queryForList("""
                SELECT s.batch_id AS batchId, ib.system_batch_no AS systemBatchNo,
                       ib.production_batch_no AS productionBatchNo,
                       DATE_FORMAT(ib.expire_date, '%Y-%m-%d') AS expireDate,
                       s.source_qty AS sourceQty, s.unit_price AS unitPrice
                  FROM quota_package_label_source s
                  LEFT JOIN inventory_batch ib ON ib.batch_id = s.batch_id
                 WHERE s.label_id = ?
                 ORDER BY s.source_id
                """, labelId);
        List<Map<String, Object>> bindings = jdbcTemplate.queryForList("""
                SELECT d.delivery_no AS deliveryNo, d.requisition_no AS requisitionNo,
                       b.package_quantity AS packageQuantity, b.returned, b.recalled,
                       DATE_FORMAT(d.create_time, '%Y-%m-%d %H:%i') AS createTime
                  FROM spd_delivery_package_binding b
                  JOIN spd_delivery_order d ON d.delivery_id = b.delivery_id
                 WHERE b.label_id = ?
                 ORDER BY b.binding_id DESC
                """, labelId);
        List<Map<String, Object>> events = jdbcTemplate.queryForList("""
                SELECT event_no AS eventNo, event_type AS eventType,
                       status_before AS statusBefore, status_after AS statusAfter,
                       qty_change AS qtyChange, remark,
                       DATE_FORMAT(event_time, '%Y-%m-%d %H:%i') AS createTime
                  FROM quota_package_event
                 WHERE label_id = ?
                 ORDER BY event_id DESC
                 LIMIT 20
                """, labelId);
        detail.put("sources", sources);
        detail.put("bindings", bindings);
        detail.put("events", events);
        return detail;
    }

    @Transactional
    public Map<String, Object> confirmPicking(Map<String, Object> body) {
        accessService.requirePermission("department-requisition:pick");
        String requisitionNo = text(body, "requisitionNo", "");
        Long itemId = longValue(body.get("itemId"));
        String warehouseName = text(body, "warehouseName", "");
        List<String> labelNos = stringList(body.get("labelNos"));
        if (requisitionNo.isBlank() || itemId == null || warehouseName.isBlank() || labelNos.isEmpty()) {
            throw new IllegalArgumentException("申领单号、申领明细、来源库房和定数包标签不能为空");
        }
        Map<String, Object> requisition = findRequisitionItemForPicking(requisitionNo, itemId);
        Long requisitionId = ((Number) requisition.get("requisitionId")).longValue();
        Long productId = ((Number) requisition.get("productId")).longValue();
        String deptName = String.valueOf(requisition.get("deptName"));
        BigDecimal requested = (BigDecimal) requisition.get("quantity");
        Map<String, Object> savedRoute = requireDeliveryRoute(requisitionNo);
        Long warehouseId = ((Number) savedRoute.get("sourceWarehouseId")).longValue();
        List<Map<String, Object>> labels = findLabelsForUpdate(labelNos);
        if (!warehouseName.equals(savedRoute.get("sourceWarehouseName"))) {
            throw new IllegalArgumentException("所选来源库与申领保存的来源库不一致");
        }
        if (!"quota_package".equals(requisition.get("itemType")) || requisition.get("quotaTemplateId") == null
                || requisition.get("quotaTemplateVersion") == null || requisition.get("quotaPackageQuantity") == null
                || requisition.get("quotaPackageUnit") == null) {
            throw new IllegalArgumentException("申领定数包模板快照缺失，请核对原申请");
        }
        validateLabelSet(labels, labelNos, warehouseId);
        for (Map<String, Object> label : labels) requirePackageEligible(((Number) label.get("labelId")).longValue());
        BigDecimal selectedPackageQuantity = labels.stream()
                .map(label -> (BigDecimal) label.get("packageQuantity"))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        for (Map<String, Object> label : labels) {
            Long labelProductId = ((Number) label.get("productId")).longValue();
            if (!Objects.equals(longValue(label.get("templateId")), longValue(requisition.get("quotaTemplateId")))
                    || !Objects.equals(longValue(label.get("templateVersion")), longValue(requisition.get("quotaTemplateVersion")))
                    || ((BigDecimal) label.get("packageQuantity")).compareTo((BigDecimal) requisition.get("quotaPackageQuantity")) != 0
                    || !Objects.equals(label.get("packageUnit"), requisition.get("quotaPackageUnit"))) {
                throw new IllegalArgumentException("标签模板版本或包装规格与申领快照不一致");
            }
            if (!labelProductId.equals(productId)) {
                throw new IllegalArgumentException("所选定数包商品与申领明细不一致");
            }
        }
        BigDecimal picked = pickedQuantity(itemId);
        if (picked.add(selectedPackageQuantity).compareTo(requested) > 0) {
            throw new IllegalArgumentException("定数包拣配数量超过申领明细剩余数量");
        }

        String deliveryNo = support.nextNo(DELIVERY_ORDER);
        Map<String, Object> firstLabel = labels.get(0);
        BigDecimal totalQuantity = selectedPackageQuantity;
        String productCode = String.valueOf(firstLabel.get("productCode"));
        String productName = String.valueOf(firstLabel.get("productName"));
        Long deliveryId = insertDelivery("package", deliveryNo, requisitionNo, itemId,
                new DeliveryRouteNames(deptName, warehouseName), new DeliveryGoods(productCode, productName, totalQuantity));

        for (Map<String, Object> label : labels) {
            Long labelId = ((Number) label.get("labelId")).longValue();
            BigDecimal packageQuantity = (BigDecimal) label.get("packageQuantity");
            jdbcTemplate.update("""
                    INSERT INTO spd_delivery_package_binding (
                      delivery_id, requisition_id, requisition_item_id, label_id, product_id, package_quantity
                    ) VALUES (?, ?, ?, ?, ?, ?)
                    """, deliveryId, requisitionId, itemId, labelId, productId, packageQuantity);
            jdbcTemplate.update("""
                    UPDATE quota_package_label
                       SET status = 'delivered', version = version + 1
                     WHERE label_id = ? AND status = 'available'
                    """, labelId);
            support.writePackageEvent(jdbcTemplate, labelId, "delivery_out", "available", "delivered",
                    packageQuantity.negate(), "picked for requisition " + requisitionNo + ", delivery " + deliveryNo);
            quotaPackageTraceFlowService.transitionLabel(labelId, "delivered", "delivery_out",
                    "定数包拣配出库", deliveryNo, warehouseName, deptName,
                    "定数包按申请单拣配出库", 50);
        }
        updateRequisitionPickStatus(requisitionId);
        support.writeAudit("delivery", "confirm_picking", deliveryId, deliveryNo,
                "picked quota packages for requisition " + requisitionNo);
        return Map.of("deliveryNo", deliveryNo, "status", "picked", "labelCount", labels.size(), "quantity", totalQuantity);
    }

    @Transactional
    public Map<String, Object> signDelivery(String deliveryNo) {
        return signDelivery(deliveryNo, Map.of("signMode", "all"));
    }

    @Transactional
    public Map<String, Object> signDelivery(String deliveryNo, Map<String, Object> body) {
        Map<String, Object> delivery = jdbcTemplate.queryForMap("""
                SELECT delivery_id AS deliveryId, delivery_no AS deliveryNo, warehouse_name AS warehouseName,
                       requisition_no AS requisitionNo,
                       dept_name AS deptName, product_code AS productCode, quantity, status,
                       destination_warehouse_id AS destinationWarehouseId, signed_quantity AS signedQuantity,
                       sign_operation_id AS signOperationId, sign_payload_hash AS signPayloadHash,actual_signer AS actualSigner
                  FROM spd_delivery_order WHERE delivery_no = ?
                 FOR UPDATE
                """, deliveryNo);
        String deliveryStatus = String.valueOf(delivery.get("status"));
        Long deliveryId = ((Number) delivery.get("deliveryId")).longValue();
        String operation = body == null ? "" : Objects.toString(body.get("operationId"), "").trim();
        if (operation.isEmpty()) operation = "delivery:" + deliveryNo;
        if (operation.length() > 96) throw new IllegalArgumentException("签收操作号过长");
        if ("signed".equals(deliveryStatus) || "refused".equals(deliveryStatus)) {
            if (delivery.get("actualSigner") instanceof Number signer && signer.longValue()!=support.operatorId())
                throw new IllegalArgumentException("只能由实际签收人重试");
            if (delivery.get("signPayloadHash") == null) {
                return Map.of("deliveryNo", deliveryNo, "status", "signed", "legacyReceipt", true);
            }
            var receipt = Map.<String, Object>of("deliveryNo", deliveryNo, "status", deliveryStatus,
                    "signedQuantity", delivery.get("signedQuantity"));
            if (!operation.equals(delivery.get("signOperationId")) ||
                    !delivery.get("signPayloadHash").equals(signDigest(body))) {
                throw new SignConflict(receipt);
            }
            return receipt;
        }
        if (!"picked".equals(deliveryStatus)) {
            throw new IllegalArgumentException("只有已拣配的配送单才能签收");
        }
        Map<String, Object> route = requireDeliveryRoute(String.valueOf(delivery.get("requisitionNo")));
        Long sourceWarehouseId = ((Number) route.get("sourceWarehouseId")).longValue();
        Long destinationWarehouseId = ((Number) route.get("destinationWarehouseId")).longValue();
        if (delivery.get("destinationWarehouseId") instanceof Number saved && saved.longValue() != destinationWarehouseId) {
            throw new IllegalArgumentException("配送目的库与申领收货库不一致，请核对原单");
        }
        var receipt = route.get("deptId")==null ? null :
                DeliveryHandoffService.validateReceipt(jdbcTemplate,deliveryNo,support.operatorId(),body==null?Map.of():body);
        if (body!=null && "refuse".equals(body.get("signMode"))) {
            String action=DeliveryHandoffService.required(body.get("refusalAction"),16);
            String reason=DeliveryHandoffService.required(body.get("refusalReason"),200);
            if (!List.of("resend","close").contains(action)) throw new IllegalArgumentException("请选择补送或关闭");
            int count=jdbcTemplate.update("""
                UPDATE spd_delivery_package_binding b JOIN quota_package_label q ON q.label_id=b.label_id
                   SET b.returned=1,q.status='return_pending',q.version=q.version+1
                 WHERE b.delivery_id=? AND b.returned=0 AND b.recalled=0 AND q.status='delivered'
                """,deliveryId);
            count+=jdbcTemplate.update("UPDATE spd_delivery_reservation SET status='return_pending' WHERE delivery_id=? AND status='reserved'",deliveryId);
            if (count==0) throw new IllegalArgumentException("无可返仓核验的预占记录");
            jdbcTemplate.update("""
                UPDATE spd_delivery_order SET status='refused',signed_quantity=0,sign_time=NOW(),refusal_reason=?,refusal_action=?,
                       sign_operation_id=?,sign_payload_hash=? WHERE delivery_id=?
                """,reason,action,operation,signDigest(body),deliveryId);
            if (receipt!=null) receipt.save(jdbcTemplate);
            support.writeAudit("delivery","refuse",deliveryId,deliveryNo,action+" "+reason);
            return Map.of("deliveryNo",deliveryNo,"status","refused","signedQuantity",BigDecimal.ZERO);
        }
        Integer packageBindingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM spd_delivery_package_binding WHERE delivery_id = ? AND recalled = 0 AND returned = 0", Integer.class, deliveryId);
        Integer traceBindingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM spd_delivery_trace_code WHERE delivery_id = ? AND recalled = 0", Integer.class, deliveryId);
        validateSignSelection(body, packageBindingCount != null && packageBindingCount > 0,
                traceBindingCount != null && traceBindingCount > 0);
        BigDecimal requestedSigned = signedQuantity(body, (BigDecimal) delivery.get("quantity"));
        BigDecimal signedTotal;
        if (traceBindingCount != null && traceBindingCount > 0) {
            Map<String, Object> product = findProduct(String.valueOf(delivery.get("productCode")));
            List<Map<String, Object>> bound = jdbcTemplate.queryForList("""
                    SELECT dtc.trace_code_id AS traceCodeId, tc.unique_code AS uniqueCode
                      FROM spd_delivery_trace_code dtc
                      JOIN udi_trace_code tc ON tc.trace_code_id = dtc.trace_code_id
                     WHERE dtc.delivery_id = ? AND dtc.recalled = 0
                     FOR UPDATE
                    """, deliveryId);
            List<Long> selectedTraceIds = selectedTraceIds(body, bound);
            Long productId = ((Number) product.get("productId")).longValue();
            String deptName = String.valueOf(delivery.get("deptName"));
            List<Map<String, Object>> reservations = jdbcTemplate.queryForList("""
                    SELECT reservation_id AS reservationId, balance_id AS balanceId, batch_id AS batchId,
                           trace_code_id AS traceCodeId, quantity
                      FROM spd_delivery_reservation
                     WHERE delivery_id = ? AND status = 'reserved' AND trace_code_id IS NOT NULL
                     ORDER BY reservation_id
                     FOR UPDATE
                    """, deliveryId);
            int signedCount;
            if (!reservations.isEmpty()) {
                signedCount = signReservedHighValue(deliveryId, productId, sourceWarehouseId, destinationWarehouseId,
                        deliveryNo, deptName, selectedTraceIds, reservations);
            } else {
                signedCount = traceFlowService.signDelivery(deliveryId, deliveryNo, productId, sourceWarehouseId,
                        destinationWarehouseId, deptName, deptName, selectedTraceIds);
                for (Map<String, Object> unit : bound) {
                    Long traceCodeId = ((Number) unit.get("traceCodeId")).longValue();
                    if (selectedTraceIds == null || !selectedTraceIds.contains(traceCodeId)) {
                        traceFlowService.returnPickedUnit(deliveryId, traceCodeId, sourceWarehouseId, deliveryNo, deptName);
                    }
                }
                if (selectedTraceIds == null
                        && BigDecimal.valueOf(signedCount).compareTo((BigDecimal) delivery.get("quantity")) != 0) {
                    throw new IllegalArgumentException("配送唯一码数量与配送数量不一致");
                }
            }
            signedTotal = BigDecimal.valueOf(signedCount);
        } else if (packageBindingCount != null && packageBindingCount > 0) {
            signedTotal = receiveSignedPackages(deliveryId, deliveryNo, sourceWarehouseId,
                    destinationWarehouseId, body);
        } else {
            signLooseDelivery(deliveryId, String.valueOf(delivery.get("productCode")), sourceWarehouseId,
                    destinationWarehouseId, (BigDecimal) delivery.get("quantity"), requestedSigned);
            signedTotal = requestedSigned;
        }
        int updated = jdbcTemplate.update("""
                UPDATE spd_delivery_order SET status = 'signed', signed_quantity = ?, sign_time = NOW(),
                       destination_warehouse_id = ?, sign_operation_id = ?, sign_payload_hash = ?
                 WHERE delivery_no = ? AND status = 'picked'
                """, signedTotal, destinationWarehouseId, operation, signDigest(body), deliveryNo);
        if (updated != 1) {
            throw new IllegalArgumentException("配送单已被处理，请刷新后重试");
        }
        if (receipt!=null) receipt.save(jdbcTemplate);
        if (packageBindingCount != null && packageBindingCount > 0
                && signedTotal.compareTo((BigDecimal) delivery.get("quantity")) < 0) {
            jdbcTemplate.update("""
                    UPDATE department_requisition SET status='partial_picked'
                     WHERE requisition_no=? AND status='picked'
                    """, delivery.get("requisitionNo"));
        }
        if (signedTotal.signum() > 0 && (packageBindingCount == null || packageBindingCount == 0)
                && (traceBindingCount == null || traceBindingCount == 0)) {
            if (reagents!=null) reagents.sign("spd_delivery_order",deliveryId);
            settlements.generateForSignedLooseDelivery(deliveryId);
        }
        if (signedTotal.signum()>0 && route.get("deptId") instanceof Number dept)
            DepartmentPolicyService.consumeSigned(jdbcTemplate,support,deliveryId,dept.longValue(),destinationWarehouseId,
                    traceFlowService,quotaPackageTraceFlowService,settlements);
        allocateSignedStock(deliveryId, destinationWarehouseId, String.valueOf(delivery.get("productCode")), signedTotal);
        return Map.of("deliveryNo", deliveryNo, "status", "signed", "signedQuantity", signedTotal);
    }

    private void allocateSignedStock(Long delivery, Long warehouse, String product, BigDecimal signed) {
        if (signed.signum()<=0) return;
        var tasks = jdbcTemplate.queryForList("""
                SELECT t.task_id,t.task_no,o.delivery_no,r.requisition_no,r.dept_id,t.replenish_qty-t.fulfilled_qty AS remaining
                  FROM shortage_replenishment_task t JOIN product p ON p.product_id=t.product_id
                  JOIN spd_delivery_order o ON o.delivery_id=?
                  JOIN department_requisition r ON r.requisition_no=o.requisition_no
                  JOIN sys_dept d ON d.dept_id=r.dept_id
                  LEFT JOIN department_requisition_item mapped ON mapped.shortage_task_id=t.task_id
                  LEFT JOIN department_requisition_item picked ON picked.item_id=o.requisition_item_id
                 WHERE ((t.binding_required=0 AND mapped.item_id IS NULL AND picked.shortage_task_id IS NULL)
                        OR mapped.item_id=picked.item_id)
                   AND t.target_warehouse_id=? AND p.product_code=? AND t.status='pending_replenish'
                   AND (t.target_dept_id=r.dept_id OR
                       (t.target_dept_id IS NULL AND t.dept_name=d.dept_name AND d.deleted=0 AND d.status=1
                        AND NOT EXISTS (SELECT 1 FROM sys_dept other_dept
                            WHERE other_dept.dept_name=d.dept_name AND other_dept.dept_id<>d.dept_id)))
                   AND t.fulfilled_qty<t.replenish_qty ORDER BY t.task_id FOR UPDATE
                """,delivery,warehouse,product);
        BigDecimal left = signed;
        for (var task : tasks) {
            if (left.signum()==0) break;
            BigDecimal remaining = (BigDecimal)task.get("remaining");
            BigDecimal allocated = remaining.min(left);
            jdbcTemplate.update("INSERT INTO shortage_delivery_allocation(task_id,delivery_id,quantity) VALUES (?,?,?)",
                    task.get("task_id"),delivery,allocated);
            jdbcTemplate.update("UPDATE shortage_replenishment_task SET status=?,fulfilled_qty=fulfilled_qty+?,target_dept_id=COALESCE(target_dept_id,?) WHERE task_id=?",
                    allocated.compareTo(remaining)==0?"closed":"pending_replenish",allocated,task.get("dept_id"),task.get("task_id"));
            support.writeAudit("shortage_replenishment_task","allocate_signed",((Number)task.get("task_id")).longValue(),
                    task.get("task_no").toString(),"申领单 "+task.get("requisition_no")+"，配送单 "+task.get("delivery_no")
                            +"，本次核销 "+allocated.toPlainString());
            left = left.subtract(allocated);
        }
    }

    /** 只按来源库实际扫描的标识和清点数量释放。配送单锁串行化并发复核。 */
    public List<Map<String,Object>> pickingTimeouts() {
        accessService.requirePermission("department-requisition:pick");
        return jdbcTemplate.queryForList("""
            SELECT d.delivery_no AS deliveryNo,d.product_name AS productName,d.quantity,d.dept_name AS deptName,
                   d.create_time AS pickedAt,d.timeout_notified_at AS notifiedAt
              FROM spd_delivery_order d JOIN department_requisition r ON r.requisition_no=d.requisition_no
              JOIN spd_warehouse_rule w ON w.warehouse_id=r.source_warehouse_id
             WHERE d.status='picked' AND d.handoff_by IS NULL AND d.timeout_notified_at IS NOT NULL AND (? IN (d.picker_id,w.manager_id) OR ?)
             ORDER BY d.create_time
            """,support.operatorId(),accessService.isUnrestricted());
    }

    @Transactional
    public Map<String,Object> releaseTimeout(String no,String scanned,BigDecimal quantity) {
        return releasePick(no,scanned,quantity,null);
    }

    @Transactional
    public Map<String,Object> cancelPick(String no,String scanned,BigDecimal quantity,String reason) {
        return releasePick(no,scanned,quantity,DeliveryHandoffService.required(reason,200));
    }

    private Map<String,Object> releasePick(String no,String scanned,BigDecimal quantity,String reason) {
        accessService.requirePermission("department-requisition:pick");
        if (no==null || !no.equals(scanned) || quantity==null) throw new IllegalArgumentException("请核对配送单号和实物数量");
        var orders=jdbcTemplate.queryForList("""
            SELECT d.delivery_id,d.requisition_item_id,d.delivery_type,d.requisition_no
              FROM spd_delivery_order d JOIN department_requisition r ON r.requisition_no=d.requisition_no
              LEFT JOIN spd_warehouse_rule w ON w.warehouse_id=r.source_warehouse_id
             WHERE d.delivery_no=? AND d.quantity=? AND d.status='picked' AND d.handoff_by IS NULL
               AND (? OR d.timeout_notified_at IS NOT NULL)
               AND (? IN (d.picker_id,w.manager_id) OR ?) FOR UPDATE
            """,no,quantity,reason!=null,support.operatorId(),accessService.isUnrestricted());
        if (orders.size()!=1) throw new IllegalArgumentException("配送状态、权限或实物数量不符");
        var order=orders.get(0);
        long id=((Number)order.get("delivery_id")).longValue();
        var goods=jdbcTemplate.queryForList("""
            SELECT q.label_no AS code,b.package_quantity AS qty FROM spd_delivery_package_binding b
              JOIN quota_package_label q ON q.label_id=b.label_id AND q.status='delivered'
             WHERE b.delivery_id=? AND b.returned=0 AND b.recalled=0
            UNION ALL
            SELECT IF(r.trace_code_id IS NULL,ib.system_batch_no,tc.unique_code),SUM(r.quantity)
              FROM spd_delivery_reservation r JOIN inventory_batch ib ON ib.batch_id=r.batch_id
              LEFT JOIN udi_trace_code tc ON tc.trace_code_id=r.trace_code_id
             WHERE r.delivery_id=? AND r.status='reserved' GROUP BY 1
            """,id,id);
        if (goods.isEmpty() || quantity.compareTo(goods.stream().map(g->(BigDecimal)g.get("qty")).reduce(BigDecimal.ZERO,BigDecimal::add))!=0)
            throw new IllegalArgumentException("拣货占用与实物数量不一致");
        jdbcTemplate.update("""
            UPDATE spd_delivery_package_binding b JOIN quota_package_label q ON q.label_id=b.label_id
               SET b.returned=1,q.status='return_pending',q.version=q.version+1
             WHERE b.delivery_id=? AND b.returned=0 AND b.recalled=0 AND q.status='delivered'
            """,id);
        jdbcTemplate.update("UPDATE spd_delivery_reservation SET status='return_pending' WHERE delivery_id=? AND status='reserved'",id);
        jdbcTemplate.update("UPDATE spd_delivery_order SET status='released',released_at=NOW(),released_by=? WHERE delivery_id=?",support.operatorId(),id);
        for (var g:goods) verifyReturn(no,(String)g.get("code"),(BigDecimal)g.get("qty"),true);
        if ("unique_code".equals(order.get("delivery_type")) &&
                jdbcTemplate.update("UPDATE department_requisition_item SET picked_quantity=picked_quantity-? WHERE item_id=? AND picked_quantity>=?",
                        quantity,order.get("requisition_item_id"),quantity)!=1)
            throw new IllegalArgumentException("高值申领已拣数量不符，无法释放");
        jdbcTemplate.update("UPDATE department_requisition SET status='partial_picked' WHERE requisition_no=? AND status='picked'",order.get("requisition_no"));
        support.writeAudit("delivery",reason==null?"timeout_release":"cancel_pick",id,no,
                "核实整单实物后释放占用 "+quantity+(reason==null?"":"，取消原因 "+reason));
        return Map.of("deliveryNo",no,"status","released");
    }

    @Transactional
    public Map<String, Object> verifyReturn(String deliveryNo, String code, BigDecimal quantity) {
        return verifyReturn(deliveryNo,code,quantity,false);
    }

    private Map<String, Object> verifyReturn(String deliveryNo, String code, BigDecimal quantity, boolean timeout) {
        quantity = com.hospital.spd.common.QuantityRules.positive(quantity, "实收退回数量");
        if (code == null || code.isBlank()) throw new IllegalArgumentException("请扫描返仓实物标识");
        code = code.trim();
        var orders = jdbcTemplate.queryForList("""
                SELECT d.delivery_id AS id, d.delivery_type AS kind, d.dept_name AS deptName,
                       w.warehouse_id AS sourceId, w.dept_id AS deptId
                  FROM spd_delivery_order d
                  JOIN department_requisition dr ON dr.requisition_no=d.requisition_no
                  JOIN warehouse w ON w.warehouse_id=dr.source_warehouse_id AND w.status=1 AND w.deleted=0
                 WHERE d.delivery_no=? AND IF(d.status='refused','signed',d.status)=? FOR UPDATE
                """, deliveryNo,timeout?"released":"signed");
        if (orders.size()!=1) throw new IllegalArgumentException("找不到可核验的原配送单");
        var order = orders.get(0);
        if (!timeout && !accessService.isUnrestricted()) {
            if (!(order.get("deptId") instanceof Number dept))
                throw new org.springframework.security.access.AccessDeniedException("无来源库权限");
            accessService.requireDepartment(dept.longValue());
        }
        long id = ((Number) order.get("id")).longValue();
        long source = ((Number) order.get("sourceId")).longValue();
        if ("package".equals(order.get("kind"))) {
            var labels = jdbcTemplate.queryForList("""
                    SELECT q.label_id FROM quota_package_label q
                      JOIN spd_delivery_package_binding b ON b.label_id=q.label_id
                     WHERE b.delivery_id=? AND b.returned=1 AND b.recalled=0 AND q.warehouse_id=?
                       AND q.status='return_pending' AND BINARY q.label_no=? AND q.package_quantity=?
                       AND NOT EXISTS (SELECT 1 FROM spd_delivery_package_binding n
                                        WHERE n.label_id=q.label_id AND n.binding_id>b.binding_id)
                       AND NOT EXISTS (SELECT 1 FROM quota_package_label_source src JOIN inventory_batch ib
                                        ON ib.batch_id=src.batch_id WHERE src.label_id=q.label_id AND ib.expire_date<CURRENT_DATE)
                     FOR UPDATE
                    """,Long.class,id,source,code,quantity);
            if (labels.size()!=1) throw new IllegalArgumentException("未匹配待退回标签、数量或批次已过期");
            Long label = labels.get(0);
            if (jdbcTemplate.update("UPDATE quota_package_label SET status='available',version=version+1 WHERE label_id=? AND status='return_pending'",label)!=1)
                throw new IllegalStateException("标签已处理");
            support.writePackageEvent(jdbcTemplate,label,"return_verified","return_pending","available",quantity,"实物返仓核验 "+deliveryNo);
            quotaPackageTraceFlowService.transitionLabel(label,"available","return_verified","返仓核验",deliveryNo,null,null,"实物核验通过",56);
        } else {
            var rows = jdbcTemplate.queryForList("""
                    SELECT r.reservation_id AS id,r.balance_id AS balanceId,r.trace_code_id AS traceId,r.quantity
                      FROM spd_delivery_reservation r
                      JOIN inventory_batch ib ON ib.batch_id=r.batch_id AND ib.product_id=r.product_id
                      JOIN inventory_balance bal ON bal.balance_id=r.balance_id AND bal.warehouse_id=r.warehouse_id
                           AND bal.batch_id=r.batch_id AND bal.product_id=r.product_id
                      LEFT JOIN udi_trace_code tc ON tc.trace_code_id=r.trace_code_id
                     WHERE r.delivery_id=? AND r.warehouse_id=? AND r.status='return_pending'
                       AND (ib.expire_date IS NULL OR ib.expire_date>=CURRENT_DATE)
                       AND BINARY IF(r.trace_code_id IS NULL,ib.system_batch_no,tc.unique_code)=?
                     ORDER BY r.reservation_id FOR UPDATE
                    """,id,source,code);
            if (rows.isEmpty() || quantity.compareTo(rows.stream().map(r -> (BigDecimal)r.get("quantity"))
                    .reduce(BigDecimal.ZERO,BigDecimal::add))!=0) throw new IllegalArgumentException("待退回批次、唯一码或数量不符");
            for (var row : rows) {
                if (row.get("traceId") instanceof Number trace) {
                    if (jdbcTemplate.queryForList("""
                            SELECT trace_code_id FROM inventory_batch_trace_code WHERE trace_code_id=?
                               AND current_warehouse_id=? AND lifecycle_status='delivery_picked' FOR UPDATE
                            """,Long.class,trace.longValue(),source).size()!=1) throw new IllegalArgumentException("唯一码状态异常");
                    traceFlowService.returnPickedUnit(id,trace.longValue(),source,deliveryNo,String.valueOf(order.get("deptName")));
                }
                if (jdbcTemplate.update("UPDATE spd_delivery_reservation SET status='released' WHERE reservation_id=? AND status='return_pending'",row.get("id"))!=1)
                    throw new IllegalStateException("预占已处理");
                support.releaseLockedToAvailable(((Number)row.get("balanceId")).longValue(),(BigDecimal)row.get("quantity"));
            }
        }
        if (!timeout && jdbcTemplate.update("""
            UPDATE spd_delivery_order d SET verified_at=NOW()
             WHERE d.delivery_id=? AND d.refusal_action IS NOT NULL AND d.verified_at IS NULL
               AND NOT EXISTS(SELECT 1 FROM spd_delivery_reservation r WHERE r.delivery_id=d.delivery_id AND r.status='return_pending')
               AND NOT EXISTS(SELECT 1 FROM spd_delivery_package_binding b JOIN quota_package_label q ON q.label_id=b.label_id
                              WHERE b.delivery_id=d.delivery_id AND q.status='return_pending')
            """,id)==1) {
            // Close only the verified refused quantity. The bound line retains the original demand.
            jdbcTemplate.update("""
                UPDATE shortage_replenishment_task t JOIN department_requisition_item i ON i.shortage_task_id=t.task_id
                  JOIN spd_delivery_order d ON d.requisition_item_id=i.item_id
                   SET t.status=IF(t.replenish_qty-t.fulfilled_qty<=d.quantity,'closed','pending_replenish'),
                       t.replenish_qty=GREATEST(t.fulfilled_qty,t.replenish_qty-d.quantity)
                 WHERE d.delivery_id=? AND d.refusal_action='close' AND t.status='pending_replenish'
                """,id);
            jdbcTemplate.update("""
                UPDATE spd_delivery_order SET status='released',released_at=NOW(),released_by=?
                WHERE delivery_id=? AND refusal_action='resend'
                """,support.operatorId(),id);
            jdbcTemplate.update("""
                UPDATE department_requisition r JOIN spd_delivery_order d ON d.requisition_no=r.requisition_no
                SET r.status='partial_picked' WHERE d.delivery_id=? AND d.refusal_action='resend' AND r.status='picked'
                """,id);
            jdbcTemplate.update("""
                UPDATE department_requisition_item i JOIN spd_delivery_order d ON d.requisition_item_id=i.item_id
                   SET i.picked_quantity=GREATEST(0,i.picked_quantity-d.quantity)
                 WHERE d.delivery_id=? AND d.refusal_action='resend' AND d.delivery_type='unique_code'
                """,id);
        }
        support.writeAudit("delivery","verify_return",id,deliveryNo,"实物返仓核验 "+code+" 数量 "+quantity);
        return Map.of("deliveryNo",deliveryNo,"verifiedQuantity",quantity);
    }

    public static final class SignConflict extends RuntimeException {
        public final Map<String, Object> receipt;
        SignConflict(Map<String, Object> receipt) {
            super("签收请求与原回执不一致，请核对配送单");
            this.receipt = receipt;
        }
    }

    static String signDigest(Map<String, Object> body) {
        if (body == null) return "";
        StringBuilder canonical = new StringBuilder(Objects.toString(body.get("signMode"), "partial"));
        for (String key:List.of("boxCode","signature","refusalAction","refusalReason")) if (body.containsKey(key)) {
            String value=Objects.toString(body.get(key),"");
            canonical.append('|').append(key).append(':').append(value.length()).append(':').append(value);
        }
        for (String key : List.of("labelNos", "uniqueCodes", "traceCodeIds", "signedQuantity")) {
            if (!body.containsKey(key)) continue;
            canonical.append('|').append(key);
            Object value = body.get(key);
            if (value instanceof List<?> codes) {
                codes.stream().map(String::valueOf).map(String::trim).sorted()
                        .forEach(code -> canonical.append(':').append(code.length()).append(':').append(code));
            } else if ("signedQuantity".equals(key) && value != null) {
                canonical.append(':').append(new BigDecimal(value.toString()).stripTrailingZeros());
            } else return "";
        }
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static void validateSignSelection(Map<String, Object> body, boolean packages, boolean highValue) {
        if (body == null) throw new IllegalArgumentException("请明确签收方式");
        boolean all = "all".equals(body.get("signMode"));
        if (body.containsKey("signMode") && !all && !"partial".equals(body.get("signMode"))) {
            throw new IllegalArgumentException("签收方式无效");
        }
        int supplied = 0;
        for (String key : List.of("labelNos", "uniqueCodes", "traceCodeIds", "signedQuantity")) {
            if (!body.containsKey(key)) continue;
            supplied++;
            boolean expected = packages ? "labelNos".equals(key) : highValue
                    ? ("uniqueCodes".equals(key) || "traceCodeIds".equals(key)) : "signedQuantity".equals(key);
            if (!expected || body.get(key) == null) throw new IllegalArgumentException("签收明细与配送类型不符");
            if ("signedQuantity".equals(key)) {
                if (body.get(key).toString().isBlank()) throw new IllegalArgumentException("请填写签收数量");
            } else if (!(body.get(key) instanceof List<?> codes) || codes.isEmpty()
                    || codes.stream().anyMatch(code -> "traceCodeIds".equals(key)
                        ? !(code instanceof Integer || code instanceof Long) : !(code instanceof String s) || s.isBlank())
                    || stringList(codes).size() != codes.size()) {
                throw new IllegalArgumentException("签收清单不能为空、重复或包含无效标识");
            }
        }
        if (supplied != (all ? 0 : 1)) throw new IllegalArgumentException("请明确整单签收或指定一种签收明细");
    }

    private List<Long> selectedTraceIds(Map<String, Object> body, List<Map<String, Object>> bound) {
        List<String> uniqueCodes = stringList(body == null ? null : body.get("uniqueCodes"));
        List<Long> selected = new ArrayList<>();
        if (body != null && body.get("traceCodeIds") instanceof List<?> raw) {
            for (Object value : raw) {
                if (value instanceof Number number) selected.add(number.longValue());
            }
        }
        for (String uniqueCode : uniqueCodes) {
            Long id = bound.stream()
                    .filter(row -> uniqueCode.equals(String.valueOf(row.get("uniqueCode"))))
                    .map(row -> ((Number) row.get("traceCodeId")).longValue())
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("唯一码 " + uniqueCode + " 不属于该配送单"));
            selected.add(id);
        }
        if (selected.isEmpty()) return null;
        java.util.Set<Long> boundIds = new java.util.LinkedHashSet<>();
        bound.forEach(row -> boundIds.add(((Number) row.get("traceCodeId")).longValue()));
        if (!boundIds.containsAll(selected)) {
            throw new IllegalArgumentException("签收唯一码不属于该配送单");
        }
        return new ArrayList<>(new java.util.LinkedHashSet<>(selected));
    }

    private int signReservedHighValue(Long deliveryId, Long productId, Long sourceWarehouseId,
                                      Long destinationWarehouseId, String deliveryNo, String deptName,
                                      List<Long> selectedTraceIds, List<Map<String, Object>> reservations) {
        int signed = 0;
        for (Map<String, Object> reservation : reservations) {
            Long reservationId = ((Number) reservation.get("reservationId")).longValue();
            Long balanceId = ((Number) reservation.get("balanceId")).longValue();
            Long batchId = ((Number) reservation.get("batchId")).longValue();
            Long traceCodeId = ((Number) reservation.get("traceCodeId")).longValue();
            BigDecimal quantity = (BigDecimal) reservation.get("quantity");
            boolean take = selectedTraceIds == null || selectedTraceIds.contains(traceCodeId);
            if (!take) {
                jdbcTemplate.update("UPDATE spd_delivery_reservation SET status = 'return_pending' WHERE reservation_id = ?",
                        reservationId);
                continue;
            }
            Long outEvent = support.consumeLocked(balanceId, sourceWarehouseId, productId, batchId, quantity,
                    "warehouse_transfer_out", "spd_delivery_order", deliveryId, "高值耗材签收出库");
            Long inEvent = support.receiveAvailable(destinationWarehouseId, productId, batchId, quantity,
                    "warehouse_transfer_in", "spd_delivery_order", deliveryId, "高值耗材签收入科室库房");
            List<com.hospital.spd.common.service.InventoryEventCommand.TraceLink> links = List.of(
                    new com.hospital.spd.common.service.InventoryEventCommand.TraceLink(
                            traceCodeId, "high_value_unit", quantity));
            if (outEvent != null) support.linkInventoryEventTraceCodes(outEvent, links);
            if (inEvent != null) support.linkInventoryEventTraceCodes(inEvent, links);
            traceFlowService.markSignedUnit(traceCodeId, productId, sourceWarehouseId, deliveryNo,
                    destinationWarehouseId, deptName, deptName);
            jdbcTemplate.update("UPDATE spd_delivery_reservation SET status = 'signed', signed_at = NOW() WHERE reservation_id = ?",
                    reservationId);
            signed += 1;
        }
        if (selectedTraceIds != null && selectedTraceIds.size() != signed) {
            throw new IllegalArgumentException("签收唯一码与预占记录不一致");
        }
        return signed;
    }

    private Map<String, Object> requireDeliveryRoute(String requisitionNo) {
        Map<String, Object> route = RequisitionRoute.lock(jdbcTemplate, requisitionNo);
        if (!accessService.isUnrestricted()) accessService.requireDepartment(((Number) route.get("deptId")).longValue());
        return route;
    }

    private BigDecimal signedQuantity(Map<String, Object> body, BigDecimal deliveredQuantity) {
        Object raw = body == null ? null : body.get("signedQuantity");
        if (raw == null || String.valueOf(raw).isBlank()) return deliveredQuantity;
        BigDecimal signed;
        try {
            signed = new BigDecimal(String.valueOf(raw));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("签收数量格式不正确");
        }
        com.hospital.spd.common.QuantityRules.positive(signed, "签收数量");
        if (signed.compareTo(deliveredQuantity) > 0) {
            throw new IllegalArgumentException("签收数量不能超过配送数量");
        }
        return signed;
    }

    private void signLooseDelivery(Long deliveryId, String productCode, Long sourceId, Long destinationId,
                                   BigDecimal deliveredQuantity, BigDecimal signedQuantity) {
        List<Map<String, Object>> reservations = jdbcTemplate.queryForList("""
                SELECT reservation_id AS reservationId, balance_id AS balanceId, batch_id AS batchId, quantity,
                       warehouse_id AS warehouseId, product_id AS productId
                  FROM spd_delivery_reservation
                 WHERE delivery_id = ? AND status = 'reserved'
                 ORDER BY reservation_id
                 FOR UPDATE
                """, deliveryId);
        if (!reservations.isEmpty()) {
            Long productId = ((Number) findProduct(productCode).get("productId")).longValue();
            signReservedLoose(deliveryId, productId, sourceId, destinationId, reservations, deliveredQuantity, signedQuantity);
            return;
        }
        signLegacyLooseDelivery(deliveryId, sourceId, destinationId, deliveredQuantity, signedQuantity);
    }

    private void signReservedLoose(Long deliveryId, Long productId, Long sourceId, Long destinationId,
                                   List<Map<String, Object>> reservations, BigDecimal deliveredQuantity,
                                   BigDecimal signedQuantity) {
        BigDecimal total = reservations.stream().map(row -> (BigDecimal) row.get("quantity"))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.compareTo(deliveredQuantity) != 0 || reservations.stream().anyMatch(row ->
                !sourceId.equals(((Number) row.get("warehouseId")).longValue())
                || !productId.equals(((Number) row.get("productId")).longValue()))) {
            throw new IllegalArgumentException("预占库房、商品或数量与配送单不符，请核对原单");
        }
        BigDecimal remaining = signedQuantity;
        for (Map<String, Object> reservation : reservations) {
            BigDecimal reserved = (BigDecimal) reservation.get("quantity");
            BigDecimal take = reserved.min(remaining);
            Long balanceId = ((Number) reservation.get("balanceId")).longValue();
            Long batchId = ((Number) reservation.get("batchId")).longValue();
            Long reservationId = ((Number) reservation.get("reservationId")).longValue();
            if (take.signum() > 0) {
                Long eventId = support.consumeLocked(balanceId, sourceId, productId, batchId, take,
                        "delivery_loose_out", "spd_delivery_order", deliveryId,
                        "partial or full loose delivery signing out");
                jdbcTemplate.update("""
                        INSERT INTO spd_delivery_batch
                          (delivery_id, source_event_id, source_warehouse_id, product_id, batch_id, quantity)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """, deliveryId, eventId, sourceId, productId, batchId, take);
                support.receiveAvailable(destinationId, productId, batchId, take,
                        "delivery_sign_in", "spd_delivery_order", deliveryId, "loose delivery signed into department");
                // Keep the actual signed quantity positive. Only a split batch needs a second row.
                jdbcTemplate.update("""
                        UPDATE spd_delivery_reservation SET quantity=?, status='signed', signed_at=NOW()
                         WHERE reservation_id=?
                        """, take, reservationId);
                remaining = remaining.subtract(take);
            }
            BigDecimal released = reserved.subtract(take);
            if (released.signum() > 0) {
                if (take.signum() == 0) {
                    jdbcTemplate.update("UPDATE spd_delivery_reservation SET status='return_pending' WHERE reservation_id=?",
                            reservationId);
                } else {
                    jdbcTemplate.update("""
                            INSERT INTO spd_delivery_reservation
                              (delivery_id, warehouse_id, product_id, batch_id, balance_id, quantity, status, created_at)
                            SELECT delivery_id, warehouse_id, product_id, batch_id, balance_id, ?, 'return_pending', created_at
                              FROM spd_delivery_reservation WHERE reservation_id=?
                            """, released, reservationId);
                }
            }
        }
    }

    private void signLegacyLooseDelivery(Long deliveryId, Long sourceId, Long destinationId,
                                         BigDecimal deliveredQuantity, BigDecimal signedQuantity) {
        List<Map<String, Object>> batches = jdbcTemplate.queryForList("""
                SELECT source_warehouse_id AS sourceWarehouseId, product_id AS productId,
                       batch_id AS batchId, quantity
                  FROM spd_delivery_batch WHERE delivery_id = ? ORDER BY source_event_id FOR UPDATE
                """, deliveryId);
        BigDecimal total = batches.stream().map(row -> (BigDecimal) row.get("quantity"))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (batches.isEmpty() || total.compareTo(deliveredQuantity) != 0 || batches.stream().anyMatch(row ->
                !sourceId.equals(((Number) row.get("sourceWarehouseId")).longValue())
                        || ((BigDecimal) row.get("quantity")).signum() <= 0)) {
            throw new IllegalArgumentException("配送原扣减批次缺失或数量不一致，请核对历史配送单");
        }
        BigDecimal remaining = signedQuantity;
        for (Map<String, Object> batch : batches) {
            BigDecimal batchQuantity = (BigDecimal) batch.get("quantity");
            BigDecimal take = batchQuantity.min(remaining);
            Long productId = ((Number) batch.get("productId")).longValue();
            Long batchId = ((Number) batch.get("batchId")).longValue();
            if (take.signum() > 0) {
                support.receiveAvailable(destinationId, productId, batchId, take,
                        "delivery_sign_in", "spd_delivery_order", deliveryId, "配送原拣配批次签收入库");
                remaining = remaining.subtract(take);
            }
            BigDecimal back = batchQuantity.subtract(take);
            if (back.signum() > 0) {
                support.receiveAvailable(sourceId, productId, batchId, back,
                        "delivery_loose_return_in", "spd_delivery_order", deliveryId,
                        "部分签收未签数量退回一级库");
            }
        }
    }

    private boolean hasDeliveredPackageBindings(Long deliveryId) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                  FROM spd_delivery_package_binding b
                  JOIN quota_package_label qpl ON qpl.label_id = b.label_id
                 WHERE b.delivery_id = ? AND qpl.status = 'delivered' AND b.recalled = 0 AND b.returned = 0
                """, Integer.class, deliveryId);
        return count != null && count > 0;
    }
    private BigDecimal receiveSignedPackages(Long deliveryId, String deliveryNo, Long sourceWarehouseId,
                                             Long destinationWarehouseId, Map<String, Object> body) {
        List<Map<String, Object>> bindings = jdbcTemplate.queryForList("""
                SELECT b.label_id AS labelId, q.label_no AS labelNo, b.package_quantity AS packageQuantity
                  FROM spd_delivery_package_binding b
                  JOIN quota_package_label q ON q.label_id = b.label_id
                 WHERE b.delivery_id = ? AND b.recalled = 0 AND b.returned = 0
                 FOR UPDATE
                """, deliveryId);
        if (bindings.isEmpty()) {
            throw new IllegalArgumentException("配送定数包绑定缺失，请核对原单");
        }
        List<String> requestedLabelNos = body == null ? List.of() : stringList(body.get("labelNos"));
        java.util.Set<Long> selected = new java.util.LinkedHashSet<>();
        if (requestedLabelNos.isEmpty()) {
            bindings.forEach(binding -> selected.add(((Number) binding.get("labelId")).longValue()));
        } else {
            for (String labelNo : requestedLabelNos) {
                Map<String, Object> binding = bindings.stream()
                        .filter(row -> labelNo.equals(String.valueOf(row.get("labelNo"))))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("标签 " + labelNo + " 不属于该配送单"));
                selected.add(((Number) binding.get("labelId")).longValue());
            }
        }
        Integer invalid = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM spd_delivery_package_binding b
                  LEFT JOIN quota_package_label q ON q.label_id = b.label_id
                 WHERE b.delivery_id = ? AND b.recalled = 0 AND b.returned = 0 AND (
                   q.label_id IS NULL OR q.status <> 'delivered' OR q.trace_code_id IS NULL
                   OR q.warehouse_id <> ? OR q.product_id <> b.product_id
                   OR q.package_quantity <> b.package_quantity
                   OR b.package_quantity <= 0
                   OR (SELECT COALESCE(SUM(s.source_qty), 0) FROM quota_package_label_source s
                        WHERE s.label_id = b.label_id) <> b.package_quantity
                   OR EXISTS (SELECT 1 FROM quota_package_label_source s
                        LEFT JOIN inventory_batch ib ON ib.batch_id = s.batch_id
                       WHERE s.label_id = b.label_id AND
                         (s.source_qty <= 0 OR s.warehouse_id <> ? OR ib.batch_id IS NULL OR ib.product_id <> b.product_id)))
                """, Integer.class, deliveryId, sourceWarehouseId, sourceWarehouseId);
        if (invalid != null && invalid > 0) {
            throw new IllegalArgumentException("配送定数包来源批次、数量或状态不完整，请核对全部标签");
        }
        for (Map<String, Object> binding : bindings) {
            Long labelId = ((Number) binding.get("labelId")).longValue();
            if (selected.contains(labelId)) continue;
            BigDecimal packageQuantity = (BigDecimal) binding.get("packageQuantity");
            int returned = jdbcTemplate.update("""
                    UPDATE quota_package_label SET status = 'return_pending', version = version + 1
                     WHERE label_id = ? AND status = 'delivered'
                    """, labelId);
            if (returned != 1 || jdbcTemplate.update("""
                    UPDATE spd_delivery_package_binding SET returned = 1
                     WHERE delivery_id = ? AND label_id = ? AND returned = 0 AND recalled = 0
                    """, deliveryId, labelId) != 1) {
                throw new IllegalStateException("退回定数包的状态已变化，请刷新重试");
            }
            support.writePackageEvent(jdbcTemplate, labelId, "delivery_partial_return", "delivered", "return_pending",
                    packageQuantity.negate(), "delivery " + deliveryNo + " partial signing pending return");
            quotaPackageTraceFlowService.transitionLabel(labelId, "return_pending", "delivery_partial_return",
                    "部分签收待核验", deliveryNo, null, null, "未签定数包待实物返仓核验", 55);
        }
        List<Map<String, Object>> sources = jdbcTemplate.queryForList("""
                SELECT b.label_id AS labelId, b.product_id AS productId,
                       s.batch_id AS batchId, s.source_qty AS sourceQty, qpl.trace_code_id AS traceCodeId
                  FROM spd_delivery_package_binding b
                  JOIN quota_package_label_source s ON s.label_id = b.label_id
                  JOIN quota_package_label qpl ON qpl.label_id = b.label_id AND qpl.status = 'delivered'
                 WHERE b.delivery_id = ? AND b.recalled = 0 AND b.returned = 0
                 FOR UPDATE
                """, deliveryId);
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("配送定数包缺少来源批次，请核对原单");
        }
        List<Long> signedLabelIds = new ArrayList<>();
        BigDecimal signedQuantity = BigDecimal.ZERO;
        for (Map<String, Object> source : sources) {
            Long labelId = ((Number) source.get("labelId")).longValue();
            if (!selected.contains(labelId)) continue;
            if (!signedLabelIds.contains(labelId)) requirePackageEligible(labelId);
            Long inventoryEventId = support.receiveAvailable(destinationWarehouseId,
                    ((Number) source.get("productId")).longValue(),
                    ((Number) source.get("batchId")).longValue(),
                    (BigDecimal) source.get("sourceQty"),
                    "quota_package_delivery_sign_in", "spd_delivery_order", deliveryId,
                    "signed quota package received into department warehouse");
            Long traceCodeId = longValue(source.get("traceCodeId"));
            if (traceCodeId == null) throw new IllegalArgumentException("定数包追溯标识缺失");
            support.linkInventoryEventTraceCodes(inventoryEventId, List.of(
                    new com.hospital.spd.common.service.InventoryEventCommand.TraceLink(
                            traceCodeId, "quota_package", (BigDecimal) source.get("sourceQty"))));
            jdbcTemplate.update("UPDATE quota_package_label_source SET warehouse_id = ? WHERE label_id = ? AND batch_id = ?",
                    destinationWarehouseId, labelId, source.get("batchId"));
            if (!signedLabelIds.contains(labelId)) {
                signedLabelIds.add(labelId);
            }
            signedQuantity = signedQuantity.add((BigDecimal) source.get("sourceQty"));
        }
        for (Long labelId : signedLabelIds) {
            jdbcTemplate.update("UPDATE quota_package_label SET warehouse_id = ?, status = 'signed', version = version + 1 WHERE label_id = ? AND status = 'delivered'",
                    destinationWarehouseId, labelId);
            support.writePackageEvent(jdbcTemplate, labelId, "delivery_sign", "delivered", "signed", BigDecimal.ZERO,
                    "delivery " + deliveryNo + " signed into department warehouse");
            quotaPackageTraceFlowService.completeSign(labelId, deliveryNo);
        }
        BigDecimal selectedPackageQuantity = bindings.stream()
                .filter(binding -> selected.contains(((Number) binding.get("labelId")).longValue()))
                .map(binding -> (BigDecimal) binding.get("packageQuantity"))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (selectedPackageQuantity.compareTo(signedQuantity) != 0) {
            throw new IllegalArgumentException("定数包签收数量与标签来源数量不一致，请核对配送单");
        }
        return signedQuantity;
    }
    private Map<String, Object> findRequisitionItemForPicking(String requisitionNo, Long itemId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT dr.requisition_id AS requisitionId, dr.dept_id AS deptId, dr.status, sd.dept_name AS deptName,
                       dri.item_id AS itemId, dri.product_id AS productId, dri.quantity,
                       dr.source_warehouse_id AS sourceWarehouseId, dr.warehouse_id AS destinationWarehouseId,
                       dri.item_type AS itemType, dri.quota_template_id AS quotaTemplateId,
                       dri.quota_template_version AS quotaTemplateVersion,
                       dri.quota_package_quantity AS quotaPackageQuantity, dri.quota_package_unit AS quotaPackageUnit
                  FROM department_requisition dr
                  JOIN sys_dept sd ON sd.dept_id = dr.dept_id
                  JOIN department_requisition_item dri ON dri.requisition_id = dr.requisition_id
                 WHERE dr.requisition_no = ?
                   AND dri.item_id = ?
                   AND dr.status IN ('approved', 'partial_picked')
                 LIMIT 1
                 FOR UPDATE
                """, requisitionNo, itemId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("申领明细尚未审批或已全部拣配");
        }
        if (!accessService.isUnrestricted()) {
            accessService.requireDepartment(((Number) rows.get(0).get("deptId")).longValue());
        }
        return rows.get(0);
    }

    private void requireItemAccess(Long itemId) {
        List<Long> deptIds = jdbcTemplate.queryForList("""
                SELECT dr.dept_id FROM department_requisition_item dri
                  JOIN department_requisition dr ON dr.requisition_id = dri.requisition_id
                """ + RequisitionRoute.JOINS + " WHERE dri.item_id = ?", Long.class, itemId);
        if (deptIds.size() != 1) throw new IllegalArgumentException("申领明细不存在");
        if (!accessService.isUnrestricted()) accessService.requireDepartment(deptIds.get(0));
    }

    private BigDecimal pickedQuantity(Long itemId) {
        if (!jdbcTemplate.queryForList("""
                SELECT delivery_id FROM spd_delivery_order WHERE requisition_item_id=?
                 AND refusal_action IS NOT NULL AND verified_at IS NULL FOR UPDATE
                """,Long.class,itemId).isEmpty()) throw new IllegalArgumentException("拒收实物尚未全部核验");
        BigDecimal picked = jdbcTemplate.queryForObject("""
                SELECT (
                    SELECT COALESCE(SUM(package_quantity), 0)
                      FROM spd_delivery_package_binding
                     WHERE requisition_item_id = ? AND recalled = 0 AND returned = 0
                  ) + (
                    SELECT COUNT(*)
                      FROM department_requisition_trace_code rt
                      JOIN spd_delivery_trace_code dt ON dt.trace_code_id = rt.trace_code_id AND dt.recalled = 0
                     WHERE rt.requisition_item_id = ?
                  ) + (
                    SELECT COALESCE(SUM(quantity), 0)
                      FROM spd_delivery_order
                     WHERE requisition_item_id = ? AND (delivery_type = 'loose' OR (refusal_action='close' AND verified_at IS NOT NULL))
                       AND status<>'released'
                  )
                """, BigDecimal.class, itemId, itemId, itemId);
        return picked == null ? BigDecimal.ZERO : picked;
    }

    private List<Map<String, Object>> findLabelsForUpdate(List<String> labelNos) {
        String placeholders = String.join(",", labelNos.stream().map(label -> "?").toList());
        return jdbcTemplate.queryForList("""
                SELECT qpl.label_id AS labelId, qpl.label_no AS labelNo, qpl.status,
                       qpl.warehouse_id AS warehouseId, qpl.product_id AS productId,
                       qpl.package_quantity AS packageQuantity, qpl.template_id AS templateId,
                       t.version_no AS templateVersion,
                       (SELECT ti.unit FROM quota_package_template_item ti WHERE ti.template_id = qpl.template_id
                         AND ti.product_id = qpl.product_id AND ti.deleted = 0 LIMIT 1) AS packageUnit,
                       p.product_code AS productCode, p.product_name AS productName
                  FROM quota_package_label qpl
                  JOIN product p ON p.product_id = qpl.product_id
                  JOIN quota_package_template t ON t.template_id = qpl.template_id
                 WHERE qpl.label_no IN (%s)
                 FOR UPDATE
                """.formatted(placeholders), labelNos.toArray());
    }

    private void validateLabelSet(List<Map<String, Object>> labels, List<String> labelNos, Long warehouseId) {
        if (labels.size() != labelNos.size()) {
            throw new IllegalArgumentException("部分定数包标签不存在，请重新选择");
        }
        for (Map<String, Object> label : labels) {
            if (!"available".equals(String.valueOf(label.get("status")))) {
                throw new IllegalArgumentException("只有可用的定数包标签才能拣配");
            }
            if (((Number) label.get("warehouseId")).longValue() != warehouseId) {
                throw new IllegalArgumentException("所选定数包必须属于本次来源库房");
            }
        }
    }

    private void requirePackageEligible(Long labelId) {
        QuotaPackageSources.requireSingleLot(jdbcTemplate, labelId);
        List<Long> expired = jdbcTemplate.queryForList("""
                SELECT batch.batch_id FROM quota_package_label_source source
                  JOIN inventory_batch batch ON batch.batch_id = source.batch_id
                 WHERE source.label_id = ? AND batch.expire_date < CURRENT_DATE FOR SHARE
                """, Long.class, labelId);
        if (!expired.isEmpty()) throw new IllegalArgumentException("定数包来源批次已过期，不能拣配或签收入可用库存");
    }

    private record DeliveryRouteNames(String department, String warehouse) {}

    private record DeliveryGoods(String productCode, String productName, BigDecimal quantity) {}

    public void requireWaveClaim(Long itemId) {
        checkWaveClaim(itemId,false);
    }

    private void checkWaveClaim(Long itemId,boolean lock) {
        if(!jdbcTemplate.queryForList("""
                SELECT item_id FROM department_requisition_item
                 WHERE item_id=? AND wave_no IS NOT NULL AND (wave_owner IS NULL OR NOT (wave_owner <=> ?))
                """+(lock?" FOR UPDATE":""),itemId,support.operatorId()).isEmpty())
            throw new IllegalArgumentException("请先本人认领波次明细");
    }

    private Long insertDelivery(String deliveryType, String deliveryNo, String requisitionNo, Long requisitionItemId,
                                DeliveryRouteNames route, DeliveryGoods goods) {
        checkWaveClaim(requisitionItemId,true);
        var keyHolder = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO spd_delivery_order (
                      delivery_no, requisition_no, requisition_item_id, delivery_type,
                      dept_name, warehouse_name, product_code, product_name, quantity, status, requisition_type, destination_warehouse_id,picker_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'picked',
                              (SELECT requisition_type FROM department_requisition WHERE requisition_no = ?),
                              (SELECT warehouse_id FROM department_requisition WHERE requisition_no = ?),?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, deliveryNo);
            ps.setString(2, requisitionNo);
            ps.setLong(3, requisitionItemId);
            ps.setString(4, deliveryType);
            ps.setString(5, route.department());
            ps.setString(6, route.warehouse());
            ps.setString(7, goods.productCode());
            ps.setString(8, goods.productName());
            ps.setBigDecimal(9, goods.quantity());
            ps.setString(10, requisitionNo);
            ps.setString(11, requisitionNo);
            ps.setObject(12, support.operatorId());
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    private Map<String, Object> findProductByProductId(Long productId) {
        return jdbcTemplate.queryForMap("""
                SELECT product_code AS productCode, product_name AS productName
                  FROM product WHERE product_id = ?
                """, productId);
    }

    private void updateRequisitionPickStatus(Long requisitionId) {
        BigDecimal remaining = jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(GREATEST(dri.quantity - COALESCE(picked.picked_qty, 0), 0)), 0)
                  FROM department_requisition_item dri
                  LEFT JOIN (
                    SELECT requisition_item_id, SUM(picked_qty) AS picked_qty
                      FROM (
                        SELECT requisition_item_id, SUM(package_quantity) AS picked_qty
                          FROM spd_delivery_package_binding WHERE recalled = 0 AND returned = 0
                         GROUP BY requisition_item_id
                        UNION ALL
                        SELECT rt.requisition_item_id, COUNT(*) AS picked_qty
                          FROM department_requisition_trace_code rt
                          JOIN spd_delivery_trace_code dt ON dt.trace_code_id = rt.trace_code_id AND dt.recalled = 0
                         GROUP BY rt.requisition_item_id
                        UNION ALL
                        SELECT requisition_item_id, SUM(quantity) AS picked_qty
                          FROM spd_delivery_order
                         WHERE (delivery_type = 'loose' OR (refusal_action='close' AND verified_at IS NOT NULL))
                           AND status<>'released'
                         GROUP BY requisition_item_id
                      ) picked_sources
                     GROUP BY requisition_item_id
                  ) picked ON picked.requisition_item_id = dri.item_id
                 WHERE dri.requisition_id = ?
                """, BigDecimal.class, requisitionId);
        jdbcTemplate.update("""
                UPDATE department_requisition
                   SET status = ?
                 WHERE requisition_id = ?
                """, remaining != null && remaining.compareTo(BigDecimal.ZERO) <= 0 ? "picked" : "partial_picked", requisitionId);
    }



    private Map<String, Object> findProduct(String productCode) {
        return jdbcTemplate.queryForMap("""
                SELECT product_id AS productId, product_code AS productCode, product_name AS productName,
                       unit, purchase_price AS purchasePrice, is_high_value AS highValue
                  FROM product WHERE product_code = ? AND deleted = 0 AND status = 1
                """, productCode);
    }

    private Long findDepartmentWarehouseId(String deptName, Long sourceWarehouseId) {
        List<Long> ids = jdbcTemplate.queryForList("""
                SELECT w.warehouse_id
                  FROM warehouse w
                  JOIN sys_dept d ON d.dept_id = w.dept_id
                 WHERE d.dept_name = ? AND w.warehouse_id <> ?
                   AND d.deleted = 0 AND d.status = 1 AND w.deleted = 0 AND w.status = 1
                 ORDER BY w.warehouse_id
                 LIMIT 1
                """, Long.class, deptName, sourceWarehouseId);
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("科室“" + deptName + "”未配置对应的科室库房，请先完成科室库房关联");
        }
        return ids.get(0);
    }

    private static String text(Map<String, Object> body, String key, String fallback) {
        Object value = body.get(key);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value).trim();
    }

    private static BigDecimal decimal(Map<String, Object> body, String key, BigDecimal fallback) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) return fallback;
        return new BigDecimal(String.valueOf(value));
    }

    private static String requireText(Map<String, Object> body, String key) {
        String value = text(body, key, "");
        if (value.isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value;
    }

    private static Long longValue(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        return Long.valueOf(String.valueOf(value));
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream()
                    .map(String::valueOf)
                    .map(String::trim)
                    .filter(item -> !item.isBlank())
                    .distinct()
                    .toList();
        }
        if (value == null || String.valueOf(value).isBlank()) {
            return List.of();
        }
        return List.of(String.valueOf(value).trim());
    }
}
