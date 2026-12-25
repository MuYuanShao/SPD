package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.QuantityRules;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.supplychain.PurchaseOrderActionRequest;
import com.hospital.spd.supplychain.PurchaseDemandConversion;
import com.hospital.spd.supplychain.PurchaseOrderItemRequest;
import com.hospital.spd.supplychain.PurchaseOrderRequest;
import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.system.service.FieldOptionService;
import static com.hospital.spd.common.service.DocumentKind.*;
import static com.hospital.spd.common.SqlHelper.isBlank;
import static com.hospital.spd.common.SqlHelper.nullIfBlank;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Coordinates purchase demands, orders, and order status transitions before receiving.
 */
@Service
public class PurchaseOrderService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ProcurementControlService controls;
    private static final List<Integer> SMART_REPLENISHMENT_PERIOD_DAYS = List.of(5, 15, 30, 45, 60);

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final PurchaseFlowCommandRunner purchaseFlow;
    private final DataScopeService dataScopeService;
    private final OperatorContextProvider operatorContextProvider;
    private final PurchasePermissionGuard permissionGuard;
    private final AuditLogService auditLogService;
    private final FieldOptionService fieldOptions;

    public PurchaseOrderService(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support, OperatorContext::system, new DataScopeService(OperatorContext::system));
    }

    public PurchaseOrderService(JdbcTemplate jdbcTemplate,
                                SupplyChainSupport support,
                                OperatorContextProvider operatorContextProvider) {
        this(jdbcTemplate, support, operatorContextProvider, new DataScopeService(operatorContextProvider));
    }

    @Autowired
    public PurchaseOrderService(JdbcTemplate jdbcTemplate,
                                SupplyChainSupport support,
                                OperatorContextProvider operatorContextProvider,
                                DataScopeService dataScopeService) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.dataScopeService = dataScopeService;
        this.operatorContextProvider = operatorContextProvider;
        this.permissionGuard = new PurchasePermissionGuard(jdbcTemplate, operatorContextProvider);
        this.auditLogService = new AuditLogService(jdbcTemplate, operatorContextProvider);
        this.fieldOptions = new FieldOptionService(jdbcTemplate);
        this.purchaseFlow = new PurchaseFlowCommandRunner(jdbcTemplate, operatorContextProvider);
    }

    // ==================== 采购订单 ====================

    public Map<String, Object> listOrders(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("""
                 WHERE 1 = 1
                """);
        appendLike(where, args, "po.order_no", params.get("orderNo"));
        if (!isBlank(params.get("demandNo"))) {
            where.append("""
                     AND (po.source_demand_no = ? OR EXISTS (
                         SELECT 1 FROM purchase_demand_conversion c JOIN purchase_demand pd ON pd.demand_id=c.demand_id
                          WHERE c.purchase_order_id=po.purchase_order_id AND pd.demand_no=?))
                    """);
            args.add(params.get("demandNo").trim());
            args.add(params.get("demandNo").trim());
        }
        appendLike(where, args, "s.supplier_name", params.get("supplierName"));
        if (!isBlank(params.get("status"))) {
            where.append(" AND po.order_status = ?");
            args.add(params.get("status").trim());
        }
        if (!isBlank(params.get("keyword"))) {
            where.append("""
                     AND EXISTS (
                       SELECT 1
                         FROM purchase_order_item ki
                         JOIN product kp ON kp.product_id = ki.product_id
                        WHERE ki.purchase_order_id = po.purchase_order_id
                          AND (kp.product_code LIKE ? OR kp.product_name LIKE ? OR kp.spec_model LIKE ?)
                     )
                    """);
            String keyword = "%" + params.get("keyword").trim() + "%";
            args.add(keyword);
            args.add(keyword);
            args.add(keyword);
        }

        dataScopeService.appendScope(where, args, "po.dept_id", "po.create_by");
        String fromClause = """
                  FROM purchase_order po
                  JOIN supplier s ON s.supplier_id = po.supplier_id
                  LEFT JOIN purchase_order_item poi ON poi.purchase_order_id = po.purchase_order_id
                """;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT po.purchase_order_id) " + fromClause + where,
                Long.class, args.toArray());

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT po.purchase_order_id AS orderId, po.order_no AS orderNo,
                       s.supplier_name AS supplierName, po.order_source AS orderSource,
                       po.order_status AS orderStatus, po.total_amount AS totalAmount,
                       po.purchase_type AS purchaseType, po.close_reason AS closeReason,
                       po.dept_id AS deptId, d.dept_name AS deptName,
                       (SELECT w.warehouse_name FROM warehouse w WHERE w.warehouse_id=po.receiving_warehouse_id) AS receivingWarehouseName,
                       DATE_FORMAT(po.expected_arrival_date, '%Y-%m-%d') AS expectedArrivalDate,
                       DATE_FORMAT(po.update_time, '%Y-%m-%d %H:%i:%s') AS updateTime,
                       DATE_FORMAT(po.create_time, '%Y-%m-%d %H:%i') AS createTime,
                       DATE_FORMAT(po.send_time, '%Y-%m-%d %H:%i') AS sendTime,
                       DATE_FORMAT(po.close_time, '%Y-%m-%d %H:%i') AS closeTime,
                       COUNT(poi.item_id) AS itemCount,
                       COALESCE(SUM(poi.quantity), 0) AS orderQuantity,
                       COALESCE(SUM(poi.received_quantity), 0) AS receivedQuantity,
                       GREATEST(COALESCE(SUM(poi.quantity), 0) - COALESCE(SUM(poi.received_quantity), 0), 0) AS remainingQuantity,
                       (SELECT COUNT(*) FROM receiving_order bro
                         WHERE bro.purchase_order_id = po.purchase_order_id
                           AND bro.receiving_status IN ('draft', 'approved')) AS blockingReceivingCount
                  FROM purchase_order po
                  JOIN supplier s ON s.supplier_id = po.supplier_id
                  LEFT JOIN sys_dept d ON d.dept_id = po.dept_id
                  LEFT JOIN purchase_order_item poi ON poi.purchase_order_id = po.purchase_order_id
                """ + where + " GROUP BY po.purchase_order_id ORDER BY po.create_time DESC, po.purchase_order_id DESC LIMIT ? OFFSET ?",
                queryArgs.toArray());

        StringBuilder summaryScope = new StringBuilder(" WHERE 1 = 1");
        List<Object> summaryArgs = new ArrayList<>();
        dataScopeService.appendScope(summaryScope, summaryArgs, "po.dept_id", "po.create_by");
        String summarySql = """
                SELECT COUNT(*) AS totalOrders, COALESCE(SUM(total_amount), 0) AS totalAmount,
                       SUM(CASE WHEN order_status = 'pending_approval' THEN 1 ELSE 0 END) AS pendingApproval,
                       SUM(CASE WHEN order_status = 'sent' THEN 1 ELSE 0 END) AS sentOrders,
                       SUM(CASE WHEN order_status = 'closed' THEN 1 ELSE 0 END) AS closedOrders
                  FROM purchase_order po
                """ + summaryScope;
        Map<String, Object> summary = summaryArgs.isEmpty() ? jdbcTemplate.queryForMap(summarySql)
                : jdbcTemplate.queryForMap(summarySql, summaryArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq, summary);
    }

    private void requireOrderScope(String orderNo) {
        StringBuilder allowed = new StringBuilder(" WHERE po.order_no = ?");
        List<Object> allowedArgs = new ArrayList<>(); allowedArgs.add(orderNo);
        dataScopeService.appendScope(allowed, allowedArgs, "po.dept_id", "po.create_by");
        if (!operatorContextProvider.current().canViewAllData()) {
            Long visible = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM purchase_order po" + allowed, Long.class, allowedArgs.toArray());
            if (visible == null || visible != 1) throw new org.springframework.security.access.AccessDeniedException("无权访问该采购单");
        }

    }

    public Map<String, Object> getDetail(String orderNo) {
        requireOrderScope(orderNo);
        Map<String, Object> order = jdbcTemplate.queryForMap("""
                SELECT po.purchase_order_id AS orderId, po.order_no AS orderNo,
                       s.supplier_name AS supplierName, po.order_source AS orderSource,
                       po.order_status AS orderStatus, po.total_amount AS totalAmount,
                       po.purchase_type AS purchaseType, po.close_reason AS closeReason,
                       po.dept_id AS deptId, d.dept_name AS deptName,
                       (SELECT w.warehouse_name FROM warehouse w WHERE w.warehouse_id=po.receiving_warehouse_id) AS receivingWarehouseName,
                       DATE_FORMAT(po.expected_arrival_date, '%Y-%m-%d') AS expectedArrivalDate,
                       DATE_FORMAT(po.update_time, '%Y-%m-%d %H:%i:%s') AS updateTime,
                       DATE_FORMAT(po.create_time, '%Y-%m-%d %H:%i') AS createTime,
                       DATE_FORMAT(po.approve_time, '%Y-%m-%d %H:%i') AS approveTime,
                       DATE_FORMAT(po.send_time, '%Y-%m-%d %H:%i') AS sendTime,
                       DATE_FORMAT(po.close_time, '%Y-%m-%d %H:%i') AS closeTime,
                       COALESCE(SUM(poi.quantity), 0) AS orderQuantity,
                       COALESCE(SUM(poi.received_quantity), 0) AS receivedQuantity,
                       GREATEST(COALESCE(SUM(poi.quantity), 0) - COALESCE(SUM(poi.received_quantity), 0), 0) AS remainingQuantity,
                       (SELECT COUNT(*) FROM receiving_order bro
                         WHERE bro.purchase_order_id = po.purchase_order_id
                           AND bro.receiving_status IN ('draft', 'approved')) AS blockingReceivingCount
                  FROM purchase_order po
                  JOIN supplier s ON s.supplier_id = po.supplier_id
                  LEFT JOIN sys_dept d ON d.dept_id = po.dept_id
                  LEFT JOIN purchase_order_item poi ON poi.purchase_order_id = po.purchase_order_id
                 WHERE po.order_no = ?
                 GROUP BY po.purchase_order_id
                """, orderNo);
        Long orderId = ((Number) order.get("orderId")).longValue();
        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT poi.item_id AS itemId, s.supplier_name AS supplierName,
                       p.product_code AS productCode, p.product_name AS productName,
                       p.spec_model AS specModel, p.registration_no AS registrationNo,
                       m.manufacturer_name AS manufacturerName, poi.unit,
                       poi.estimated_unit_price AS estimatedUnitPrice,
                       poi.quantity, poi.amount,
                       p.conversion_rate AS middlePackageQuantity,
                       p.purchase_package_qty AS purchasePackageQuantity,
                       p.tender_sub_code AS tenderSubCode, p.contract_code AS contractCode,
                       p.udi_code AS udiCode, poi.received_quantity AS receivedQuantity,
                       p.purchase_price AS latestCatalogPrice,
                       CASE WHEN p.purchase_price <> poi.estimated_unit_price THEN 1 ELSE 0 END AS priceDiff
                  FROM purchase_order_item poi
                  JOIN purchase_order po ON po.purchase_order_id = poi.purchase_order_id
                  JOIN supplier s ON s.supplier_id = po.supplier_id
                  JOIN product p ON p.product_id = poi.product_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                 WHERE poi.purchase_order_id = ?
                 ORDER BY poi.item_id
                """, orderId);
        List<Map<String, Object>> tracking = trackingRows(orderId);
        return Map.of("order", order, "items", items, "tracking", tracking);
    }

    @Transactional
    public Map<String, Object> createOrder(PurchaseOrderRequest request) {
        permissionGuard.require("purchase-order:create");
        validateRequest(request);
        String normalizedOrderSource = normalizeOrderSource(request.orderSource());
        String normalizedPurchaseType = normalizePurchaseType(request.purchaseType(), request.orderSource());
        Long supplierId = findSupplierId(request.supplierName());
        Long deptId = resolveOrderDepartment(request.deptId());
        List<String> warnings = new ArrayList<>();
        if (controls!=null) request.items().forEach(i->warnings.addAll(controls.check(i.productCode(),i.quantity(),null)));
        String orderNo = support.nextNo(PURCHASE_ORDER);
        BigDecimal totalAmount = request.items().stream()
                .map(item -> defaultDecimal(item.quantity(), BigDecimal.ZERO).multiply(defaultDecimal(item.estimatedUnitPrice(), BigDecimal.ZERO)).setScale(2,java.math.RoundingMode.HALF_UP))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO purchase_order (
                      order_no, supplier_id, order_source, order_status, total_amount,
                      expected_arrival_date, create_by, purchase_type, dept_id
                    ) VALUES (?, ?, ?, 'draft', ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, orderNo);
            ps.setLong(2, supplierId);
            ps.setString(3, normalizedOrderSource);
            ps.setBigDecimal(4, totalAmount);
            ps.setDate(5, parseDate(request.expectedArrivalDate()));
            ps.setLong(6, operatorContextProvider.current().userId());
            ps.setString(7, normalizedPurchaseType);
            ps.setLong(8, deptId);
            return ps;
        }, keyHolder);
        Long orderId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        BigDecimal persisted = insertItems(orderId, request.items());
        if (totalAmount.compareTo(persisted)!=0)
            jdbcTemplate.update("UPDATE purchase_order SET total_amount=? WHERE purchase_order_id=?",persisted,orderId);
        appendTracking(orderId, "created", "订单已创建", "采购订单保存为草稿");
        writeAudit("create", orderId, orderNo, "create purchase order");
        return Map.of("orderNo", orderNo, "totalAmount", persisted, "deptId", deptId,"warnings",warnings);
    }

    @Transactional
    public Map<String, Object> performAction(String orderNo, PurchaseOrderActionRequest request) {
        permissionGuard.require(orderActionPermission(request.action()));
        requireOrderScope(orderNo);
        if (List.of("submit", "approve", "send").contains(String.valueOf(request.action()).trim().toLowerCase(java.util.Locale.ROOT))) {
            new com.hospital.spd.licenses.LicenseEligibilityService(jdbcTemplate).requirePurchaseOrder(orderNo);
        }
        return purchaseFlow.runOrderAction(orderNo, request);
    }

    @Transactional
    public Map<String, Object> addRemark(String orderNo, String remark) {
        permissionGuard.require("purchase-order:remark");
        requireOrderScope(orderNo);
        if (isBlank(remark)) {
            throw new IllegalArgumentException("请填写订单备注");
        }
        Map<String, Object> order = jdbcTemplate.queryForMap("""
                SELECT purchase_order_id AS orderId, order_status AS orderStatus
                  FROM purchase_order
                 WHERE order_no = ?
                """, orderNo);
        Long orderId = ((Number) order.get("orderId")).longValue();
        jdbcTemplate.update("""
                INSERT INTO purchase_order_tracking (purchase_order_id, event_type, event_status, remark)
                VALUES (?, 'remark', ?, ?)
                """, orderId, order.get("orderStatus"), remark.trim());
        writeAudit("remark", orderId, orderNo, remark.trim());
        return Map.of("orderNo", orderNo, "remark", remark.trim());
    }

    // ==================== 采购需求 ====================

    public Map<String, Object> listDemands(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("""
                 WHERE 1 = 1
                """);
        appendLike(where, args, "pd.demand_no", params.get("demandNo"));
        appendLike(where, args, "p.product_name", params.get("keyword"));
        if (!isBlank(params.get("status"))) {
            where.append(" AND pd.demand_status = ?");
            args.add(params.get("status").trim());
        }
        if (!isBlank(params.get("deptCode"))) {
            where.append(" AND d.dept_code = ?");
            args.add(params.get("deptCode").trim());
        }
        dataScopeService.appendScope(where, args, "pd.dept_id", "pd.create_by");

        String fromClause = """
                  FROM purchase_demand pd
                  JOIN product p ON p.product_id = pd.product_id
                  LEFT JOIN sys_dept d ON d.dept_id = pd.dept_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                """;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT pd.demand_no) " + fromClause + where, Long.class, args.toArray());

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageReq.size());
        pageArgs.add(pageReq.offset());
        List<Map<String, Object>> demandHeaders = jdbcTemplate.queryForList("""
                SELECT pd.demand_no AS demandNo, MAX(pd.create_time) AS sortTime
                """ + fromClause + where + " GROUP BY pd.demand_no ORDER BY sortTime DESC, pd.demand_no DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        if (demandHeaders.isEmpty()) {
            return PageResponse.of(List.of(), total == null ? 0 : total, pageReq);
        }
        List<String> demandNos = demandHeaders.stream()
                .map(row -> String.valueOf(row.get("demandNo")))
                .toList();
        String placeholders = String.join(",", java.util.Collections.nCopies(demandNos.size(), "?"));
        List<Object> detailArgs = new ArrayList<>(demandNos);
        detailArgs.addAll(demandNos);
        // Round individual line amounts before totaling each requisition number.
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT pd.demand_id AS demandId, pd.demand_no AS demandNo, pd.demand_source AS demandSource,
                       pd.demand_status AS demandStatus, pd.urgent_level AS urgentLevel,
                       d.dept_name AS deptName, p.product_code AS productCode, p.product_name AS productName,
                       p.spec_model AS specModel, pd.quantity, pd.approved_quantity AS approvedQuantity,
                       pd.suggested_purchase_qty AS suggestedPurchaseQty, pd.converted_qty AS convertedQty,
                       p.supplier_id AS supplierId, p.min_purchase_qty AS minPurchaseQty,
                       (SELECT s.supplier_name FROM supplier s WHERE s.supplier_id=p.supplier_id) AS supplierName,
                       p.purchase_price AS unitPrice, p.registration_no AS registrationNo,
                       ROUND(COALESCE(p.purchase_price, 0) * pd.quantity, 2) AS lineAmount,
                       SUM(ROUND(COALESCE(p.purchase_price, 0) * pd.quantity, 2))
                           OVER (PARTITION BY pd.demand_no) AS demandAmount,
                       m.manufacturer_name AS manufacturerName,
                       DATE_FORMAT(pd.create_time, '%Y-%m-%d %H:%i') AS createTime
                  FROM purchase_demand pd
                  JOIN product p ON p.product_id = pd.product_id
                  LEFT JOIN sys_dept d ON d.dept_id = pd.dept_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                """ + " WHERE pd.demand_no IN (" + placeholders + ")"
                + " ORDER BY FIELD(pd.demand_no," + placeholders + "), pd.demand_id",
                detailArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    @SuppressWarnings("unchecked")
    @Transactional
    public Map<String, Object> createDemand(Map<String, Object> request) {
        permissionGuard.require("purchase-demand:create");
        // items 数组：每个元素包含 productCode + quantity
        List<Map<String, Object>> items;
        Object raw = request.get("items");
        if (raw instanceof List) {
            items = (List<Map<String, Object>>) raw;
        } else {
            // 兼容单条旧格式
            items = List.of(Map.of(
                "productCode", stringValue(request.get("productCode")),
                "quantity", request.get("quantity")
            ));
        }

        if (items.isEmpty()) throw new IllegalArgumentException("采购需求至少需要一条明细");
        Long analysisId = nullableLong(request.get("analysisId"));
        Map<String, BigDecimal> adjustedByProduct = new LinkedHashMap<>();
        java.util.Set<String> adjustmentKeys = new java.util.HashSet<>();
        String analysisNo = null;
        BigDecimal adjustedTotal = null;
        if (analysisId != null) {
            Map<String, Object> analysis = jdbcTemplate.queryForMap("""
                    SELECT analysis_no AS analysisNo, analysis_status AS analysisStatus
                      FROM purchase_replenishment_analysis
                     WHERE analysis_id = ?
                     FOR UPDATE
                    """, analysisId);
            analysisNo = stringValue(analysis.get("analysisNo"));
            if (!"analyzed".equals(stringValue(analysis.get("analysisStatus")))) {
                throw new IllegalArgumentException("smart replenishment analysis has already generated a demand");
            }
            Object rawAdjustments = request.get("analysisAdjustments");
            if (!(rawAdjustments instanceof List<?> adjustments) || adjustments.isEmpty()) {
                throw new IllegalArgumentException("analysis adjustments are required");
            }
            adjustedTotal = BigDecimal.ZERO;
            for (Object rawAdjustment : adjustments) {
                if (!(rawAdjustment instanceof Map<?, ?> adjustment)) {
                    throw new IllegalArgumentException("analysis adjustment is invalid");
                }
                String warehouseCode = stringValue(adjustment.get("warehouseCode"));
                String productCode = stringValue(adjustment.get("productCode"));
                BigDecimal quantity = decimalValue(adjustment.get("quantity"), null);
                if (warehouseCode.isBlank() || productCode.isBlank() || quantity == null || quantity.signum() < 0) {
                    throw new IllegalArgumentException("analysis adjustment warehouse, product and quantity are required");
                }
                int updated = jdbcTemplate.update("""
                        UPDATE purchase_replenishment_analysis_item
                           SET manual_adjusted_qty = ?
                         WHERE analysis_id = ? AND warehouse_code = ? AND product_code = ?
                        """, quantity, analysisId, warehouseCode, productCode);
                if (updated != 1) {
                    throw new IllegalArgumentException("analysis adjustment does not match the analysis snapshot");
                }
                com.hospital.spd.common.QuantityRules.nonNegative(quantity, "分析调整数量");
                if (!adjustmentKeys.add(warehouseCode + ":" + productCode)) throw new IllegalArgumentException("分析调整明细不能重复");
                adjustedByProduct.merge(productCode, quantity, BigDecimal::add);
                adjustedTotal = adjustedTotal.add(quantity);
            }
        }

        Long deptId = resolveDemandDepartment(request);
        List<String> warnings = new ArrayList<>();
        List<Map<String, Object>> validatedItems = new ArrayList<>();
        BigDecimal totalSuggested = BigDecimal.ZERO;
        String source = defaultText(request.get("demandSource"), "manual");
        String urgent = defaultText(request.get("urgentLevel"), "normal");
        String userRemark = stringValue(request.get("remark"));
        String remark = analysisNo == null
                ? nullIfBlank(userRemark)
                : "智能补货分析 " + analysisNo + " 生成" + (userRemark.isBlank() ? "" : "；" + userRemark);

        for (Map<String, Object> item : items) {
            String productCode = stringValue(item.get("productCode"));
            if (productCode == null || productCode.isBlank()) {
                throw new IllegalArgumentException("productCode is required");
            }
            BigDecimal quantity = decimalValue(item.get("quantity"), null);
            if (quantity == null || quantity.signum() <= 0) {
                throw new IllegalArgumentException("quantity must be greater than zero");
            }
            Map<String, Object> product = findProduct(productCode);
            QuantityRules.positiveMultipleOf(quantity, (BigDecimal) product.get("minPurchaseQty"), "采购数量");
            if (controls!=null) warnings.addAll(controls.check(productCode,quantity,null));
            BigDecimal suggested = suggestedPurchaseQty(quantity, product);
            totalSuggested = totalSuggested.add(suggested);
            validatedItems.add(Map.of("product", product, "quantity", quantity, "suggested", suggested));
        }

        if (analysisId != null) {
            Map<String, BigDecimal> demandByProduct = new LinkedHashMap<>();
            for (Map<String, Object> item : items) demandByProduct.merge(stringValue(item.get("productCode")), decimalValue(item.get("quantity"), BigDecimal.ZERO), BigDecimal::add);
            adjustedByProduct.entrySet().removeIf(entry -> entry.getValue().signum() == 0);
            if (!adjustedByProduct.keySet().equals(demandByProduct.keySet()) || adjustedByProduct.entrySet().stream()
                    .anyMatch(entry -> entry.getValue().compareTo(demandByProduct.get(entry.getKey())) != 0)) {
                throw new IllegalArgumentException("采购需求商品及数量必须与分析调整结果一致");
            }
        }
        String demandNo = support.nextNo(PURCHASE_DEMAND);
        OperatorContext operator = operatorContextProvider.current();
        for (Map<String, Object> item : validatedItems) {
            @SuppressWarnings("unchecked")
            Map<String, Object> product = (Map<String, Object>) item.get("product");

            jdbcTemplate.update("""
                    INSERT INTO purchase_demand (
                      demand_no, demand_source, demand_status, urgent_level, dept_id, product_id,
                      quantity, approved_quantity, suggested_purchase_qty, remark, create_by
                    ) VALUES (?, ?, 'draft', ?, ?, ?, ?, 0, ?, ?, ?)
                    """, demandNo, source, urgent, deptId, product.get("productId"),
                    item.get("quantity"), item.get("suggested"), remark, operator.userId());
        }

        if (analysisId != null) {
            jdbcTemplate.update("""
                    UPDATE purchase_replenishment_analysis
                       SET total_recommended_qty = ?, analysis_status = 'demand_created',
                           remark = CONCAT('生成采购需求：', ?)
                     WHERE analysis_id = ? AND analysis_status = 'analyzed'
                    """, adjustedTotal, demandNo, analysisId);
        }

        writeAudit("create_demand", taskNoNumeric(demandNo), demandNo, "create purchase demand");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("demandNo", demandNo);
        result.put("warnings",warnings);
        result.put("suggestedPurchaseQty", totalSuggested);
        if (analysisId != null) {
            result.put("analysisId", analysisId);
            result.put("analysisNo", analysisNo);
        }
        return result;
    }

    @Transactional
    public Map<String, Object> performDemandAction(String demandNo, PurchaseOrderActionRequest request) {
        permissionGuard.require(switch (request.action() == null ? "" : request.action().trim()) {
            case "submit" -> "purchase-demand:submit";
            case "approve" -> "purchase-demand:review";
            case "reject" -> "purchase-demand:reject";
            default -> throw new IllegalArgumentException("purchase demand action is invalid");
        });
        List<Object> scopeArgs = new ArrayList<>(List.of(demandNo));
        StringBuilder allowed = new StringBuilder(" WHERE pd.demand_no = ?");
        dataScopeService.appendScope(allowed, scopeArgs, "pd.dept_id", "pd.create_by");
        Long visible = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM purchase_demand pd" + allowed,
                Long.class, scopeArgs.toArray());
        if (visible == null || visible == 0) {
            throw new IllegalArgumentException("采购需求不存在或无权访问");
        }

        return purchaseFlow.runDemandAction(demandNo, request);
    }

    private static final String RECEIVING_WAREHOUSES = """
            SELECT warehouse_id AS warehouseId, warehouse_name AS warehouseName, campus_name AS campusName
              FROM warehouse WHERE status=1 AND deleted=0 AND receiving_enabled=1
            """;

    public List<Map<String, Object>> conversionWarehouses() {
        permissionGuard.require("purchase-order:create");
        return jdbcTemplate.queryForList(RECEIVING_WAREHOUSES + " ORDER BY campus_name, warehouse_name, warehouse_id");
    }

    private record Destination(long supplier, long warehouse, Object department) {}

    @Transactional
    public Map<String,Object> convertDemands(List<PurchaseDemandConversion> items) {
        permissionGuard.require("purchase-order:create");
        if (items == null || items.isEmpty() || items.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException("请选择已审核的采购需求明细");
        var requests = new java.util.TreeMap<Long, PurchaseDemandConversion>();
        var warehouses = new java.util.TreeSet<Long>();
        for (var item : items) {
            if (requests.put(item.demandId(), item) != null)
                throw new IllegalArgumentException("同一需求明细不可重复转单");
            warehouses.add(item.warehouseId());
        }
        for (Long warehouse : warehouses) {
            if (jdbcTemplate.queryForList(RECEIVING_WAREHOUSES + " AND warehouse_id=? FOR SHARE", warehouse).isEmpty())
                throw new IllegalArgumentException("收货仓不存在、已停用或不支持验收入库");
        }
        // Lock all siblings before computing header completion, including concurrent partial requests.
        List<Object> args = new ArrayList<>(requests.keySet());
        String ids = String.join(",", java.util.Collections.nCopies(args.size(), "?"));
        var scope = new StringBuilder(" WHERE pd.demand_no IN (SELECT demand_no FROM purchase_demand WHERE demand_id IN (" + ids + "))");
        dataScopeService.appendScope(scope, args, "pd.dept_id", "pd.create_by");
        var rows = jdbcTemplate.queryForList("""
                SELECT pd.demand_id, pd.demand_no, pd.demand_status, pd.approved_quantity, pd.converted_qty,
                       pd.approved_by, pd.approve_time, pd.dept_id, pd.product_id, p.unit, p.purchase_price,
                       p.min_purchase_qty, p.supplier_id, p.product_name, p.status AS product_status,
                       p.purchase_stopped_at, p.deleted AS product_deleted, s.status AS supplier_status, s.deleted AS supplier_deleted
                  FROM purchase_demand pd JOIN product p ON p.product_id=pd.product_id
                  LEFT JOIN supplier s ON s.supplier_id=p.supplier_id
                """ + scope + " ORDER BY pd.demand_id FOR UPDATE", args.toArray());
        var groups = new LinkedHashMap<Destination, List<Map<String,Object>>>();
        var sources = new java.util.LinkedHashSet<String>();
        int selected = 0;
        for (var row : rows) {
            var item = requests.get(((Number) row.get("demand_id")).longValue());
            if (item == null) continue;
            selected++;
            if (!"approved".equals(row.get("demand_status")))
                throw new IllegalArgumentException("仅已审核且未完成转单的需求可转单");
            BigDecimal converted = (BigDecimal) row.get("converted_qty");
            if (item.expectedConvertedQty() == null || converted.compareTo(item.expectedConvertedQty()) != 0)
                throw new IllegalArgumentException("已转数量发生变化，请刷新后重试");
            BigDecimal qty = QuantityRules.positiveMultipleOf(item.quantity(), (BigDecimal) row.get("min_purchase_qty"), "转单数量");
            if (converted.add(qty).compareTo((BigDecimal) row.get("approved_quantity")) > 0)
                throw new IllegalArgumentException("超出剩余审核数量，请将增量另建需求重新审批");
            if (row.get("purchase_stopped_at")!=null) throw new IllegalArgumentException(row.get("product_name")+"已停采，不能转单");
            if (!asEnabled(row.get("product_status")) || asEnabled(row.get("product_deleted"))
                    || !(row.get("supplier_id") instanceof Number supplier) || supplier.longValue()!=item.supplierId()
                    || !asEnabled(row.get("supplier_status")) || asEnabled(row.get("supplier_deleted"))
                    || isBlank(stringValue(row.get("unit"))) || !(row.get("purchase_price") instanceof BigDecimal price)
                    || price.signum()<0)
                throw new IllegalArgumentException(row.get("product_name")+"的供应商、商品状态或采购信息已变更，请刷新后重试");
            row.put("quantity", qty);
            sources.add((String)row.get("demand_no"));
            var destination = new Destination(item.supplierId(), item.warehouseId(), row.get("dept_id"));
            groups.computeIfAbsent(destination, k -> new ArrayList<>()).add(row);
        }
        if (selected != requests.size()) throw new IllegalArgumentException("存在无权访问或不存在的需求明细");
        var orderNos = new ArrayList<String>();
        for (var group : groups.entrySet()) orderNos.add(convertGroup(group.getKey(), group.getValue()));
        for (String no : sources) {
            Long remaining = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM purchase_demand WHERE demand_no=? AND converted_qty < approved_quantity FOR UPDATE
                    """, Long.class, no);
            if (Long.valueOf(0).equals(remaining))
                jdbcTemplate.update("UPDATE purchase_demand SET demand_status='ordered' WHERE demand_no=? AND demand_status='approved'", no);
        }
        return Map.of("orderNos",orderNos);
    }

    private static boolean asEnabled(Object value) {
        return Boolean.TRUE.equals(value) || value instanceof Number n && n.intValue()==1;
    }

    private String convertGroup(Destination dest, List<Map<String,Object>> lines) {
        Long operator = operatorContextProvider.current().userId();
        String orderNo = support.nextNo(PURCHASE_ORDER);
        var sources = lines.stream().map(row -> (String)row.get("demand_no")).distinct().toList();
        var total = lines.stream().map(PurchaseOrderService::demandLineAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        var key = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO purchase_order (order_no, supplier_id, order_source, order_status, total_amount,
                        expected_arrival_date, create_by, approve_by, approve_time, purchase_type, source_demand_no,
                        dept_id, receiving_warehouse_id)
                    VALUES (?, ?, 'demand', 'approved', ?, DATE_ADD(CURRENT_DATE, INTERVAL 7 DAY), ?, ?, ?, 'regular', ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1,orderNo);
            statement.setLong(2,dest.supplier());
            statement.setBigDecimal(3,total);
            statement.setObject(4,operator);
            statement.setObject(5,sources.size()==1 ? lines.get(0).get("approved_by") : null);
            statement.setObject(6,sources.size()==1 ? lines.get(0).get("approve_time") : null);
            statement.setString(7,sources.size()==1 ? sources.get(0) : null);
            statement.setObject(8,dest.department());
            statement.setLong(9,dest.warehouse());
            return statement;
        }, key);
        long orderId = Objects.requireNonNull(key.getKey()).longValue();
        for (var line : lines) {
            int updated = jdbcTemplate.update("""
                    UPDATE purchase_demand SET converted_qty=converted_qty+?
                     WHERE demand_id=? AND demand_status='approved' AND converted_qty=? AND converted_qty+?<=approved_quantity
                    """,line.get("quantity"),line.get("demand_id"),line.get("converted_qty"),line.get("quantity"));
            if (updated != 1) throw new IllegalStateException("需求数量已变更，请刷新重试");
            jdbcTemplate.update("""
                    INSERT INTO purchase_demand_conversion(demand_id,purchase_order_id,quantity,converted_by) VALUES(?,?,?,?)
                    """,line.get("demand_id"),orderId,line.get("quantity"),operator);
        }
        jdbcTemplate.update("""
                INSERT INTO purchase_order_item(purchase_order_id,product_id,quantity,unit,estimated_unit_price,amount,received_quantity)
                SELECT c.purchase_order_id,p.product_id,SUM(c.quantity),p.unit,p.purchase_price,ROUND(SUM(c.quantity)*p.purchase_price,2),0
                  FROM purchase_demand_conversion c JOIN purchase_demand pd ON pd.demand_id=c.demand_id
                  JOIN product p ON p.product_id=pd.product_id WHERE c.purchase_order_id=?
                 GROUP BY c.purchase_order_id,p.product_id,p.unit,p.purchase_price
                """,orderId);
        jdbcTemplate.update("UPDATE purchase_order SET total_amount=(SELECT SUM(amount) FROM purchase_order_item WHERE purchase_order_id=?) WHERE purchase_order_id=?",orderId,orderId);
        for (String no : sources) {
            appendTracking(orderId,"approved_from_demand","approved","来源采购需求："+no);
            writeAudit("demand_to_order",taskNoNumeric(no),no,orderNo);
        }
        writeAudit("purchase_order","approved_from_demand",orderId,orderNo,"人工转单，收货仓ID "+dest.warehouse());
        return orderNo;
    }

    private static BigDecimal demandLineAmount(Map<String, Object> line) {
        return ((BigDecimal) line.get("quantity")).multiply((BigDecimal) line.get("purchase_price"));
    }

    // ==================== 跟踪与选项 ====================

    public List<Map<String, Object>> getTracking(String orderNo) {
        permissionGuard.requireOrderScope(orderNo);
        Long orderId = jdbcTemplate.queryForObject("SELECT purchase_order_id FROM purchase_order WHERE order_no = ?", Long.class, orderNo);
        return trackingRows(orderId);
    }

    /** 科室目录仅限定科室入口，普通新增始终查询启用的医院商品目录。 */
    public Map<String, Object> listSelectableProducts(Map<String, String> params) {
        boolean orderSelection = "order".equals(params.get("scope"));
        permissionGuard.require(orderSelection ? "purchase-order:create" : "purchase-demand:create");
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE p.deleted = 0 AND p.status = 1 AND p.purchase_stopped_at IS NULL");
        if (orderSelection) {
            if (isBlank(params.get("supplierName"))) {
                throw new IllegalArgumentException("请先选择供应商");
            }
            where.append(" AND p.supplier_id = ?");
            args.add(findSupplierId(params.get("supplierName")));
        } else if ("department".equals(params.get("scope"))) {
            if (isBlank(params.get("deptCode"))) {
                throw new IllegalArgumentException("目前没有选择发起科室，请先选择发起科室");
            }
            Long deptId = resolveDemandDepartment(Map.of("deptCode", params.get("deptCode")));
            where.append("""
                     AND EXISTS (
                       SELECT 1 FROM department_warehouse_catalog dwc
                       JOIN warehouse w ON w.warehouse_id = dwc.warehouse_id
                        AND w.deleted = 0 AND w.status = 1
                       WHERE dwc.product_id = p.product_id AND dwc.dept_id = ?
                         AND dwc.deleted = 0 AND dwc.status = 1
                     )
                    """);
            args.add(deptId);
        }
        if (!isBlank(params.get("keyword"))) {
            where.append(" AND (p.product_code LIKE ? OR p.product_name LIKE ? OR p.spec_model LIKE ?)");
            String keyword = "%" + params.get("keyword").trim() + "%";
            args.add(keyword);
            args.add(keyword);
            args.add(keyword);
        }
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM product p" + where,
                Long.class, args.toArray());
        List<Object> rowArgs = new ArrayList<>(args);
        rowArgs.add(pageReq.size());
        rowArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT p.product_code AS productCode, p.product_name AS productName,
                       p.spec_model AS specModel, m.manufacturer_name AS manufacturerName,
                       p.unit, p.purchase_price AS purchasePrice, p.min_purchase_qty AS minPurchaseQty, p.purchase_package_qty AS purchasePackageQty
                  FROM product p
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                """ + where + " ORDER BY p.product_code, p.product_id LIMIT ? OFFSET ?", rowArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    public List<Map<String, Object>> purchaseSourceOptions() {
        return fieldOptions.activeOptions("purchase_source");
    }

    public Map<String, Object> getOptions() {
        List<Map<String, Object>> suppliers = jdbcTemplate.queryForList("""
                SELECT supplier_name AS supplierName
                  FROM supplier
                 WHERE deleted = 0 AND status = 1
                 ORDER BY supplier_id DESC
                 LIMIT 100
                """);
        List<Map<String, Object>> products = jdbcTemplate.queryForList("""
                SELECT product_code AS productCode, product_name AS productName, spec_model AS specModel,
                       unit, purchase_price AS purchasePrice, min_purchase_qty AS minPurchaseQty, purchase_package_qty AS purchasePackageQty
                  FROM product
                 WHERE deleted = 0 AND status = 1
                 ORDER BY product_id DESC
                 LIMIT 200
                """);
        List<Object> departmentArgs = new ArrayList<>();
        StringBuilder departmentWhere = new StringBuilder(" WHERE d.deleted = 0 AND d.status = 1");
        appendPurchasableDepartmentScope(departmentWhere, departmentArgs, "d.dept_id");
        List<Map<String, Object>> departments = jdbcTemplate.queryForList("""
                SELECT d.dept_id AS deptId, d.dept_code AS deptCode, d.dept_name AS deptName,
                       CASE WHEN d.dept_id = ? THEN 1 ELSE 0 END AS isCurrent
                  FROM sys_dept d
                """ + departmentWhere + " ORDER BY isCurrent DESC, d.dept_name, d.dept_id",
                prepend(operatorContextProvider.current().deptId(), departmentArgs));
        return Map.of("suppliers", suppliers, "products", products, "departments", departments);
    }

    /**
     * 采购管理智能补货分析：独立于科室申领（缺货提醒）的智能补货事务，单独写入
     * purchase_replenishment_analysis 表；出库量取实际已拣配配送单，并按申领来源一级库归集。
     */
    @Transactional
    public Map<String, Object> smartReplenishmentAnalysis(Map<String, String> params) {
        int selectedPeriodDays = smartPeriodDays(params.get("periodDays"));
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                WITH primary_warehouse AS (
                    SELECT warehouse_id, warehouse_code, warehouse_name, warehouse_type
                      FROM warehouse
                     WHERE deleted = 0
                       AND status = 1
                       AND (
                            warehouse_type LIKE '%一级%'
                         OR warehouse_type LIKE '%中心%'
                         OR (parent_id = 0 AND dept_id IS NULL)
                       )
                ),
                delivery_out AS (
                    SELECT dr.source_warehouse_id AS warehouse_id,
                           dri.product_id,
                           SUM(CASE WHEN sdo.create_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 5 DAY)
                                    THEN sdo.quantity ELSE 0 END) AS issue5,
                           SUM(CASE WHEN sdo.create_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 15 DAY)
                                    THEN sdo.quantity ELSE 0 END) AS issue15,
                           SUM(CASE WHEN sdo.create_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 30 DAY)
                                    THEN sdo.quantity ELSE 0 END) AS issue30,
                           SUM(CASE WHEN sdo.create_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 45 DAY)
                                    THEN sdo.quantity ELSE 0 END) AS issue45,
                           SUM(CASE WHEN sdo.create_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 60 DAY)
                                    THEN sdo.quantity ELSE 0 END) AS issue60
                      FROM spd_delivery_order sdo
                      JOIN department_requisition dr ON dr.requisition_no = sdo.requisition_no
                      JOIN department_requisition_item dri
                        ON dri.item_id = sdo.requisition_item_id
                       AND dri.requisition_id = dr.requisition_id
                     WHERE sdo.status IN ('picked', 'signed')
                       AND sdo.create_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 60 DAY)
                       AND dr.source_warehouse_id IS NOT NULL
                     GROUP BY dr.source_warehouse_id, dri.product_id
                ),
                outbound AS (
                    SELECT pw.warehouse_id,
                           delivery.product_id,
                           delivery.issue5, delivery.issue15, delivery.issue30,
                           delivery.issue45, delivery.issue60
                      FROM delivery_out delivery
                      JOIN primary_warehouse pw ON pw.warehouse_id = delivery.warehouse_id
                ),
                stock AS (
                    SELECT ib.warehouse_id,
                           ib.product_id,
                           SUM(ib.available_qty) AS current_qty
                      FROM inventory_balance ib
                      JOIN primary_warehouse pw ON pw.warehouse_id = ib.warehouse_id
                     GROUP BY ib.warehouse_id, ib.product_id
                ),
                analysis_key AS (
                    SELECT warehouse_id, product_id FROM outbound
                    UNION
                    SELECT warehouse_id, product_id FROM stock
                )
                SELECT pw.warehouse_code AS warehouseCode,
                       pw.warehouse_name AS warehouseName,
                       pw.warehouse_type AS warehouseType,
                       p.product_code AS productCode,
                       p.product_name AS productName,
                       p.spec_model AS specModel,
                       p.unit,
                       p.purchase_price AS purchasePrice,
                       p.min_purchase_qty AS minPurchaseQty,
                       s.supplier_name AS supplierName,
                       COALESCE(st.current_qty, 0) AS currentQty,
                       COALESCE(o.issue5, 0) AS issue5,
                       COALESCE(o.issue15, 0) AS issue15,
                       COALESCE(o.issue30, 0) AS issue30,
                       COALESCE(o.issue45, 0) AS issue45,
                       COALESCE(o.issue60, 0) AS issue60
                  FROM analysis_key ak
                  JOIN primary_warehouse pw ON pw.warehouse_id = ak.warehouse_id
                  JOIN product p ON p.product_id = ak.product_id AND p.deleted = 0 AND p.status = 1 AND p.purchase_stopped_at IS NULL
                  LEFT JOIN supplier s ON s.supplier_id = p.supplier_id
                  LEFT JOIN outbound o ON o.warehouse_id = ak.warehouse_id AND o.product_id = ak.product_id
                  LEFT JOIN stock st ON st.warehouse_id = ak.warehouse_id AND st.product_id = ak.product_id
                 ORDER BY COALESCE(o.issue60, 0) DESC, p.product_name
                """);

        List<Map<String, Object>> suggestions = rows.stream()
                .map(row -> purchaseReplenishmentSuggestion(row, selectedPeriodDays))
                .toList();
        BigDecimal totalRecommendedQty = suggestions.stream()
                .map(row -> decimalValue(row.get("recommendedQty")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalFormulaQty = suggestions.stream()
                .map(row -> decimalValue(row.get("formulaReplenishQty")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<String, Object> storedAnalysis = storePurchaseReplenishmentAnalysis(
                selectedPeriodDays,
                suggestions,
                totalFormulaQty,
                totalRecommendedQty);
        return Map.of(
                "analysisId", storedAnalysis.get("analysisId"),
                "analysisNo", storedAnalysis.get("analysisNo"),
                "selectedPeriodDays", selectedPeriodDays,
                "periodDays", SMART_REPLENISHMENT_PERIOD_DAYS,
                "totalFormulaQty", totalFormulaQty,
                "totalRecommendedQty", totalRecommendedQty,
                "rows", suggestions
        );
    }

    // ==================== 私有辅助方法 ====================

    private BigDecimal insertItems(Long orderId, List<PurchaseOrderItemRequest> items) {
        BigDecimal sum=BigDecimal.ZERO;
        for (PurchaseOrderItemRequest item : items) {
            Map<String, Object> product = findProduct(item.productCode());
            Long productId = ((Number) product.get("productId")).longValue();
            BigDecimal quantity = defaultDecimal(item.quantity(), BigDecimal.ZERO);
            QuantityRules.positiveMultipleOf(quantity, (BigDecimal) product.get("minPurchaseQty"), "采购数量");
            BigDecimal price = item.estimatedUnitPrice() == null
                    ? (BigDecimal) product.get("purchasePrice")
                    : item.estimatedUnitPrice();
            jdbcTemplate.update("""
                    INSERT INTO purchase_order_item (
                      purchase_order_id, product_id, quantity, unit, estimated_unit_price, amount, received_quantity
                    ) VALUES (?, ?, ?, ?, ?, ?, 0)
                    """, orderId, productId, quantity,
                    isBlank(item.unit()) ? String.valueOf(product.get("unit")) : item.unit().trim(),
                    price, quantity.multiply(price).setScale(2,java.math.RoundingMode.HALF_UP));
            sum=sum.add(quantity.multiply(price).setScale(2,java.math.RoundingMode.HALF_UP));
        }
        return sum;
    }

    private BigDecimal suggestedPurchaseQty(BigDecimal demandQty, Map<String, Object> product) {
        BigDecimal minPurchaseQty = (BigDecimal) product.get("minPurchaseQty");
        BigDecimal unit = minPurchaseQty == null ? BigDecimal.ONE : minPurchaseQty.max(BigDecimal.ONE);
        BigDecimal base = demandQty.max(unit);
        BigDecimal multiples = base.divide(unit, 0, java.math.RoundingMode.CEILING);
        return multiples.multiply(unit).setScale(0, java.math.RoundingMode.UNNECESSARY);
    }

    private Map<String, Object> findProduct(String productCode) {
        if (isBlank(productCode)) {
            throw new IllegalArgumentException("product code is required");
        }
        var product = jdbcTemplate.queryForMap("""
                SELECT product_id AS productId, product_code AS productCode, unit, purchase_stopped_at,
                       purchase_price AS purchasePrice, min_purchase_qty AS minPurchaseQty
                  FROM product
                 WHERE product_code = ? AND deleted = 0 AND status = 1 FOR SHARE
                """, productCode.trim());
        if (product.get("purchase_stopped_at")!=null) throw new IllegalArgumentException(productCode+"已停采，不可新增采购");
        return product;
    }

    private Long findSupplierId(String supplierName) {
        if (isBlank(supplierName)) {
            throw new IllegalArgumentException("supplier is required");
        }
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT supplier_id FROM supplier WHERE supplier_name = ? AND deleted = 0 AND status = 1 LIMIT 1",
                Long.class,
                supplierName.trim()
        );
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("supplier does not exist or is disabled");
        }
        return ids.get(0);
    }

    private Long findFirstEnabledSupplierId() {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT supplier_id FROM supplier WHERE deleted = 0 AND status = 1 ORDER BY supplier_id LIMIT 1",
                Long.class
        );
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("no enabled supplier can generate purchase plan");
        }
        return ids.get(0);
    }

    private static Long nullableLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private Long resolveDemandDepartment(Map<String, Object> request) {
        String deptCode = stringValue(request.get("deptCode"));
        String deptName = stringValue(request.get("deptName"));
        OperatorContext operator = operatorContextProvider.current();
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE d.deleted = 0 AND d.status = 1");
        if (!isBlank(deptCode)) {
            where.append(" AND d.dept_code = ?");
            args.add(deptCode.trim());
            if (!isBlank(deptName)) {
                where.append(" AND d.dept_name = ?");
                args.add(deptName.trim());
            }
        } else if (!isBlank(deptName)) {
            where.append(" AND d.dept_name = ?");
            args.add(deptName.trim());
        } else if (operator.deptId() != null) {
            where.append(" AND d.dept_id = ?");
            args.add(operator.deptId());
        } else if (operator.roles().contains("ROLE_SYSTEM")) {
            return null;
        } else {
            throw new IllegalArgumentException("请选择采购需求科室");
        }
        appendPurchasableDepartmentScope(where, args, "d.dept_id");
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT d.dept_id FROM sys_dept d" + where + " ORDER BY d.dept_id",
                Long.class,
                args.toArray()
        );
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("科室不存在、已停用或超出当前操作人的数据范围");
        }
        if (ids.size() > 1) {
            throw new IllegalArgumentException("科室名称不唯一，请使用科室编码选择");
        }
        return ids.get(0);
    }

    private Long resolveOrderDepartment(Long deptId) {
        if (deptId == null) {
            throw new IllegalArgumentException("请选择订单归属部门");
        }
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE d.deleted = 0 AND d.status = 1 AND d.dept_id = ?");
        args.add(deptId);
        appendPurchasableDepartmentScope(where, args, "d.dept_id");
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT d.dept_id FROM sys_dept d" + where,
                Long.class,
                args.toArray()
        );
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("订单归属部门不存在、已停用或超出当前操作人的数据范围");
        }
        return ids.get(0);
    }

    private void appendPurchasableDepartmentScope(StringBuilder where, List<Object> args, String deptColumn) {
        new DataScopeService(operatorContextProvider)
                .appendScope(where, args, deptColumn, null, true, false);
    }

    private List<Map<String, Object>> trackingRows(Long orderId) {
        return jdbcTemplate.queryForList("""
                SELECT tracking_id AS trackingId, event_type AS eventType, event_status AS eventStatus,
                       remark, DATE_FORMAT(create_time, '%Y-%m-%d %H:%i') AS createTime
                  FROM purchase_order_tracking
                 WHERE purchase_order_id = ?
                 ORDER BY create_time, tracking_id
                """, orderId);
    }

    private void appendTracking(Long orderId, String eventType, String eventStatus, String remark) {
        jdbcTemplate.update("""
                INSERT INTO purchase_order_tracking (purchase_order_id, event_type, event_status, remark)
                VALUES (?, ?, ?, ?)
                """, orderId, eventType, eventStatus, remark);
    }

    private void writeAudit(String operationType, Long orderId, String orderNo, String remark) {
        String bizType = operationType.contains("demand") ? "purchase_demand" : "purchase_order";
        writeAudit(bizType, operationType, orderId, orderNo, remark);
    }

    private void writeAudit(String bizType, String operationType, Long orderId, String orderNo, String remark) {
        auditLogService.record(bizType, operationType, orderId, orderNo, remark);
    }

    private static Object[] prepend(Object first, List<Object> rest) {
        List<Object> args = new ArrayList<>(rest.size() + 1);
        args.add(first);
        args.addAll(rest);
        return args.toArray();
    }

    private static void validateRequest(PurchaseOrderRequest request) {
        normalizeOrderSource(request.orderSource());
        normalizePurchaseType(request.purchaseType(), request.orderSource());
        if (request.items() == null || request.items().isEmpty()) {
            throw new IllegalArgumentException("采购订单至少需要一条明细");
        }
        for (PurchaseOrderItemRequest item : request.items()) {
            if (isBlank(item.productCode()) || item.quantity() == null || item.quantity().compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("商品编码和采购数量为必填项");
            }
            com.hospital.spd.common.QuantityRules.positive(item.quantity(), "采购数量");
            if (!item.isEstimatedUnitPriceValid()) throw new IllegalArgumentException("采购单价须非负，整数最多14位，小数最多6位");
        }
    }

    private static String normalizeOrderSource(String value) {
        if (isBlank(value)) {
            return "manual";
        }
        return switch (value.trim().toLowerCase()) {
            case "manual", "手工采购", "手动采购", "临时采购", "紧急采购", "常规采购" -> "manual";
            case "plan", "计划采购" -> "plan";
            case "demand", "需求采购" -> "demand";
            default -> throw new IllegalArgumentException("订单来源仅支持手工、计划或需求");
        };
    }

    private static String normalizePurchaseType(String value, String legacyOrderSource) {
        String candidate = isBlank(value) ? legacyOrderSource : value;
        if (isBlank(candidate)) {
            return "regular";
        }
        return switch (candidate.trim().toLowerCase()) {
            case "regular", "常规采购", "manual", "手工采购", "手动采购", "plan", "计划采购", "demand", "需求采购" -> "regular";
            case "temporary", "临时采购" -> "temporary";
            case "urgent", "紧急采购" -> "urgent";
            default -> throw new IllegalArgumentException("采购类型仅支持常规、临时或紧急");
        };
    }

    private static String orderActionPermission(String action) {
        return switch (action == null ? "" : action.trim()) {
            case "submit" -> "purchase-order:submit";
            case "approve" -> "purchase-order:approve";
            case "reject" -> "purchase-order:reject";
            case "send" -> "purchase-order:send";
            case "close" -> "purchase-order:close";
            case "void" -> "purchase-order:void";
            default -> throw new IllegalArgumentException("采购订单动作无效");
        };
    }

    private Long taskNoNumeric(String no) {
        String digits = no == null ? "" : no.replaceAll("\\D", "");
        if (digits.length() > 18) {
            digits = digits.substring(digits.length() - 18);
        }
        return digits.isBlank() ? 0L : Long.parseLong(digits);
    }

    private static void appendLike(StringBuilder sql, List<Object> args, String column, String value) {
        if (!isBlank(value)) {
            sql.append(" AND ").append(column).append(" LIKE ?");
            args.add("%" + value.trim() + "%");
        }
    }

    private static Date parseDate(String value) {
        return isBlank(value) ? null : Date.valueOf(LocalDate.parse(value.trim()));
    }

    private Map<String, Object> purchaseReplenishmentSuggestion(Map<String, Object> row, int selectedPeriodDays) {
        BigDecimal currentQty = decimalValue(row.get("currentQty"));
        BigDecimal issue5 = decimalValue(row.get("issue5"));
        BigDecimal issue15 = decimalValue(row.get("issue15"));
        BigDecimal issue30 = decimalValue(row.get("issue30"));
        BigDecimal issue45 = decimalValue(row.get("issue45"));
        BigDecimal issue60 = decimalValue(row.get("issue60"));
        BigDecimal minPurchaseQty = decimalValue(row.get("minPurchaseQty"));
        ReplenishmentSuggestionCalculator.Result calculation = ReplenishmentSuggestionCalculator.calculate(
                Map.of(5, issue5, 15, issue15, 30, issue30, 45, issue45, 60, issue60),
                selectedPeriodDays,
                currentQty,
                minPurchaseQty,
                true);
        Map<String, Object> suggestion = new LinkedHashMap<>(row);
        suggestion.put("issue5", issue5);
        suggestion.put("issue15", issue15);
        suggestion.put("issue30", issue30);
        suggestion.put("issue45", issue45);
        suggestion.put("issue60", issue60);
        suggestion.put("currentQty", currentQty);
        suggestion.put("selectedIssueQty", calculation.selectedIssueQty());
        suggestion.put("formulaReplenishQty", calculation.formulaReplenishQty());
        suggestion.put("recommendedQty", calculation.recommendedQty());
        suggestion.put("formulaText", "近" + selectedPeriodDays + "天实际拣配出库数量 - 一级库当前可用库存");
        return suggestion;
    }

    private Map<String, Object> storePurchaseReplenishmentAnalysis(int selectedPeriodDays,
                                                                   List<Map<String, Object>> rows,
                                                                   BigDecimal totalFormulaQty,
                                                                   BigDecimal totalRecommendedQty) {
        String analysisNo = support.nextNo(PURCHASE_REPLENISHMENT_ANALYSIS);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO purchase_replenishment_analysis (
                      analysis_no, selected_period_days, item_count, total_formula_qty,
                      total_recommended_qty, analysis_status, remark
                    ) VALUES (?, ?, ?, ?, ?, 'analyzed', ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, analysisNo);
            ps.setInt(2, selectedPeriodDays);
            ps.setInt(3, rows.size());
            ps.setBigDecimal(4, totalFormulaQty);
            ps.setBigDecimal(5, totalRecommendedQty);
            ps.setString(6, "基于科室申请表自动分析");
            return ps;
        }, keyHolder);
        Long storedId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        for (Map<String, Object> row : rows) {
            jdbcTemplate.update("""
                    INSERT INTO purchase_replenishment_analysis_item (
                      analysis_id, warehouse_code, warehouse_name, warehouse_type, supplier_name,
                      product_code, product_name, spec_model, unit, purchase_price, min_purchase_qty,
                      current_qty, issue_5_qty, issue_15_qty, issue_30_qty, issue_45_qty, issue_60_qty,
                      selected_issue_qty, formula_replenish_qty, recommended_qty, manual_adjusted_qty, formula_text
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?)
                    """,
                    storedId,
                    row.get("warehouseCode"),
                    row.get("warehouseName"),
                    row.get("warehouseType"),
                    row.get("supplierName"),
                    row.get("productCode"),
                    row.get("productName"),
                    row.get("specModel"),
                    row.get("unit"),
                    row.get("purchasePrice"),
                    row.get("minPurchaseQty"),
                    row.get("currentQty"),
                    row.get("issue5"),
                    row.get("issue15"),
                    row.get("issue30"),
                    row.get("issue45"),
                    row.get("issue60"),
                    row.get("selectedIssueQty"),
                    row.get("formulaReplenishQty"),
                    row.get("recommendedQty"),
                    row.get("formulaText"));
        }
        return Map.of("analysisId", storedId, "analysisNo", analysisNo);
    }

    private static int smartPeriodDays(String value) {
        if (isBlank(value)) {
            return 30;
        }
        int parsed = Integer.parseInt(value.trim());
        return SMART_REPLENISHMENT_PERIOD_DAYS.contains(parsed) ? parsed : 30;
    }

    private static BigDecimal defaultDecimal(BigDecimal value, BigDecimal fallback) {
        return value == null ? fallback : value;
    }

    private static BigDecimal decimalValue(Object value, BigDecimal fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        return new BigDecimal(String.valueOf(value));
    }

    private static BigDecimal decimalValue(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        return new BigDecimal(String.valueOf(value));
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String defaultText(Object value, String fallback) {
        String text = stringValue(value);
        return text.isBlank() ? fallback : text;
    }
}
