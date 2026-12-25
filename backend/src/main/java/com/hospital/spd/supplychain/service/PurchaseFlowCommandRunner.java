package com.hospital.spd.supplychain.service;

import static com.hospital.spd.common.SqlHelper.nullIfBlank;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.supplychain.PurchaseOrderActionRequest;
import com.hospital.spd.system.service.ApprovalFlowGuard;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs purchase demand and order action commands through one flow seam.
 */
final class PurchaseFlowCommandRunner {

    private final JdbcTemplate jdbcTemplate;
    private final OperatorContextProvider operatorContextProvider;
    private final ApprovalFlowGuard approvalFlowGuard;
    private final AuditLogService auditLogService;

    PurchaseFlowCommandRunner(JdbcTemplate jdbcTemplate, OperatorContextProvider operatorContextProvider) {
        this(jdbcTemplate, operatorContextProvider, new ApprovalFlowGuard(jdbcTemplate, operatorContextProvider));
    }

    PurchaseFlowCommandRunner(JdbcTemplate jdbcTemplate,
                              OperatorContextProvider operatorContextProvider,
                              ApprovalFlowGuard approvalFlowGuard) {
        this.jdbcTemplate = jdbcTemplate;
        this.operatorContextProvider = operatorContextProvider;
        this.approvalFlowGuard = approvalFlowGuard;
        this.auditLogService = new AuditLogService(jdbcTemplate, operatorContextProvider);
    }

    private static void rejectStopped(List<Map<String,Object>> products) {
        if (products.stream().anyMatch(p -> p.get("purchase_stopped_at")!=null))
            throw new IllegalArgumentException("单据包含停采耗材，不能继续采购");
    }

    Map<String, Object> runOrderAction(String orderNo, PurchaseOrderActionRequest request) {
        Map<String, Object> order = jdbcTemplate.queryForMap("""
                SELECT po.purchase_order_id AS orderId, po.order_status AS orderStatus,
                       po.create_by AS createBy,
                       po.dept_id AS deptId
                  FROM purchase_order po
                 WHERE po.order_no = ?
                 FOR UPDATE
                """, orderNo);
        Long orderId = ((Number) order.get("orderId")).longValue();
        Map<String, Object> quantities = jdbcTemplate.queryForMap("""
                SELECT COALESCE(SUM(quantity), 0) AS orderQuantity,
                       COALESCE(SUM(received_quantity), 0) AS receivedQuantity
                  FROM purchase_order_item
                 WHERE purchase_order_id = ?
                """, orderId);
        OperatorContext operator = operatorContextProvider.current();
        String action = normalizeAction(request.action());
        String nextStatus = PurchaseFlowRules.nextOrderStatus(
                String.valueOf(order.get("orderStatus")),
                action,
                (BigDecimal) quantities.get("orderQuantity"),
                (BigDecimal) quantities.get("receivedQuantity"),
                request.opinion()
        );
        if (List.of("submit","approve","send").contains(action)) {
            var blocked=jdbcTemplate.queryForList("""
                    SELECT p.purchase_stopped_at FROM purchase_order_item i JOIN product p ON p.product_id=i.product_id
                     WHERE i.purchase_order_id=? FOR SHARE
                    """,orderId);
            rejectStopped(blocked);
        }
        if ("submit".equals(action)) {
            approvalFlowGuard.snapshotOnSubmit("purchase-management", "order-approval", orderNo,
                    number(order.get("deptId")), number(order.get("createBy")));
        }
        if ("void".equals(action)) {
            requireNoBlockingReceivingForVoid(orderId);
        }
        if (!recordApprovalForAction(action, "order-approval", orderNo,
                number(order.get("deptId")), number(order.get("createBy"))))
            return result("orderNo", orderNo, String.valueOf(order.get("orderStatus")));

        int updated = jdbcTemplate.update("""
                UPDATE purchase_order
                   SET order_status = ?,
                        approve_by = CASE WHEN ? IN ('approved', 'rejected') THEN ? ELSE approve_by END,
                       approve_time = CASE WHEN ? IN ('approved', 'rejected') THEN NOW() ELSE approve_time END,
                       send_time = CASE WHEN ? = 'sent' THEN NOW() ELSE send_time END,
                       close_time = CASE WHEN ? IN ('closed', 'voided') THEN NOW() ELSE close_time END,
                       close_reason = CASE WHEN ? IN ('closed', 'voided') THEN ? ELSE close_reason END
                 WHERE order_no = ? AND order_status = ?
                """, nextStatus, nextStatus, operator.userId(), nextStatus, nextStatus, nextStatus, nextStatus,
                nullIfBlank(request.opinion()), orderNo, order.get("orderStatus"));
        if (updated != 1) {
            throw new IllegalArgumentException("采购订单状态已变化，请刷新后重试");
        }
        appendTracking(orderId, action, nextStatus, nullIfBlank(request.opinion()));
        writeAudit(action, orderId, orderNo, request.opinion());
        return result("orderNo", orderNo, nextStatus);
    }

