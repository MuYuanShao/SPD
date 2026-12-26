package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.common.service.InventoryEventCommand;
import com.hospital.spd.supplychain.*;
import com.hospital.spd.system.service.ApprovalFlowGuard;
import static com.hospital.spd.common.service.DocumentKind.*;
import static com.hospital.spd.common.SqlHelper.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.*;

/**
 * Coordinates receiving acceptance and stock-in creation while keeping purchase order fulfillment aligned.
 */
@Service
public class ReceivingOrderService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ReagentService reagents;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ProcurementControlService controls;

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final OperatorContextProvider operatorContextProvider;
    private final PurchaseFulfillmentService purchaseFulfillmentService;
    private final ApprovalFlowGuard approvalFlowGuard;
    private final SettlementPointService settlementPointService;
    private final ReceivingPermissionGuard permissionGuard;
    private final AuditLogService auditLogService;

    public ReceivingOrderService(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support, OperatorContext::system, new PurchaseFulfillmentService(jdbcTemplate),
                new ApprovalFlowGuard(jdbcTemplate), new SettlementPointService(jdbcTemplate, support));
    }

    public ReceivingOrderService(JdbcTemplate jdbcTemplate,
                                 SupplyChainSupport support,
                                 OperatorContextProvider operatorContextProvider) {
        this(jdbcTemplate, support, operatorContextProvider, new PurchaseFulfillmentService(jdbcTemplate),
                new ApprovalFlowGuard(jdbcTemplate, operatorContextProvider),
                new SettlementPointService(jdbcTemplate, support));
    }

    public ReceivingOrderService(JdbcTemplate jdbcTemplate,
                                 SupplyChainSupport support,
                                 OperatorContextProvider operatorContextProvider,
                                 PurchaseFulfillmentService purchaseFulfillmentService) {
        this(jdbcTemplate, support, operatorContextProvider, purchaseFulfillmentService,
                new ApprovalFlowGuard(jdbcTemplate, operatorContextProvider),
                new SettlementPointService(jdbcTemplate, support));
    }

    public ReceivingOrderService(JdbcTemplate jdbcTemplate,
                                 SupplyChainSupport support,
                                 OperatorContextProvider operatorContextProvider,
                                 PurchaseFulfillmentService purchaseFulfillmentService,
                                 ApprovalFlowGuard approvalFlowGuard) {
        this(jdbcTemplate, support, operatorContextProvider, purchaseFulfillmentService, approvalFlowGuard,
                new SettlementPointService(jdbcTemplate, support));
    }
    public ReceivingOrderService(JdbcTemplate jdbcTemplate,
                                 SupplyChainSupport support,
                                 OperatorContextProvider operatorContextProvider,
                                 PurchaseFulfillmentService purchaseFulfillmentService,
                                 ApprovalFlowGuard approvalFlowGuard,
                                 SettlementPointService settlementPointService) {
        this(jdbcTemplate, support, operatorContextProvider, purchaseFulfillmentService, approvalFlowGuard,
                settlementPointService, new AuditLogService(jdbcTemplate, operatorContextProvider));
    }

    @Autowired
    public ReceivingOrderService(JdbcTemplate jdbcTemplate,
                                 SupplyChainSupport support,
                                 OperatorContextProvider operatorContextProvider,
                                 PurchaseFulfillmentService purchaseFulfillmentService,
                                 ApprovalFlowGuard approvalFlowGuard,
                                 SettlementPointService settlementPointService,
                                 AuditLogService auditLogService) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.operatorContextProvider = operatorContextProvider;
        this.purchaseFulfillmentService = purchaseFulfillmentService;
        this.approvalFlowGuard = approvalFlowGuard;
        this.settlementPointService = settlementPointService;
        this.permissionGuard = new ReceivingPermissionGuard(jdbcTemplate, operatorContextProvider);
        this.auditLogService = auditLogService;
    }

    // ===== 公开方法 =====

    private void appendScope(StringBuilder sql, List<Object> args, String dept, String owner) {
        new com.hospital.spd.common.DataScopeService(operatorContextProvider).appendScope(sql, args, dept, owner);
    }

    private void requireReceiptAccess(String receivingNo) {
        if (operatorContextProvider.current().canViewAllData()) return;
        StringBuilder sql = new StringBuilder("""
                SELECT ro.receiving_order_id FROM receiving_order ro
                  JOIN warehouse w ON w.warehouse_id = ro.warehouse_id WHERE ro.receiving_no = ?
                """);
        List<Object> args = new ArrayList<>();
        args.add(receivingNo);
        appendScope(sql, args, "w.dept_id", "ro.receiver_id");
        requireVisible(sql, args);
    }

    private void requirePurchaseAccess(String orderNo) {
        if (isBlank(orderNo) || operatorContextProvider.current().canViewAllData()) return;
        StringBuilder sql = new StringBuilder("SELECT po.purchase_order_id FROM purchase_order po WHERE po.order_no = ?");
        List<Object> args = new ArrayList<>();
        args.add(orderNo);
        appendScope(sql, args, "po.dept_id", "po.create_by");
        requireVisible(sql, args);
    }

    private void requireWarehouseAccess(Long warehouseId) {
        if (operatorContextProvider.current().canViewAllData()) return;
        StringBuilder sql = new StringBuilder("SELECT warehouse_id FROM warehouse WHERE warehouse_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(warehouseId);
        appendScope(sql, args, "dept_id", null);
        requireVisible(sql, args);
    }

    private void requireVisible(StringBuilder sql, List<Object> args) {
        if (jdbcTemplate.queryForList(sql.toString(), Long.class, args.toArray()).size() != 1)
            throw new org.springframework.security.access.AccessDeniedException("无权访问该收货单、采购订单或库房");
    }

    public Map<String, Object> list(Map<String, String> params) {
        permissionGuard.require("receiving-order:read");
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("""
                 WHERE 1 = 1
                """);
        appendScope(where, args, "w.dept_id", "ro.receiver_id");
        appendLike(where, args, "w.warehouse_name", params.get("warehouseName"));
        if (!isBlank(params.get("startDate"))) {
            where.append(" AND ro.create_time >= ?");
            args.add(java.sql.Date.valueOf(params.get("startDate")));
        }
        if (!isBlank(params.get("endDate"))) {
            where.append(" AND ro.create_time < DATE_ADD(?, INTERVAL 1 DAY)");
            args.add(java.sql.Date.valueOf(params.get("endDate")));
        }
        appendLike(where, args, "CONCAT_WS(' ',ro.receiving_no,ro.delivery_note_no,ro.original_note_no)", params.get("receivingNo"));
        appendLike(where, args, "po.order_no", params.get("purchaseOrderNo"));
        appendLike(where, args, "s.supplier_name", params.get("supplierName"));
        String summaryWhere = where.toString();
        List<Object> summaryArgs = new ArrayList<>(args);
        String sortTime = "ro.create_time";
        if (!isBlank(params.get("status"))) {
            where.append(" AND (CASE WHEN ro.receiving_status='draft' AND ro.accepted_at IS NOT NULL THEN 'accepted' ELSE ro.receiving_status END) = ?");
            args.add(params.get("status").trim());
        } else if (!isBlank(params.get("statusGroup"))) {
            switch (params.get("statusGroup").trim()) {
                case "pending" -> where.append(" AND ro.receiving_status = 'draft'");
                case "completed" -> {
                    where.append(" AND ro.receiving_status IN ('approved', 'rejected')");
                    sortTime = "COALESCE(ro.receive_time, ro.update_time, ro.create_time)";
                }
                default -> throw new IllegalArgumentException("收货状态分组不正确");
            }
        }

        String fromClause = """
                  FROM receiving_order ro
                  LEFT JOIN purchase_order po ON po.purchase_order_id = ro.purchase_order_id
                  JOIN supplier s ON s.supplier_id = ro.supplier_id
                  JOIN warehouse w ON w.warehouse_id = ro.warehouse_id
                  LEFT JOIN receiving_order_item roi ON roi.receiving_order_id = ro.receiving_order_id
                """;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT ro.receiving_order_id) " + fromClause + where,
                Long.class, args.toArray());

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT ro.receiving_order_id AS receivingOrderId, ro.receiving_no AS receivingNo,
                       po.order_no AS purchaseOrderNo, s.supplier_name AS supplierName,
                       s.supplier_id AS supplierId, w.warehouse_code AS warehouseCode,
                       w.warehouse_name AS warehouseName,
                       CASE WHEN ro.receiving_status='draft' AND ro.accepted_at IS NOT NULL THEN 'accepted'
                            ELSE ro.receiving_status END AS receivingStatus,
                       ro.source_system AS sourceSystem,ro.external_supply_no AS externalSupplyNo,
                       ro.delivery_note_no AS deliveryNoteNo, ro.original_note_no AS originalNoteNo,
                       CAST(ro.original_note_amount AS CHAR) AS originalNoteAmount,
                       CAST(ro.shipment_amount AS CHAR) AS shipmentAmount,
                       CASE WHEN ro.purchase_order_id IS NULL THEN 'temporary' ELSE 'purchase_order' END AS sourceType,
                       ro.receiving_type AS receivingType, ro.is_agent AS isAgent, ro.initial_stock AS initialStock,
                       DATE_FORMAT(ro.receive_time, '%Y-%m-%d %H:%i') AS receiveTime,
                       DATE_FORMAT(ro.update_time, '%Y-%m-%d %H:%i:%s') AS updateTime,
                       DATE_FORMAT(ro.create_time, '%Y-%m-%d %H:%i') AS createTime,
                       COUNT(roi.item_id) AS itemCount,
                       COALESCE(SUM(roi.quantity), 0) AS receiveQuantity,
                       COALESCE(SUM(roi.amount), 0) AS receiveAmount
                  FROM receiving_order ro
                  LEFT JOIN purchase_order po ON po.purchase_order_id = ro.purchase_order_id
                  JOIN supplier s ON s.supplier_id = ro.supplier_id
                  JOIN warehouse w ON w.warehouse_id = ro.warehouse_id
                  LEFT JOIN receiving_order_item roi ON roi.receiving_order_id = ro.receiving_order_id
                """ + where + " GROUP BY ro.receiving_order_id ORDER BY " + sortTime
                        + " DESC, ro.receiving_order_id DESC LIMIT ? OFFSET ?",
                queryArgs.toArray());

        String summarySql = """
                SELECT COUNT(DISTINCT ro.receiving_order_id) AS totalReceipts,
                       COUNT(DISTINCT CASE WHEN ro.receiving_status = 'draft' THEN ro.receiving_order_id END) AS draftCount,
                       COUNT(DISTINCT CASE WHEN ro.receiving_status = 'approved' THEN ro.receiving_order_id END) AS approvedCount,
                       COUNT(DISTINCT CASE WHEN ro.receiving_status = 'rejected' THEN ro.receiving_order_id END) AS rejectedCount,
                       COUNT(DISTINCT CASE WHEN ro.receiving_status IN ('approved', 'rejected') THEN ro.receiving_order_id END) AS completedCount
                """ + fromClause + summaryWhere;
        Map<String, Object> summary = summaryArgs.isEmpty()
                ? jdbcTemplate.queryForMap(summarySql)
                : jdbcTemplate.queryForMap(summarySql, summaryArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq, summary);
    }

    public Map<String, Object> detail(String receivingNo) {
        return detail(receivingNo, Map.of());
    }

    public Map<String, Object> detail(String receivingNo, Map<String, String> params) {
        requireReceiptAccess(receivingNo);
        permissionGuard.require("receiving-order:read");
        PageRequest pageReq = PageRequest.from(params);
        Map<String, Object> order = jdbcTemplate.queryForMap("""
                SELECT ro.receiving_order_id AS receivingOrderId, ro.receiving_no AS receivingNo,
                       po.order_no AS purchaseOrderNo, s.supplier_name AS supplierName,
                       s.supplier_id AS supplierId, w.warehouse_code AS warehouseCode,
                       w.warehouse_name AS warehouseName,
                       CASE WHEN ro.receiving_status='draft' AND ro.accepted_at IS NOT NULL THEN 'accepted'
                            ELSE ro.receiving_status END AS receivingStatus,
                       ro.source_system AS sourceSystem,ro.external_supply_no AS externalSupplyNo,
                       ro.delivery_note_no AS deliveryNoteNo, ro.original_note_no AS originalNoteNo,
                       CAST(ro.original_note_amount AS CHAR) AS originalNoteAmount,
                       CAST(ro.shipment_amount AS CHAR) AS shipmentAmount,
                       CASE WHEN ro.purchase_order_id IS NULL THEN 'temporary' ELSE 'purchase_order' END AS sourceType,
                       ro.receiving_type AS receivingType, ro.is_agent AS isAgent, ro.initial_stock AS initialStock,
                       CASE WHEN ro.receiving_status='approved' THEN
                           (SELECT SUM(i.amount) FROM receiving_order_item i WHERE i.receiving_order_id=ro.receiving_order_id)
                           WHEN ro.receiving_status='rejected' THEN 0 END AS postedAmount,
                       ro.remark, DATE_FORMAT(ro.receive_time, '%Y-%m-%d %H:%i') AS receiveTime,
                       DATE_FORMAT(ro.update_time, '%Y-%m-%d %H:%i:%s') AS updateTime,
                       DATE_FORMAT(ro.create_time, '%Y-%m-%d %H:%i') AS createTime
                  FROM receiving_order ro
                  LEFT JOIN purchase_order po ON po.purchase_order_id = ro.purchase_order_id
                  JOIN supplier s ON s.supplier_id = ro.supplier_id
                  JOIN warehouse w ON w.warehouse_id = ro.warehouse_id
                 WHERE ro.receiving_no = ?
                """, receivingNo);
        Long receivingOrderId = ((Number) order.get("receivingOrderId")).longValue();
        List<Object> itemArgs = new ArrayList<>();
        itemArgs.add(receivingOrderId);
        StringBuilder itemWhere = new StringBuilder(" WHERE roi.receiving_order_id = ?");
        String keyword = params.get("keyword");
        if (!isBlank(keyword)) {
            itemWhere.append("""
                     AND (
                       p.product_code LIKE ?
                       OR p.product_name LIKE ?
                       OR roi.production_batch_no LIKE ?
                       OR ib.system_batch_no LIKE ?
                     )
                    """);
            String likeKeyword = "%" + keyword.trim() + "%";
            itemArgs.add(likeKeyword);
            itemArgs.add(likeKeyword);
            itemArgs.add(likeKeyword);
            itemArgs.add(likeKeyword);
        }
        Long total = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                  FROM receiving_order_item roi
                  JOIN product p ON p.product_id = roi.product_id
                  LEFT JOIN inventory_batch ib ON ib.receiving_item_id = roi.item_id
                """ + itemWhere, Long.class, itemArgs.toArray());
        List<Object> queryArgs = new ArrayList<>(itemArgs);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT p.product_code AS productCode, p.product_name AS productName, p.spec_model AS specModel,
                       roi.purchase_order_item_id AS purchaseOrderItemId, roi.production_batch_no AS productionBatchNo,
                       roi.udi_code AS udiCode,
                       DATE_FORMAT(roi.production_date, '%Y-%m-%d') AS productionDate,
                       DATE_FORMAT(roi.expire_date, '%Y-%m-%d') AS expireDate,
                       roi.quantity, roi.qualified_quantity AS qualifiedQuantity,
                       roi.unqualified_quantity AS unqualifiedQuantity,
                       roi.unit_price AS batchUnitPrice, roi.amount, poi.estimated_unit_price AS orderUnitPrice,
                       ib.ownership_type AS ownershipType, ib.settlement_mode AS settlementMode,
                       ib.system_batch_no AS systemBatchNo
                  FROM receiving_order_item roi
                  JOIN product p ON p.product_id = roi.product_id
                  LEFT JOIN inventory_batch ib ON ib.receiving_item_id = roi.item_id
                  LEFT JOIN purchase_order_item poi ON poi.item_id = roi.purchase_order_item_id AND poi.product_id = roi.product_id
                """ + itemWhere + """
                 ORDER BY roi.item_id
                 LIMIT ? OFFSET ?
                """, queryArgs.toArray());
        Map<String, Object> itemsPage = PageResponse.of(items, total == null ? 0 : total, pageReq);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order", order);
        result.put("itemsPage", itemsPage);
        result.put("items", items);
        result.put("total", total == null ? 0 : total);
        result.put("page", pageReq.page());
        result.put("size", pageReq.size());
        return result;
    }

    public Map<String, Object> items(String receivingNo, Map<String, String> params) {
        Map<String, Object> detail = detail(receivingNo, params);
        @SuppressWarnings("unchecked")
        Map<String, Object> page = (Map<String, Object>) detail.get("itemsPage");
        return page;
    }

    @Transactional
    public Map<String, Object> create(ReceivingOrderRequest request) {
        permissionGuard.require("receiving-order:create");
        validateRequest(request);
        ReceivingType receivingType = ReceivingType.resolve(request.receivingType(), request.isAgent());
        ReceivingSourceType sourceType = ReceivingSourceType.resolve(request.sourceType(), request.purchaseOrderNo());
        validateSource(sourceType, request.purchaseOrderNo());
        requirePurchaseAccess(request.purchaseOrderNo());
        OperatorContext operator = operatorContextProvider.current();
        Long purchaseOrderId = sourceType == ReceivingSourceType.PURCHASE_ORDER
                ? findPurchaseOrderId(request.purchaseOrderNo()) : null;
        if (purchaseOrderId != null) {
            lockPurchaseOrders(List.of(purchaseOrderId));
        }
        new QuotaPackagePricingService(jdbcTemplate).lockReceivingProducts(null,
                request.items().stream().map(item -> item.productCode()).toList());
        validatePurchaseOrderItems(purchaseOrderId, request.items());
        Long supplierId = findSupplierId(request.supplierId(), request.supplierName(), purchaseOrderId);
        Long warehouseId = findWarehouseId(request.warehouseCode(), request.warehouseName());
        requireWarehouseAccess(warehouseId);
        requireDesignatedWarehouse(purchaseOrderId, warehouseId);
        String receivingNo = support.nextNo(RECEIVING_ORDER);

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO receiving_order (
                      receiving_no, purchase_order_id, supplier_id, warehouse_id,
                      receiving_status, receiving_type, is_agent, receiver_id, remark, initial_stock,
                      delivery_note_no, original_note_no, original_note_amount, shipment_amount
                    ) VALUES (?, ?, ?, ?, 'draft', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, receivingNo);
            if (purchaseOrderId == null) {
                ps.setObject(2, null);
            } else {
                ps.setLong(2, purchaseOrderId);
            }
            ps.setLong(3, supplierId);
            ps.setLong(4, warehouseId);
            ps.setString(5, receivingType.code());
            ps.setInt(6, receivingType.isAgent() ? 1 : 0);
            ps.setLong(7, operator.userId());
            ps.setString(8, nullIfBlank(request.remark()));
            ps.setBoolean(9, Boolean.TRUE.equals(request.initialStock()));
            ps.setString(10, nullIfBlank(request.deliveryNoteNo()));
            ps.setString(11, nullIfBlank(request.originalNoteNo()));
            ps.setBigDecimal(12, request.originalNoteAmount());
            ps.setBigDecimal(13, request.shipmentAmount());
            return ps;
        }, keyHolder);
        Long receivingOrderId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        insertReceivingItems(receivingOrderId, request.items());
        writeAudit("create", receivingOrderId, receivingNo, "创建收货单，来源：" + sourceType.code());
        return Map.of("receivingNo", receivingNo);
    }

    @Transactional
    public Map<String, Object> update(String receivingNo, ReceivingOrderRequest request) {
        requireReceiptAccess(receivingNo);
        permissionGuard.require("receiving-order:update");
        validateRequest(request);
        ReceivingType receivingType = ReceivingType.resolve(request.receivingType(), request.isAgent());
        ReceivingSourceType sourceType = ReceivingSourceType.resolve(request.sourceType(), request.purchaseOrderNo());
        validateSource(sourceType, request.purchaseOrderNo());
        requirePurchaseAccess(request.purchaseOrderNo());
        Map<String, Object> orderRef = jdbcTemplate.queryForMap("""
                SELECT receiving_order_id AS receivingOrderId, purchase_order_id AS purchaseOrderId
                  FROM receiving_order
                 WHERE receiving_no = ?
                """, receivingNo);
        Long existingPurchaseOrderId = number(orderRef.get("purchaseOrderId"));
        Long purchaseOrderId = sourceType == ReceivingSourceType.PURCHASE_ORDER
                ? findPurchaseOrderId(request.purchaseOrderNo()) : null;
        List<Long> purchaseOrderIdsToLock = new ArrayList<>();
        if (existingPurchaseOrderId != null) purchaseOrderIdsToLock.add(existingPurchaseOrderId);
        if (purchaseOrderId != null) purchaseOrderIdsToLock.add(purchaseOrderId);
        lockPurchaseOrders(purchaseOrderIdsToLock);
        new QuotaPackagePricingService(jdbcTemplate).lockReceivingProducts(receivingNo,
                request.items().stream().map(item -> item.productCode()).toList());
        Map<String, Object> order = jdbcTemplate.queryForMap("""
                SELECT receiving_order_id AS receivingOrderId, purchase_order_id AS purchaseOrderId,
                       CASE WHEN accepted_at IS NOT NULL THEN 'accepted' ELSE receiving_status END AS receivingStatus
                  FROM receiving_order
                 WHERE receiving_no = ?
                 FOR UPDATE
                """, receivingNo);
        if (!Objects.equals(number(order.get("purchaseOrderId")), existingPurchaseOrderId)) {
            throw new IllegalArgumentException("收货单关联采购订单已变化，请刷新后重试");
        }
        Long receivingOrderId = ((Number) order.get("receivingOrderId")).longValue();
        requireStatus(String.valueOf(order.get("receivingStatus")), "draft");
        approvalFlowGuard.requireNotStarted("receiving-acceptance", "receiving-approval", receivingNo);

        new com.hospital.spd.integration.McpSupplyReceiptRules(jdbcTemplate).validateEdit(receivingOrderId,purchaseOrderId,request.items());
        validatePurchaseOrderItems(purchaseOrderId, request.items());
        Long supplierId = findSupplierId(request.supplierId(), request.supplierName(), purchaseOrderId);
        Long warehouseId = findWarehouseId(request.warehouseCode(), request.warehouseName());
        requireWarehouseAccess(warehouseId);
        requireDesignatedWarehouse(purchaseOrderId, warehouseId);

        jdbcTemplate.update("""
                UPDATE receiving_order
                   SET purchase_order_id = ?, supplier_id = ?, warehouse_id = ?,
                       receiving_type = ?, is_agent = ?, remark = ?, initial_stock = COALESCE(?, initial_stock),
                       delivery_note_no = COALESCE(?, delivery_note_no), original_note_no = COALESCE(?, original_note_no),
                       original_note_amount = COALESCE(?, original_note_amount), shipment_amount = COALESCE(?, shipment_amount)
                 WHERE receiving_order_id = ?
                """, purchaseOrderId, supplierId, warehouseId,
                receivingType.code(),
                receivingType.isAgent() ? 1 : 0,
                nullIfBlank(request.remark()), request.initialStock(), nullIfBlank(request.deliveryNoteNo()),
                nullIfBlank(request.originalNoteNo()), request.originalNoteAmount(), request.shipmentAmount(), receivingOrderId);
        jdbcTemplate.update("DELETE FROM receiving_order_item WHERE receiving_order_id = ?", receivingOrderId);
        insertReceivingItems(receivingOrderId, request.items());
        writeAudit("update", receivingOrderId, receivingNo, "修改待验收收货单");
        return Map.of("receivingNo", receivingNo, "status", "draft");
    }

    @Transactional
    public Map<String, Object> action(String receivingNo, ReceivingActionRequest request) {
        requireReceiptAccess(receivingNo);
        ReceivingAction action = ReceivingAction.from(request.action());
        Map<String, Object> orderRef = jdbcTemplate.queryForMap("""
                SELECT purchase_order_id AS purchaseOrderId
                  FROM receiving_order
                 WHERE receiving_no = ?
                """, receivingNo);
        Long referencedPurchaseOrderId = number(orderRef.get("purchaseOrderId"));
        if (referencedPurchaseOrderId != null) {
            lockPurchaseOrders(List.of(referencedPurchaseOrderId));
        }
        List<Long> lockedProducts = action == ReceivingAction.REJECT ? List.of()
                : new QuotaPackagePricingService(jdbcTemplate).lockReceivingProducts(receivingNo, List.of());
        Map<String, Object> order = jdbcTemplate.queryForMap("""
                SELECT ro.receiving_order_id AS receivingOrderId, ro.purchase_order_id AS purchaseOrderId,
                       ro.warehouse_id AS warehouseId, ro.supplier_id AS supplierId, ro.receiver_id AS receiverId,
                       ro.remark AS receivingRemark, ro.receiving_status AS receivingStatus,
                       ro.accepted_at AS acceptedAt, w.separate_receipt AS separateReceipt, ro.receiving_type AS receivingType,
                       ro.is_agent AS isAgent, ro.initial_stock AS initialStock, w.dept_id AS warehouseDeptId,
                       w.receiving_enabled AS receivingEnabled, w.warehouse_type AS warehouseType,
                       w.campus_name AS warehouseCampus, w.parent_id AS warehouseParentId,
                       po.order_status AS purchaseOrderStatus,
                       po.supplier_id AS purchaseSupplierId
                 FROM receiving_order ro
                 JOIN warehouse w ON w.warehouse_id = ro.warehouse_id AND w.deleted = 0 AND w.status = 1
                 JOIN supplier s ON s.supplier_id = ro.supplier_id AND s.deleted = 0 AND s.status = 1
                 LEFT JOIN purchase_order po ON po.purchase_order_id = ro.purchase_order_id
                 WHERE receiving_no = ?
                 FOR UPDATE
                """, receivingNo);
        if (!Objects.equals(number(order.get("purchaseOrderId")), referencedPurchaseOrderId)) {
            throw new IllegalArgumentException("收货单关联采购订单已变化，请刷新后重试");
        }
        String status = String.valueOf(order.get("receivingStatus"));
        Long receivingOrderId = ((Number) order.get("receivingOrderId")).longValue();
        Long warehouseId = ((Number) order.get("warehouseId")).longValue();
        Long supplierId = ((Number) order.get("supplierId")).longValue();

        String reference=Objects.toString(order.get("receivingRemark"),"").trim();
        boolean urgent=reference.startsWith("紧急配送#");
        if (urgent && (controls==null || referencedPurchaseOrderId!=null || asBoolean(order.get("initialStock"))))
            throw new IllegalArgumentException("紧急配送仅适用非期初临时收货");

        // Keep unposted receipts draft for purchase cancellation guards. The acceptance
        // marker is immutable and blocks edits, rejection and a second approval.
        boolean post = action == ReceivingAction.POST;
        if (post != (order.get("acceptedAt") != null))
            throw new IllegalArgumentException("验收阶段已变化，请刷新后重试");
        if (action == ReceivingAction.REJECT) {
            permissionGuard.require("receiving-order:reject");
            requireStatus(status, "draft");
            if (isBlank(request.opinion())) {
                throw new IllegalArgumentException("拒收原因不能为空");
            }
            approvalFlowGuard.recordDecision("receiving-acceptance", "receiving-approval", receivingNo,
                    number(order.get("warehouseDeptId")), number(order.get("receiverId")), false);
            if (urgent) controls.completeUrgent(receivingOrderId,warehouseId,supplierId,reference,true);
            int updated = jdbcTemplate.update("UPDATE receiving_order SET receiving_status = 'rejected', remark = ? WHERE receiving_no = ? AND receiving_status = 'draft'",
                    urgent ? reference : nullIfBlank(request.opinion()), receivingNo);
            requireSingleStateChange(updated);
            writeAudit("reject", receivingOrderId, receivingNo, request.opinion());
            return Map.of("receivingNo", receivingNo, "status", "rejected");
        }

        permissionGuard.require("receiving-order:approve");
        requireStatus(status, "draft");
        if (order.containsKey("receivingType")) {
            ReceivingType.resolve(String.valueOf(order.get("receivingType")), asBoolean(order.get("isAgent")));
        }
        if (order.containsKey("receivingEnabled") && !asBoolean(order.get("receivingEnabled"))) {
            throw new IllegalArgumentException("收货库房已停用收货能力，无法审核入库");
        }
        if (order.get("purchaseOrderId") != null && order.containsKey("purchaseOrderStatus")) {
            String purchaseStatus = String.valueOf(order.get("purchaseOrderStatus"));
            if (!"approved".equals(purchaseStatus) && !"sent".equals(purchaseStatus)) {
                throw new IllegalArgumentException("采购订单当前状态不允许继续收货");
            }
            if (order.get("purchaseSupplierId") instanceof Number purchaseSupplier
                    && purchaseSupplier.longValue() != supplierId) {
                throw new IllegalArgumentException("收货单供应商与采购订单供应商不一致");
            }
        }
        if (!post && !approvalFlowGuard.recordDecision("receiving-acceptance", "receiving-approval", receivingNo,
                number(order.get("warehouseDeptId")), number(order.get("receiverId")), true))
            return Map.of("receivingNo", receivingNo, "status", "draft", "approvalRecorded", true);
        List<Long> currentProducts = jdbcTemplate.queryForList(
                "SELECT DISTINCT product_id FROM receiving_order_item WHERE receiving_order_id = ? FOR SHARE",
                Long.class, receivingOrderId);
        if (!lockedProducts.containsAll(currentProducts)) {
            throw new IllegalArgumentException("收货单商品已变化，请刷新后重新审核");
        }
        boolean separate = !post && asBoolean(order.get("separateReceipt"));
        boolean hasQualifiedInventory = approveReceiving(
                receivingOrderId, receivingNo, warehouseId, supplierId, order, separate);
        if (hasQualifiedInventory && separate) {
            requireSingleStateChange(jdbcTemplate.update("""
                    UPDATE receiving_order SET accepted_at=NOW()
                     WHERE receiving_order_id=? AND receiving_status='draft' AND accepted_at IS NULL
                    """,receivingOrderId));
            writeAudit("accept",receivingOrderId,receivingNo,"验收通过，待独立确认入库");
            return Map.of("receivingNo",receivingNo,"status","accepted");
        }
        if (urgent) controls.completeUrgent(receivingOrderId,warehouseId,supplierId,reference,!hasQualifiedInventory);
        if (!hasQualifiedInventory) {
            String reason = isBlank(request.opinion())
                    ? "全部明细验收不合格"
                    : "全部明细验收不合格：" + request.opinion().trim();
            int rejected = jdbcTemplate.update("""
                    UPDATE receiving_order
                       SET receiving_status = 'rejected', receive_time = NOW(), remark = ?
                     WHERE receiving_no = ? AND receiving_status = 'draft'
                    """, urgent ? reference : reason, receivingNo);
            requireSingleStateChange(rejected);
            writeAudit("reject", receivingOrderId, receivingNo, reason);
            return Map.of("receivingNo", receivingNo, "status", "rejected", "allUnqualified", true);
        }
        int updated = jdbcTemplate.update("""
                UPDATE receiving_order
                   SET receiving_status = 'approved', receive_time = NOW(), remark = COALESCE(?, remark)
                 WHERE receiving_no = ? AND receiving_status = 'draft'
                """, nullIfBlank(request.opinion()), receivingNo);
        requireSingleStateChange(updated);
        if (reagents!=null) reagents.sign("receiving_order",receivingOrderId);
        settlementPointService.generateForReceivingOrder(receivingOrderId);
        writeAudit("approve", receivingOrderId, receivingNo, "验收审核通过，按验收计价依据生成系统批次");
        return Map.of("receivingNo", receivingNo, "status", "approved");
    }

    public Map<String, Object> options() {
        permissionGuard.require("receiving-order:read");
        Map<String, String> firstPage = Map.of("page", "1", "size", "100");
        Object purchaseOrders = purchaseOrderOptions(firstPage).get("rows");
        Object warehouses = warehouseOptions(firstPage).get("rows");
        List<Map<String, Object>> products = jdbcTemplate.queryForList("""
                SELECT product_code AS productCode, product_name AS productName, spec_model AS specModel,
                       unit, purchase_price AS purchasePrice
                  FROM product
                 WHERE deleted = 0 AND status = 1
                 ORDER BY product_id DESC
                 LIMIT 200
                """);
        List<Map<String, Object>> suppliers = jdbcTemplate.queryForList("""
                SELECT supplier_name AS supplierName
                  FROM supplier
                 WHERE deleted = 0 AND status = 1
                 ORDER BY supplier_name
                """);
        return Map.of("purchaseOrders", purchaseOrders, "warehouses", warehouses, "products", products, "suppliers", suppliers);
    }

    public Map<String, Object> purchaseOrderOptions(Map<String, String> params) {
        permissionGuard.require("receiving-order:read");
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE po.order_status IN ('approved', 'sent') AND s.deleted = 0 AND s.status = 1");
        appendScope(where, args, "po.dept_id", "po.create_by");
        appendLike(where, args, "CONCAT(po.order_no, ' ', s.supplier_name)", params.get("keyword"));
        if (!isBlank(params.get("supplierId"))) {
            where.append(" AND po.supplier_id = ?");
            args.add(params.get("supplierId").trim());
        }
        where.append(" AND EXISTS (SELECT 1 FROM purchase_order_item poi WHERE poi.purchase_order_id = po.purchase_order_id AND poi.received_quantity < poi.quantity)");
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM purchase_order po JOIN supplier s ON s.supplier_id = po.supplier_id" + where,
                Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageReq.size());
        pageArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT po.order_no AS orderNo, s.supplier_id AS supplierId,
                       s.supplier_name AS supplierName, po.order_status AS orderStatus
                  FROM purchase_order po JOIN supplier s ON s.supplier_id = po.supplier_id
                """ + where + " ORDER BY po.create_time DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    public Map<String, Object> warehouseOptions(Map<String, String> params) {
        permissionGuard.require("receiving-order:read");
        return simpleOptions(params, "warehouse", "warehouse_id", "warehouse_code AS warehouseCode, warehouse_name AS warehouseName",
                "deleted = 0 AND status = 1 AND receiving_enabled = 1", "CONCAT(warehouse_code, ' ', warehouse_name)", "warehouse_id DESC");
    }

    public Map<String, Object> supplierOptions(Map<String, String> params) {
        permissionGuard.require("receiving-order:read");
        return simpleOptions(params, "supplier", "supplier_id", "supplier_id AS supplierId, supplier_name AS supplierName, supplier_code AS supplierCode",
                "deleted = 0 AND status = 1", "CONCAT_WS(' ', supplier_name, supplier_code)", "supplier_name, supplier_id");
    }

    public Map<String, Object> productOptions(Map<String, String> params) {
        permissionGuard.require("receiving-order:read");
        String supplierId = params.get("supplierId");
        String purchaseOrderNo = params.get("purchaseOrderNo");
        requirePurchaseAccess(purchaseOrderNo);
        String where = "deleted = 0 AND status = 1";
        List<Object> args = new ArrayList<>();
        if (!isBlank(supplierId)) {
            Long id;
            try {
                id = Long.valueOf(supplierId.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("配送商无效");
            }
            if (id <= 0) throw new IllegalArgumentException("配送商无效");
            where += " AND supplier_id IN (SELECT s.supplier_id FROM supplier s WHERE s.supplier_id = ? AND s.status = 1 AND s.deleted = 0)";
            args.add(id);
            if (!isBlank(purchaseOrderNo)) {
                where += """
                         AND EXISTS (
                           SELECT 1 FROM purchase_order_item poi
                           JOIN purchase_order po ON po.purchase_order_id = poi.purchase_order_id
                           WHERE po.order_no = ? AND po.supplier_id = product.supplier_id
                             AND po.order_status IN ('approved', 'sent')
                             AND poi.product_id = product.product_id AND poi.quantity > poi.received_quantity
                         )
                        """;
                args.add(purchaseOrderNo.trim());
            }
        } else if (!isBlank(purchaseOrderNo)) {
            throw new IllegalArgumentException("请先选择配送商");
        }
        return simpleOptions(params, "product", "product_id",
                "product_code AS productCode, product_name AS productName, spec_model AS specModel, unit, purchase_price AS purchasePrice",
                where, "CONCAT_WS(' ', product_code, product_name, spec_model)", "product_id DESC", args.toArray());
    }

    private Map<String, Object> simpleOptions(Map<String, String> params, String table, String idColumn,
                                               String selectColumns, String fixedWhere, String searchExpression,
                                               String orderBy, Object... fixedArgs) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>(List.of(fixedArgs));
        StringBuilder where = new StringBuilder(" WHERE ").append(fixedWhere);
        if ("warehouse".equals(table)) appendScope(where, args, "dept_id", null);
        appendLike(where, args, searchExpression, params.get("keyword"));
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(" + idColumn + ") FROM " + table + where,
                Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageReq.size());
        pageArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT " + selectColumns + " FROM " + table + where + " ORDER BY " + orderBy + " LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    public Map<String, Object> purchaseOrderItems(String orderNo) {
        requirePurchaseAccess(orderNo);
        permissionGuard.require("receiving-order:read");
        List<Map<String, Object>> orders = jdbcTemplate.queryForList("""
                SELECT po.purchase_order_id AS orderId, po.order_no AS orderNo,
                       s.supplier_id AS supplierId, s.supplier_name AS supplierName
                  FROM purchase_order po
                  JOIN supplier s ON s.supplier_id = po.supplier_id AND s.deleted = 0 AND s.status = 1
                 WHERE po.order_no = ? AND po.order_status IN ('approved', 'sent')
                """, orderNo);
        if (orders.isEmpty()) {
            throw new IllegalArgumentException("采购订单不存在、状态不可收货或供应商已停用");
        }
        Map<String, Object> order = orders.get(0);
        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT p.product_code AS productCode, p.product_name AS productName, p.spec_model AS specModel,
                       poi.item_id AS purchaseOrderItemId, poi.quantity - poi.received_quantity AS pendingQuantity,
                       p.product_id AS productId, p.min_purchase_qty AS minPurchaseQty, p.is_high_value AS highValue,
                       poi.unit, poi.estimated_unit_price AS estimatedUnitPrice,
                       p.purchase_price AS latestCatalogPrice
                  FROM purchase_order_item poi
                  JOIN product p ON p.product_id = poi.product_id
                 WHERE poi.purchase_order_id = ?
                   AND poi.quantity > poi.received_quantity
                 ORDER BY poi.item_id
                """, ((Number) order.get("orderId")).longValue());
        return Map.of("order", order, "items", items);
    }

    // ===== 私有辅助方法 =====

    private boolean approveReceiving(Long receivingOrderId, String receivingNo, Long warehouseId, Long supplierId,
                                     Map<String, Object> order, boolean validateOnly) {
        Object purchaseOrderIdObject = order.get("purchaseOrderId");
        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT roi.item_id AS itemId, roi.product_id AS productId, roi.production_batch_no AS productionBatchNo,
                       roi.udi_code AS udiCode, roi.purchase_order_item_id AS purchaseOrderItemId,
                       roi.production_date AS productionDate, roi.expire_date AS expireDate,
                       roi.quantity, roi.qualified_quantity AS qualifiedQuantity, roi.unqualified_quantity AS unqualifiedQuantity,
                       p.product_code AS productCode, p.product_name AS productName, p.spec_model AS specModel,
                       CASE WHEN p.deleted = 0 AND p.status = 1 THEN 0 ELSE 1 END AS productBlocked,
                       p.is_high_value AS highValue, p.is_quota_managed AS quotaManaged, m.manufacturer_name AS manufacturerName,
                       s.supplier_name AS supplierName,
                       p.purchase_price AS receiptUnitPrice,
                       CASE WHEN ro.initial_stock = 0 OR ro.purchase_order_id IS NULL THEN NULL
                            WHEN roi.purchase_order_item_id IS NOT NULL THEN line.estimated_unit_price
                            ELSE (SELECT CASE WHEN MIN(pi.estimated_unit_price) = MAX(pi.estimated_unit_price)
                                                   AND COUNT(*) = COUNT(pi.estimated_unit_price)
                                              THEN MIN(pi.estimated_unit_price) END
                                    FROM purchase_order_item pi
                                   WHERE pi.purchase_order_id = ro.purchase_order_id
                                     AND pi.product_id = roi.product_id AND pi.quantity > pi.received_quantity)
                       END AS initialOrderPrice, roi.unit_price AS previewUnitPrice
                  FROM receiving_order_item roi
                  JOIN receiving_order ro ON ro.receiving_order_id = roi.receiving_order_id
                  LEFT JOIN purchase_order_item line ON line.item_id = roi.purchase_order_item_id
                       AND line.purchase_order_id = ro.purchase_order_id AND line.product_id = roi.product_id
                  JOIN product p ON p.product_id = roi.product_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                  LEFT JOIN supplier s ON s.supplier_id = ?
                 WHERE roi.receiving_order_id = ? FOR UPDATE
                """, supplierId, receivingOrderId);

        for(var item:items) {
            if(item.get("unqualifiedQuantity") instanceof BigDecimal refused) {
                BigDecimal accepted=(BigDecimal)item.get("qualifiedQuantity");
                if(accepted==null || accepted.signum()<0 || refused.signum()<0 ||
                        accepted.add(refused).compareTo((BigDecimal)item.get("quantity"))!=0)
                    throw new IllegalArgumentException("合格数量与不合格数量之和必须等于收货数量");
            }
        }
        boolean hasQualifiedInventory = items.stream()
                .map(item -> (BigDecimal) item.get("qualifiedQuantity"))
                .filter(Objects::nonNull)
                .anyMatch(quantity -> quantity.compareTo(BigDecimal.ZERO) > 0);
        if (!hasQualifiedInventory) return false;

        for (var item : items) {
            com.hospital.spd.common.QuantityRules.positive((BigDecimal) item.get("quantity"), "收货数量");
            com.hospital.spd.common.QuantityRules.nonNegative((BigDecimal) item.get("qualifiedQuantity"), "合格数量");
            if (asBoolean(item.get("productBlocked"))) {
                throw new IllegalArgumentException("商品已停用或删除，不能审核入库：" + item.get("productCode"));
            }
            if (((BigDecimal) item.get("qualifiedQuantity")).compareTo((BigDecimal) item.get("quantity")) > 0) {
                throw new IllegalArgumentException("合格数量不能大于收货数量");
            }
            if (((BigDecimal) item.get("qualifiedQuantity")).signum() > 0) {
                validateDates((Date) item.get("productionDate"), (Date) item.get("expireDate"), true);
            }
        }
        validateHighValueUdisBeforeInventoryMutation(items);
        validatePurchaseRemainingBeforeInventoryMutation(purchaseOrderIdObject, items);
        requireDesignatedWarehouse(number(order.get("purchaseOrderId")), warehouseId);
        if (validateOnly) return true;
        Long receiptWarehouseId = resolveReceiptWarehouse(warehouseId, order);

        for (Map<String, Object> item : items.stream().sorted(java.util.Comparator.comparing(item -> !(item.get("purchaseOrderItemId") instanceof Number))).toList()) {
            Long itemId = ((Number) item.get("itemId")).longValue();
            Long productId = ((Number) item.get("productId")).longValue();
            BigDecimal qualifiedQty = (BigDecimal) item.get("qualifiedQuantity");
            int highValueUnitCount = isHighValue(item) ? exactHighValueUnitCount(qualifiedQty) : 0;
            boolean initialStock = asBoolean(order.get("initialStock"));
            BigDecimal latestPrice = receiptPrice(item, initialStock && purchaseOrderIdObject != null);
            BigDecimal previewPrice = (BigDecimal) item.get("previewUnitPrice");
            jdbcTemplate.update("UPDATE receiving_order_item SET unit_price = ?, amount = ROUND(qualified_quantity * ?,2) WHERE item_id = ?",
                    latestPrice, latestPrice, itemId);
            if (qualifiedQty == null || qualifiedQty.compareTo(BigDecimal.ZERO) == 0) {
                continue;
            }
            CreatedInventoryBatch batch = createInventoryBatch(receivingOrderId, itemId, productId, supplierId, item, latestPrice, initialStock);
            if (!initialStock && reagents!=null) reagents.snapshot(batch.batchId());
            Long inventoryEventId = applyInventoryBalance(receiptWarehouseId, productId, batch.batchId(), qualifiedQty, receivingOrderId);
            List<InventoryEventCommand.TraceLink> traceLinks = createHighValueTraceCodes(
                    receivingNo, itemId, warehouseId, item, batch, highValueUnitCount);
            support.linkInventoryEventTraceCodes(inventoryEventId, traceLinks);
            if (controls!=null && receiptWarehouseId.equals(warehouseId)) {
                controls.receipt(warehouseId,productId,batch.batchId(),qualifiedQty,supplierId,Objects.toString(order.get("receivingRemark"),"").trim());
            } else if (controls!=null) {
                controls.registerDispatch(warehouseId,productId,batch.batchId(),qualifiedQty,supplierId,Objects.toString(order.get("receivingRemark"),"").trim());
            }
            if (!receiptWarehouseId.equals(warehouseId)) {
                String remark = "收货验收后调拨至目标库房：" + receivingNo;
                var transferOut = support.consumeSpecificBatchEvent(receiptWarehouseId, productId, batch.batchId(),
                        qualifiedQty, "warehouse_transfer_out", "receiving_order", receivingOrderId, remark);
                Long transferIn = support.receiveAvailable(warehouseId, productId, batch.batchId(),
                        qualifiedQty, "warehouse_transfer_in", "receiving_order", receivingOrderId, remark);
                support.linkInventoryEventTraceCodes(transferOut.eventId(), traceLinks);
                support.linkInventoryEventTraceCodes(transferIn, traceLinks);
            }
            if (previewPrice != null && previewPrice.compareTo(latestPrice) != 0) {
                writePriceDiffAudit(receivingOrderId, receivingNo, productId, previewPrice, latestPrice);
            }
            if(item.get("purchaseOrderItemId") instanceof Number lineId) purchaseFulfillmentService.recordAcceptedReceipt(purchaseOrderIdObject,productId,qualifiedQty,lineId.longValue());
            else purchaseFulfillmentService.recordAcceptedReceipt(purchaseOrderIdObject, productId, qualifiedQty);
        }
        return true;
    }

    private void validatePurchaseRemainingBeforeInventoryMutation(Object purchaseOrderIdObject,
                                                                   List<Map<String, Object>> receivingItems) {
        if (!(purchaseOrderIdObject instanceof Number purchaseOrderId)) {
            return;
        }
        Map<Long, BigDecimal> receivingByProduct = new java.util.LinkedHashMap<>();
        for (Map<String, Object> item : receivingItems) {
            Long productId = ((Number) item.get("productId")).longValue();
            receivingByProduct.merge(productId, (BigDecimal) item.get("quantity"), BigDecimal::add);
        }
        List<Map<String, Object>> purchaseItems = jdbcTemplate.queryForList("""
                SELECT product_id AS productId,
                       SUM(quantity - received_quantity) AS remainingQuantity
                  FROM purchase_order_item
                 WHERE purchase_order_id = ?
                 GROUP BY product_id
                 FOR UPDATE
                """, purchaseOrderId.longValue());
        Map<Long, BigDecimal> remainingByProduct = new java.util.HashMap<>();
        for (Map<String, Object> purchaseItem : purchaseItems) {
            remainingByProduct.put(((Number) purchaseItem.get("productId")).longValue(),
                    (BigDecimal) purchaseItem.get("remainingQuantity"));
        }
        for (Map.Entry<Long, BigDecimal> entry : receivingByProduct.entrySet()) {
            BigDecimal remaining = remainingByProduct.getOrDefault(entry.getKey(), BigDecimal.ZERO);
            if (entry.getValue().compareTo(remaining) > 0) {
                throw new IllegalStateException("采购订单剩余可收数量已变化，本次验收未写入库存，请刷新后重试");
            }
        }
        var explicit=new java.util.LinkedHashMap<Long,BigDecimal>();
        var lineProducts=new java.util.HashMap<Long,Long>();
        for(var item:receivingItems) if(item.get("purchaseOrderItemId") instanceof Number id) {
            explicit.merge(id.longValue(),(BigDecimal)item.get("quantity"),BigDecimal::add);
            lineProducts.put(id.longValue(),((Number)item.get("productId")).longValue());
        }
        for(var entry:explicit.entrySet()) {
            BigDecimal remaining=jdbcTemplate.queryForObject("SELECT quantity-received_quantity FROM purchase_order_item WHERE item_id=? AND purchase_order_id=? AND product_id=? FOR UPDATE",BigDecimal.class,entry.getKey(),purchaseOrderId.longValue(),lineProducts.get(entry.getKey()));
            if(remaining==null || entry.getValue().compareTo(remaining)>0) throw new IllegalStateException("指定采购明细剩余可收数量不足，本次验收未写入库存");
        }
    }

    /**
     * High-value UDI validation must finish before creating batches or balances so an invalid scan cannot
     * leave partial inventory behind even when the database rejects a later trace-code insert.
     */
    private void validateHighValueUdisBeforeInventoryMutation(List<Map<String, Object>> items) {
        for (Map<String, Object> item : items) {
            if (!isHighValue(item)) {
                continue;
            }
            int unitCount = exactHighValueUnitCount((BigDecimal) item.get("qualifiedQuantity"));
            String udiCode = nullIfBlank(item.get("udiCode") instanceof String value ? value : null);
            if (udiCode == null) {
                continue;
            }
            if (unitCount == 0) continue;
            if (unitCount != 1) {
                throw new IllegalArgumentException("每件高值耗材必须使用独立 UDI；录入 UDI 时合格数量只能为 1");
            }
            Integer existing = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM udi_trace_code WHERE udi_code = ? FOR SHARE", Integer.class, udiCode);
            if (!jdbcTemplate.queryForList("SELECT exchange_id FROM free_exchange WHERE original_udi=? FOR SHARE",udiCode).isEmpty())
                throw new IllegalArgumentException("该 UDI 已有换货历史，请勿重复验收入库");
            if (!jdbcTemplate.queryForList("SELECT correction_id FROM low_unit_correction WHERE old_code=? AND state='approved' FOR SHARE",udiCode).isEmpty())
                throw new IllegalArgumentException("该 UDI 已修正，请勿重复验收入库");
            if (existing != null && existing > 0) {
                throw new IllegalArgumentException("高值耗材 UDI 已存在，请勿重复验收入库");
            }
        }
    }

    private CreatedInventoryBatch createInventoryBatch(Long receivingOrderId, Long itemId, Long productId, Long supplierId,
                                                       Map<String, Object> item, BigDecimal latestPrice, boolean initialStock) {
        String systemBatchNo = support.nextNo(INVENTORY_BATCH);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO inventory_batch (
                      system_batch_no, receiving_order_id, receiving_item_id, product_id, supplier_id,
                      production_batch_no, production_date, expire_date, batch_unit_price,
                      ownership_type, settlement_mode, status, initial_stock
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, systemBatchNo);
            ps.setLong(2, receivingOrderId);
            ps.setLong(3, itemId);
            ps.setLong(4, productId);
            ps.setLong(5, supplierId);
            ps.setString(6, (String) item.get("productionBatchNo"));
            ps.setDate(7, (Date) item.get("productionDate"));
            ps.setDate(8, (Date) item.get("expireDate"));
            ps.setBigDecimal(9, latestPrice);
            ps.setString(10, initialStock ? "hospital_owned" : "consignment");
            ps.setString(11, settlementPoint(item, initialStock));
            ps.setBoolean(12, initialStock);
            return ps;
        }, keyHolder);
        return new CreatedInventoryBatch(Objects.requireNonNull(keyHolder.getKey()).longValue(), systemBatchNo);
    }

    static BigDecimal receiptPrice(Map<String, Object> item, boolean initialWithOrder) {
        BigDecimal price = (BigDecimal) item.get(initialWithOrder ? "initialOrderPrice" : "receiptUnitPrice");
        if (price == null) throw new IllegalArgumentException(initialWithOrder
                ? "期初验收单价缺失或同商品订单价格不唯一，请核对采购明细" : "商品目录采购价缺失，请核对后再验收");
        return price;
    }

    static String settlementPoint(Map<String, Object> item, boolean initialStock) {
        if (isHighValue(item)) {
            return SettlementPointService.ACTUAL_SALE;
        }
        if (asBoolean(item.get("quotaManaged"))) {
            return SettlementPointService.DEPARTMENT_CONSUMPTION;
        }
        return initialStock ? SettlementPointService.PURCHASE_IN : SettlementPointService.DEPARTMENT_RECEIPT;
    }
    private List<InventoryEventCommand.TraceLink> createHighValueTraceCodes(String receivingNo, Long receivingItemId,
                                           Long warehouseId, Map<String, Object> item,
                                           CreatedInventoryBatch batch, int unitCount) {
        List<InventoryEventCommand.TraceLink> traceLinks = new ArrayList<>();
        if (unitCount == 0) {
            return traceLinks;
        }
        String operatorName = operatorContextProvider.current().username();
        // UDI 取验收录入的 UDI 字段（独立于唯一码）；未录入时留空，唯一码由系统自动生成
        String receivingUdi = nullIfBlank(item.get("udiCode") instanceof String value ? value : null);
        for (int index = 0; index < unitCount; index++) {
            String uniqueCode = support.nextNo(HIGH_VALUE_UNIQUE_CODE);
            jdbcTemplate.update("""
                    INSERT INTO udi_trace_code (
                      udi_code, unique_code, trace_scope, product_code, product_name, spec_model,
                      manufacturer_name, supplier_name, batch_no, expire_date, current_status,
                      responsible_person, risk_level, last_event_name, last_event_time
                    ) VALUES (?, ?, 'high_value', ?, ?, ?, ?, ?, ?, ?, 'in_stock', ?, 'normal', '中心库验收入库', NOW())
                    """, receivingUdi, uniqueCode, item.get("productCode"), item.get("productName"), item.get("specModel"),
                    item.get("manufacturerName"), item.get("supplierName"), batch.systemBatchNo(), item.get("expireDate"),
                    operatorName);
            Long traceCodeId = jdbcTemplate.queryForObject(
                    "SELECT trace_code_id FROM udi_trace_code WHERE unique_code = ?",
                    Long.class, uniqueCode);
            traceLinks.add(new InventoryEventCommand.TraceLink(traceCodeId, "high_value_unit", BigDecimal.ONE));
            jdbcTemplate.update("""
                    INSERT INTO inventory_batch_trace_code (batch_id, trace_code_id, receiving_item_id, current_warehouse_id)
                    VALUES (?, ?, ?, ?)
                    """, batch.batchId(), traceCodeId, receivingItemId, warehouseId);
            jdbcTemplate.update("""
                    INSERT INTO udi_trace_event (
                      trace_code_id, event_no, event_type, event_name, biz_no, operator_name,
                      event_time, status, remark, sort_order
                    ) VALUES (?, ?, 'center_inbound', '中心库验收入库', ?, ?, NOW(), 'done',
                              '高值耗材验收合格入库自动生成唯一码', 20)
                    """, traceCodeId, support.nextNo(UDI_TRACE_EVENT), receivingNo, operatorName);
        }
        return traceLinks;
    }

    private static boolean isHighValue(Map<String, Object> item) {
        Object value = item.get("highValue");
        return value instanceof Boolean bool ? bool : value instanceof Number number && number.intValue() == 1;
    }

    private static int exactHighValueUnitCount(BigDecimal qualifiedQuantity) {
        if (qualifiedQuantity == null) {
            throw new IllegalArgumentException("高值耗材验收合格数量不能为空");
        }
        try {
            int count = qualifiedQuantity.intValueExact();
            if (count < 0) {
                throw new IllegalArgumentException("高值耗材验收合格数量不能小于零");
            }
            return count;
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("高值耗材验收合格数量必须为整数");
        }
    }

    private record CreatedInventoryBatch(Long batchId, String systemBatchNo) {
    }

    private void requireDesignatedWarehouse(Long orderId, Long warehouseId) {
        if (orderId != null && !jdbcTemplate.queryForList("""
                SELECT purchase_order_id FROM purchase_order
                 WHERE purchase_order_id=? AND receiving_warehouse_id<>?
                """, Long.class, orderId, warehouseId).isEmpty()) {
            throw new IllegalArgumentException("收货仓需与采购订单指定仓库一致");
        }
    }

    private Long resolveReceiptWarehouse(Long targetId, Map<String, Object> order) {
        String type = Objects.toString(order.get("warehouseType"), "");
        if (!type.contains("二级") && !type.contains("三级") && !type.contains("科室库")) {
            return targetId;
        }

        var primaryWarehouses = jdbcTemplate.queryForList("""
                SELECT warehouse_id AS id, warehouse_code AS code
                  FROM warehouse
                 WHERE campus_name = ? AND deleted = 0 AND status = 1
                   AND (warehouse_type = '一级库' OR warehouse_type = '中心库')
                 ORDER BY warehouse_id FOR SHARE
                """, order.get("warehouseCampus"));
        Long parentId = number(order.get("warehouseParentId"));
        for (var warehouse : primaryWarehouses) {
            Long id = number(warehouse.get("id"));
            if (Objects.equals(id, parentId)) return id;
        }
        if (primaryWarehouses.size() == 1) return number(primaryWarehouses.get(0).get("id"));
        for (var warehouse : primaryWarehouses) {
            if ("WH-CENTER".equals(warehouse.get("code"))) return number(warehouse.get("id"));
        }
        throw new IllegalArgumentException("无法确定目标库房所属院区的一级库，请核对库房设置");
    }

    private Long applyInventoryBalance(Long warehouseId, Long productId, Long batchId, BigDecimal qualifiedQty, Long receivingOrderId) {
        if (qualifiedQty == null) {
            throw new IllegalArgumentException("验收合格数量不能为空");
        }
        return support.receiveAvailable(warehouseId, productId, batchId, qualifiedQty,
                "purchase_receive_in", "receiving_order", receivingOrderId,
                "receiving approved and stock-in completed");
    }

    private void insertReceivingItems(Long receivingOrderId, List<ReceivingItemRequest> items) {
        for (ReceivingItemRequest item : items) {
            List<Map<String, Object>> products = jdbcTemplate.queryForList("""
                    SELECT product_id AS productId, purchase_price AS purchasePrice,
                           min_purchase_qty AS minPurchaseQty
                      FROM product
                     WHERE product_code = ? AND deleted = 0 AND status = 1
                    """, item.productCode());
            if (products.isEmpty()) {
                throw new IllegalArgumentException("商品编码 " + item.productCode() + " 不存在或已停用");
            }
            Map<String, Object> product = products.get(0);
            Long productId = ((Number) product.get("productId")).longValue();
            if(item.purchaseOrderItemId()!=null) {
                Integer matches=jdbcTemplate.queryForObject("SELECT COUNT(*) FROM purchase_order_item po JOIN receiving_order ro ON ro.purchase_order_id=po.purchase_order_id WHERE ro.receiving_order_id=? AND po.item_id=? AND po.product_id=?",Integer.class,receivingOrderId,item.purchaseOrderItemId(),productId);
                if(matches==null || matches!=1) throw new IllegalArgumentException("指定采购明细与收货订单或商品不一致");
            }
            BigDecimal quantity = defaultDecimal(item.quantity(), BigDecimal.ZERO);
            com.hospital.spd.common.QuantityRules.positive(item.quantity(), "收货数量");
            BigDecimal qualified = item.qualifiedQuantity() == null ? quantity : item.qualifiedQuantity();
            BigDecimal unqualified = item.unqualifiedQuantity() == null ? BigDecimal.ZERO : item.unqualifiedQuantity();
            BigDecimal latestPrice = (BigDecimal) product.get("purchasePrice");
            jdbcTemplate.update("""
                    INSERT INTO receiving_order_item (
                      receiving_order_id, product_id, production_batch_no, udi_code, production_date, expire_date,
                      quantity, unit_price, amount, qualified_quantity, unqualified_quantity, purchase_order_item_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, receivingOrderId, productId, nullIfBlank(item.productionBatchNo()),
                    nullIfBlank(item.udiCode()),
                    parseDate(item.productionDate()), parseDate(item.expireDate()), quantity,
                    latestPrice, qualified.multiply(latestPrice).setScale(2,java.math.RoundingMode.HALF_UP), qualified, unqualified,item.purchaseOrderItemId());
        }
    }

    private Long findPurchaseOrderId(String purchaseOrderNo) {
        if (isBlank(purchaseOrderNo)) {
            return null;
        }
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT purchase_order_id FROM purchase_order WHERE order_no = ?",
                Long.class,
                purchaseOrderNo.trim()
        );
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("采购订单不存在或已失效");
        }
        return ids.get(0);
    }

    private void lockPurchaseOrders(Collection<Long> purchaseOrderIds) {
        if (purchaseOrderIds == null || purchaseOrderIds.isEmpty()) {
            return;
        }
        List<Long> ids = purchaseOrderIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        if (ids.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        jdbcTemplate.queryForList(
                "SELECT purchase_order_id FROM purchase_order WHERE purchase_order_id IN ("
                        + placeholders + ") ORDER BY purchase_order_id FOR UPDATE",
                Long.class,
                ids.toArray()
        );
    }

    private void validatePurchaseOrderItems(Long purchaseOrderId, List<ReceivingItemRequest> items) {
        if (purchaseOrderId == null) {
            return;
        }
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        Map<Long, BigDecimal> explicit = new LinkedHashMap<>();
        Map<String, List<Map<String, Object>>> capacities = new LinkedHashMap<>();
        for (ReceivingItemRequest item : items) {
            List<Map<String, Object>> rows = capacities.computeIfAbsent(item.productCode(), code -> jdbcTemplate.queryForList("""
                    SELECT po.order_status AS orderStatus, poi.item_id AS purchaseOrderItemId,
                           poi.quantity - poi.received_quantity AS remainingQuantity
                      FROM purchase_order po
                      JOIN purchase_order_item poi ON poi.purchase_order_id = po.purchase_order_id
                      JOIN product p ON p.product_id = poi.product_id
                     WHERE po.purchase_order_id = ? AND p.product_code = ? FOR UPDATE
                    """, purchaseOrderId, code));
            if (rows.isEmpty()) throw new IllegalArgumentException("收货商品不在采购订单明细中");
            String status = String.valueOf(rows.get(0).get("orderStatus"));
            if (!"approved".equals(status) && !"sent".equals(status)) throw new IllegalArgumentException("采购订单当前状态不允许收货");
            BigDecimal received = com.hospital.spd.common.QuantityRules.positive(item.quantity(), "收货数量");
            BigDecimal allRemaining = rows.stream().map(row -> (BigDecimal) row.get("remainingQuantity")).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (totals.merge(item.productCode(), received, BigDecimal::add).compareTo(allRemaining) > 0) throw new IllegalArgumentException("收货数量超过采购订单剩余可收数量");
            if (item.purchaseOrderItemId() != null) {
                BigDecimal remaining = rows.stream().filter(row -> row.get("purchaseOrderItemId") instanceof Number id && id.longValue() == item.purchaseOrderItemId())
                        .map(row -> (BigDecimal) row.get("remainingQuantity")).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("指定采购明细与收货订单或商品不一致"));
                if (explicit.merge(item.purchaseOrderItemId(), received, BigDecimal::add).compareTo(remaining) > 0) throw new IllegalArgumentException("指定采购明细剩余可收数量不足");
            }
        }
    }

    private Long findSupplierId(Long requestedSupplierId, String supplierName, Long purchaseOrderId) {
        if (purchaseOrderId != null) {
            List<Long> ids = jdbcTemplate.queryForList(
                    """
                    SELECT po.supplier_id
                      FROM purchase_order po
                      JOIN supplier s ON s.supplier_id = po.supplier_id AND s.deleted = 0 AND s.status = 1
                     WHERE po.purchase_order_id = ?
                    """,
                    Long.class, purchaseOrderId
            );
            if (ids.isEmpty()) {
                throw new IllegalArgumentException("采购订单不存在或其供应商已停用");
            }
            Long purchaseSupplierId = ids.get(0);
            if (requestedSupplierId != null && !requestedSupplierId.equals(purchaseSupplierId)) {
                throw new IllegalArgumentException("所选供应商与采购订单供应商不一致");
            }
            if (!isBlank(supplierName)) {
                List<String> names = jdbcTemplate.queryForList(
                        "SELECT supplier_name FROM supplier WHERE supplier_id = ? AND deleted = 0 AND status = 1",
                        String.class, purchaseSupplierId);
                if (!names.isEmpty() && !supplierName.trim().equals(names.get(0))) {
                    throw new IllegalArgumentException("所选供应商与采购订单供应商不一致");
                }
            }
            return purchaseSupplierId;
        }
        if (requestedSupplierId != null) {
            List<Long> ids = jdbcTemplate.queryForList(
                    "SELECT supplier_id FROM supplier WHERE supplier_id = ? AND deleted = 0 AND status = 1",
                    Long.class, requestedSupplierId);
            if (ids.isEmpty()) {
                throw new IllegalArgumentException("供应商不存在或已停用");
            }
            return ids.get(0);
        }
        if (isBlank(supplierName)) {
            throw new IllegalArgumentException("请选择有效供应商");
        }
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT supplier_id FROM supplier WHERE supplier_name = ? AND deleted = 0 AND status = 1",
                Long.class,
                supplierName.trim()
        );
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("供应商不存在或已停用");
        }
        if (ids.size() > 1) {
            throw new IllegalArgumentException("供应商名称不唯一，请使用供应商ID");
        }
        return ids.get(0);
    }

    private Long findWarehouseId(String warehouseCode, String warehouseName) {
        if (!isBlank(warehouseCode)) {
            List<Long> ids = jdbcTemplate.queryForList(
                    "SELECT warehouse_id FROM warehouse WHERE warehouse_code = ? AND deleted = 0 AND status = 1 AND receiving_enabled = 1",
                    Long.class, warehouseCode.trim());
            if (ids.isEmpty()) {
                throw new IllegalArgumentException("库房不存在、已停用或未启用收货能力");
            }
            return ids.get(0);
        }
        if (isBlank(warehouseName)) {
            throw new IllegalArgumentException("请选择收货库房");
        }
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT warehouse_id FROM warehouse WHERE warehouse_name = ? AND deleted = 0 AND status = 1 AND receiving_enabled = 1",
                Long.class,
                warehouseName.trim()
        );
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("库房不存在、已停用或未启用收货能力");
        }
        if (ids.size() > 1) {
            throw new IllegalArgumentException("库房名称不唯一，请使用库房编码");
        }
        return ids.get(0);
    }

    private static void validateSource(ReceivingSourceType sourceType, String purchaseOrderNo) {
        if (sourceType == ReceivingSourceType.PURCHASE_ORDER && isBlank(purchaseOrderNo)) {
            throw new IllegalArgumentException("采购订单收货必须选择采购订单");
        }
        if (sourceType == ReceivingSourceType.TEMPORARY && !isBlank(purchaseOrderNo)) {
            throw new IllegalArgumentException("临时收货不得携带采购订单号");
        }
    }

    private void writeAudit(String operationType, Long receivingOrderId, String receivingNo, String remark) {
        auditLogService.record("receiving_order", operationType, receivingOrderId, receivingNo, remark);
    }

    private void writePriceDiffAudit(Long receivingOrderId, String receivingNo, Long productId, BigDecimal previewPrice, BigDecimal latestPrice) {
        auditLogService.record("receiving_order", "price_diff_notice", receivingOrderId, receivingNo,
                "商品ID " + productId + " 订单预览价 " + previewPrice + "，验收入库价 " + latestPrice);
    }

    private static boolean validDocumentAmount(BigDecimal amount) {
        return amount != null && amount.signum() >= 0 && amount.stripTrailingZeros().scale() <= 2
                && amount.compareTo(BigDecimal.TEN.pow(16)) < 0;
    }

    private static void validateRequest(ReceivingOrderRequest request) {
        if (!isBlank(request.deliveryNoteNo()) || !isBlank(request.originalNoteNo())
                || request.originalNoteAmount() != null || request.shipmentAmount() != null) {
            if (isBlank(request.deliveryNoteNo()) || isBlank(request.originalNoteNo())
                    || request.deliveryNoteNo().length() > 80 || request.originalNoteNo().length() > 80
                    || !validDocumentAmount(request.originalNoteAmount()) || !validDocumentAmount(request.shipmentAmount())) {
                throw new IllegalArgumentException("请填写统一配送单号、原始随货单号及两项非负金额，金额最多两位小数");
            }
        }
        if (request.items() == null || request.items().isEmpty()) {
            throw new IllegalArgumentException("收货单至少需要一条明细");
        }
        for (ReceivingItemRequest item : request.items()) {
            if (isBlank(item.productCode()) || item.quantity() == null || item.quantity().compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("商品编码和收货数量不能为空");
            }
            com.hospital.spd.common.QuantityRules.positive(item.quantity(), "收货数量");
            BigDecimal qualified = item.qualifiedQuantity() == null ? item.quantity() : item.qualifiedQuantity();
            validateDates(parseDate(item.productionDate()), parseDate(item.expireDate()), qualified.signum() > 0);
            BigDecimal unqualified = item.unqualifiedQuantity() == null ? BigDecimal.ZERO : item.unqualifiedQuantity();
            com.hospital.spd.common.QuantityRules.nonNegative(qualified, "合格数量");
            com.hospital.spd.common.QuantityRules.nonNegative(unqualified, "不合格数量");
            if (qualified.compareTo(BigDecimal.ZERO) < 0 || unqualified.compareTo(BigDecimal.ZERO) < 0
                    || qualified.add(unqualified).compareTo(item.quantity()) != 0) {
                throw new IllegalArgumentException("合格数量与不合格数量之和必须等于收货数量");
            }
        }
    }

    private static void validateDates(Date production, Date expiry, boolean accept) {
        LocalDate today = LocalDate.now();
        if (production != null && production.toLocalDate().isAfter(today)) throw new IllegalArgumentException("生产日期不能晚于今天");
        if (accept && expiry != null && expiry.toLocalDate().isBefore(today)) throw new IllegalArgumentException("耗材已过期，不能验收入可用库存");
        if (production != null && expiry != null && production.after(expiry)) throw new IllegalArgumentException("生产日期不能晚于有效期");
    }

    private static void requireSingleStateChange(int updated) {
        if (updated != 1) {
            throw new IllegalArgumentException("收货单已被处理，请刷新后重试");
        }
    }

    private static void requireStatus(String currentStatus, String requiredStatus) {
        if (!requiredStatus.equals(currentStatus)) {
            throw new IllegalArgumentException("当前收货单状态不允许执行该操作");
        }
    }

    private static Long number(Object value) {
        return value instanceof Number number ? number.longValue() : null;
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

    private static BigDecimal defaultDecimal(BigDecimal value, BigDecimal fallback) {
        return value == null ? fallback : value;
    }

    private static boolean asBoolean(Object value) {
        return value instanceof Boolean bool ? bool : value instanceof Number number && number.intValue() == 1;
    }

}