    Map<String, Object> runDemandAction(String demandNo, PurchaseOrderActionRequest request) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT demand_id AS demandId, demand_status AS demandStatus,
                       dept_id AS deptId, create_by AS createBy
                 FROM purchase_demand
                 WHERE demand_no = ?
                 FOR UPDATE
                """, demandNo);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("purchase demand not found");
        }
        String currentStatus = String.valueOf(rows.get(0).get("demandStatus"));
        if ("approve".equals(normalizeAction(request.action())) && List.of("approved", "ordered").contains(currentStatus)) {
            return result("demandNo", demandNo, currentStatus);
        }
        String nextStatus = PurchaseFlowRules.nextDemandStatus(
                String.valueOf(rows.get(0).get("demandStatus")),
                request.action()
        );
        if (List.of("submit","approve").contains(normalizeAction(request.action()))) {
            rejectStopped(jdbcTemplate.queryForList("""
                    SELECT p.purchase_stopped_at FROM purchase_demand d JOIN product p ON p.product_id=d.product_id
                     WHERE d.demand_no=? FOR SHARE
                    """,demandNo));
        }
        if (!recordApprovalForAction(request.action(), "demand-review", demandNo,
                number(rows.get(0).get("deptId")), number(rows.get(0).get("createBy")))) return result("demandNo", demandNo, String.valueOf(rows.get(0).get("demandStatus")));

        jdbcTemplate.update("""
                UPDATE purchase_demand
                   SET demand_status = ?,
                       approved_quantity = CASE WHEN ? = 'approved' THEN quantity ELSE approved_quantity END,
                       approve_time = CASE WHEN ? IN ('approved', 'rejected') THEN NOW() ELSE approve_time END,
                       approved_by = ?
                 WHERE demand_no = ? AND demand_status = ?
                """, nextStatus, nextStatus, nextStatus,
                "approved".equals(nextStatus) ? operatorContextProvider.current().userId() : null,
                demandNo, rows.get(0).get("demandStatus"));
        writeAudit("purchase_demand", request.action(),
                ((Number) rows.get(0).get("demandId")).longValue(), demandNo, request.opinion());
        return result("demandNo", demandNo, nextStatus);
    }

    private void appendTracking(Long orderId, String eventType, String eventStatus, String remark) {
        jdbcTemplate.update("""
                INSERT INTO purchase_order_tracking (purchase_order_id, event_type, event_status, remark)
                VALUES (?, ?, ?, ?)
                """, orderId, eventType, eventStatus, remark);
    }

    private void requireNoBlockingReceivingForVoid(Long orderId) {
        List<Map<String, Object>> receivingRows = jdbcTemplate.queryForList("""
                SELECT receiving_status AS receivingStatus
                  FROM receiving_order
                 WHERE purchase_order_id = ?
                   AND receiving_status IN ('draft', 'approved')
                 ORDER BY receiving_order_id
                 FOR UPDATE
                """, orderId);
        if (receivingRows.isEmpty()) {
            return;
        }
        boolean hasDraft = receivingRows.stream()
                .anyMatch(row -> "draft".equals(String.valueOf(row.get("receivingStatus"))));
        if (hasDraft) {
            throw new IllegalArgumentException("采购订单存在待验收收货单，请先处理收货单后再作废");
        }
        throw new IllegalArgumentException("采购订单存在已审核的收货单，不能作废");
    }

    private void writeAudit(String operationType, Long orderId, String orderNo, String remark) {
        writeAudit("purchase_order", operationType, orderId, orderNo, remark);
    }

    private void writeAudit(String bizType, String operationType, Long bizId, String bizNo, String remark) {
        auditLogService.record(bizType, operationType, bizId, bizNo, remark);
    }

    private boolean recordApprovalForAction(String action, String node, String documentNo, Long deptId, Long ownerId) {
        String normalized = normalizeAction(action);
        return !"approve".equals(normalized) && !"reject".equals(normalized)
                || approvalFlowGuard.recordDecision("purchase-management", node, documentNo, deptId, ownerId, "approve".equals(normalized));
    }

    private static Long number(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static String normalizeAction(String action) {
        return action == null ? "" : action.trim();
    }

    private static Map<String, Object> result(String noKey, String no, String status) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put(noKey, no);
        result.put("status", status);
        return result;
    }
}
