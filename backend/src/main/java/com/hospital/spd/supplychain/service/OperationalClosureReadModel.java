package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.system.service.FieldOptionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only projections for the operational-closure workbench and its paged business lists.
 */
@Service
public class OperationalClosureReadModel {

    private final JdbcTemplate jdbcTemplate;
    private final FieldOptionService fieldOptions;
    private final DepartmentRequisitionAccessService requisitionAccess;
    private final DataScopeService dataScope;

    public OperationalClosureReadModel(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new DepartmentRequisitionAccessService(jdbcTemplate, OperatorContext::system,
                new DataScopeService(OperatorContext::system)), new FieldOptionService(jdbcTemplate),
                new DataScopeService(OperatorContext::system));
    }

    public OperationalClosureReadModel(JdbcTemplate jdbcTemplate,
                                       DepartmentRequisitionAccessService requisitionAccess) {
        this(jdbcTemplate, requisitionAccess, new FieldOptionService(jdbcTemplate),
                new DataScopeService(OperatorContext::system));
    }

    public OperationalClosureReadModel(JdbcTemplate jdbcTemplate,
                                       DepartmentRequisitionAccessService requisitionAccess,
                                       FieldOptionService fieldOptions) {
        this(jdbcTemplate, requisitionAccess, fieldOptions, new DataScopeService(OperatorContext::system));
    }

    @Autowired
    public OperationalClosureReadModel(JdbcTemplate jdbcTemplate,
                                       DepartmentRequisitionAccessService requisitionAccess,
                                       FieldOptionService fieldOptions,
                                       DataScopeService dataScope) {
        this.jdbcTemplate = jdbcTemplate;
        this.fieldOptions = fieldOptions;
        this.requisitionAccess = requisitionAccess;
        this.dataScope = dataScope;
    }

    public Map<String, Object> overview() {
        Map<String, Object> summary = Map.of(
                "shortageTasks", count("shortage_replenishment_task", "status <> 'closed'"),
                "pendingDeliveries", count("spd_delivery_order", "status <> 'signed'"),
                "consumptions", count("department_consumption", "status <> 'reversed'"),
                "settlements", count("settlement_bill", "1 = 1"),
                "pdaRecords", count("pda_offline_record", "1 = 1"),
                "riskEvents", count("cold_chain_exception", "1 = 1") + count("recall_event", "1 = 1")
        );
        List<Map<String, Object>> events = jdbcTemplate.queryForList("""
                SELECT event_no AS eventNo, event_type AS eventType, qty_change AS qtyChange,
                       remark, DATE_FORMAT(event_time, '%Y-%m-%d %H:%i') AS eventTime
                  FROM inventory_event
                 WHERE event_type IN ('delivery_out', 'delivery_return', 'dept_consumption', 'reverse_consumption', 'recall_isolate')
                 ORDER BY event_time DESC
                 LIMIT 20
                """);
        return Map.of("summary", summary, "events", events);
    }

    public Map<String, Object> options() {
        StringBuilder deptWhere = new StringBuilder(" WHERE deleted = 0 AND status = 1");
        List<Object> deptArgs = new ArrayList<>();
        requisitionAccess.appendScope(deptWhere, deptArgs, "dept_id", null);
        String departmentsSql = """
                SELECT dept_code AS deptCode, dept_name AS deptName
                  FROM sys_dept
                """ + deptWhere + " ORDER BY dept_id LIMIT 80";
        List<Map<String, Object>> departments = deptArgs.isEmpty()
                ? jdbcTemplate.queryForList(departmentsSql)
                : jdbcTemplate.queryForList(departmentsSql, deptArgs.toArray());
        List<Map<String, Object>> warehouses = warehouseOptions("", true);
        List<Map<String, Object>> products = productOptions("", true);
        StringBuilder balanceWhere = new StringBuilder(" WHERE bal.available_qty > 0");
        List<Object> balanceArgs = new ArrayList<>();
        dataScope.appendScope(balanceWhere, balanceArgs, "w.dept_id", null);
        List<Map<String, Object>> balances = jdbcTemplate.queryForList("""
                SELECT w.warehouse_name AS warehouseName, p.product_code AS productCode, p.product_name AS productName,
                       ib.system_batch_no AS systemBatchNo, ib.batch_unit_price AS batchUnitPrice,
                       bal.available_qty AS availableQty
                  FROM inventory_balance bal
                  JOIN warehouse w ON w.warehouse_id = bal.warehouse_id
                  JOIN product p ON p.product_id = bal.product_id
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id
                """ + balanceWhere + """
                 ORDER BY bal.update_time DESC
                 LIMIT 120
                """, balanceArgs.toArray());
        return Map.of("departments", departments, "warehouses", warehouses, "products", products, "balances", balances);
    }

    public Map<String, Object> coldChainOptions(String warehouseKeyword, String productKeyword) {
        return Map.of("warehouses", warehouseOptions(warehouseKeyword.strip(), false),
                "products", productOptions(productKeyword.strip(), false));
    }

    private List<Map<String, Object>> warehouseOptions(String keyword, boolean includeType) {
        String columns = "warehouse_id AS warehouseId, warehouse_name AS warehouseName" + (includeType ? ", warehouse_type AS warehouseType" : "");
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND status = 1");
        List<Object> args = new ArrayList<>();
        dataScope.appendScope(where, args, "dept_id", null);
        String sql = "SELECT " + columns + " FROM warehouse" + where;
        if (keyword.isEmpty()) return jdbcTemplate.queryForList(sql + " ORDER BY warehouse_id LIMIT 80", args.toArray());
        args.add(keyword);
        args.add(keyword);
        args.add(keyword);
        args.add(keyword);
        return jdbcTemplate.queryForList(sql + """
                 AND (LOCATE(?, warehouse_name) > 0 OR LOCATE(?, warehouse_code) > 0)
                 ORDER BY CASE WHEN warehouse_code = ? THEN 0 WHEN warehouse_name = ? THEN 1 ELSE 2 END, warehouse_id
                 LIMIT 80
                """, args.toArray());
    }

    private List<Map<String, Object>> productOptions(String keyword, boolean includeDetails) {
        String columns = "product_code AS productCode, product_name AS productName, spec_model AS specModel, unit";
        if (includeDetails) columns += """
                , purchase_price AS purchasePrice,
                  CASE is_high_value WHEN 1 THEN 'yes' ELSE 'no' END AS highValue,
                  CASE is_cold_chain WHEN 1 THEN 'yes' ELSE 'no' END AS coldChain
                """;
        String sql = "SELECT " + columns + " FROM product WHERE deleted = 0 AND status = 1";
        if (keyword.isEmpty()) return jdbcTemplate.queryForList(sql + " ORDER BY product_id DESC LIMIT 200");
        return jdbcTemplate.queryForList(sql + """
                 AND (LOCATE(?, product_code) > 0 OR LOCATE(?, product_name) > 0)
                 ORDER BY CASE WHEN product_code = ? THEN 0 WHEN product_name = ? THEN 1 ELSE 2 END, product_id DESC
                 LIMIT 200
                """, keyword, keyword, keyword, keyword);
    }

    /** Registration only needs enabled destinations, never the cross-module stock or product lists. */
    public List<Map<String, Object>> consumptionOptions() {
        requisitionAccess.requirePermission("department-consumption:write");
        StringBuilder where = new StringBuilder(" WHERE d.deleted=0 AND d.status=1 AND w.deleted=0 AND w.status=1");
        List<Object> args = new ArrayList<>();
        requisitionAccess.appendDepartmentOptionsScope(where, args, "d.dept_id");
        return jdbcTemplate.queryForList("""
                SELECT d.dept_code AS deptCode, d.dept_name AS deptName,
                       w.warehouse_id AS warehouseId, w.warehouse_name AS warehouseName, w.warehouse_type AS warehouseType
                  FROM sys_dept d JOIN warehouse w ON w.dept_id=d.dept_id
                """ + where + " ORDER BY d.sort_order, d.dept_id, w.warehouse_id", args.toArray());
    }

    /** Lightweight, data-scoped options for the department requisition entry page. */
    public Map<String, Object> requisitionOptions() {
        requisitionAccess.requirePermission("department-requisition:read");
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND status = 1");
        List<Object> args = new ArrayList<>();
        requisitionAccess.appendScope(where, args, "dept_id", null);
        List<Map<String, Object>> departments = jdbcTemplate.queryForList("""
                SELECT dept_code AS deptCode, dept_name AS deptName
                  FROM sys_dept
                """ + where + " ORDER BY sort_order, dept_id", args.toArray());
        return Map.of("departments", departments, "warehouses", List.of(), "products", List.of(), "balances", List.of(),
                "requisitionTypes", fieldOptions.activeOptions(FieldOptionService.REQUISITION_TYPE));
    }

    /** Returns only enabled warehouses currently owned by the authorized department. */
    public List<Map<String, Object>> requisitionWarehouses(String deptCode) {
        requisitionAccess.requirePermission("department-requisition:read");
        Map<String, Object> department = requisitionAccess.resolveDepartment(deptCode, null);
        Long deptId = ((Number) department.get("deptId")).longValue();
        List<Map<String, Object>> destinations = jdbcTemplate.queryForList("""
                SELECT target.warehouse_id AS warehouseId, target.warehouse_code AS code, target.warehouse_name AS name,
                       target.warehouse_type AS type, target.campus_name AS campus, '启用' AS status,
                       ? AS relatedDepartment, 1 AS selected
                  FROM warehouse target
                """ + RequisitionRoute.TARGET + """
                 WHERE target.dept_id = ?
                   AND (warehouse_type LIKE '%二级%' OR warehouse_type LIKE '%三级%' OR warehouse_type LIKE '%科室库%')
                 ORDER BY warehouse_id
                """, department.get("deptName"), deptId);
        if (destinations.isEmpty()) return destinations;
        List<Map<String, Object>> sources = jdbcTemplate.queryForList("""
                SELECT target.warehouse_id AS targetId, source.warehouse_id AS warehouseId, source.warehouse_code AS code,
                       source.warehouse_name AS name, source.campus_name AS campus
                  FROM warehouse target
                """ + RequisitionRoute.TARGET + RequisitionRoute.SOURCE + """
                 WHERE target.dept_id = ?
                 ORDER BY source.warehouse_id
                """, deptId);
        return destinations.stream().map(destination -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>(destination);
            row.put("sourceWarehouses", sources.stream()
                    .filter(source -> java.util.Objects.equals(source.get("targetId"), destination.get("warehouseId")))
                    .toList());
            return row;
        }).toList();
    }

    // Keep summary and detail queries on the same snapshot while settlements are posted.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> list(String type, Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        if ("shortage".equals(type) || ("consumption".equals(type) && !requisitionAccess.isUnrestricted())) {
            return scopedDepartmentRecords(type, pageReq, params);
        }
        return switch (type) {
            case "delivery" -> deliveryRecords(params, pageReq);
            case "requisition" -> requisitionRecords(params, pageReq);
            case "consumption" -> PageResponse.of(jdbcTemplate.queryForList("""
                    SELECT dc.consumption_no AS bizNo, sd.dept_name AS deptName, p.product_code AS productCode,
                           p.product_name AS productName, dci.quantity-COALESCE(tr.returned_qty,lv.qty,0) AS quantity,
                    dci.unit_price AS unitPrice, IF(COALESCE(tr.returned_qty,lv.qty)>0,ROUND((dci.quantity-COALESCE(tr.returned_qty,lv.qty))*dci.unit_price,2),dci.amount) AS amount,
                    dci.item_id AS consumptionItemId,tr.label_no AS originLabelNo,
                    tr.returned_qty AS returnedLooseQty,tr.returnable_qty AS tertiaryReturnable,
                           dci.requisition_type AS requisitionType,
                           COALESCE(requisition_option.option_label, dci.requisition_type) AS requisitionTypeLabel,
                           IF(dc.status = 'confirmed', (
                               SELECT CASE MAX(CASE
                                   WHEN sb.status = 'confirmed' THEN 3
                                   WHEN si.invoice_id IS NOT NULL THEN 2
                                   WHEN approval.document_key IS NOT NULL THEN 1
                                   ELSE 0 END)
                                   WHEN 3 THEN '原消耗已确认结算'
                                   WHEN 2 THEN '关联结算单已关联发票'
                                   WHEN 1 THEN '关联结算单已开始审批'
                               END
                                 FROM department_consumption_item original
                                 JOIN settlement_bill_item sbi ON sbi.source_biz_type = 'department_consumption_item'
                                   AND sbi.source_biz_id = original.item_id
                                 JOIN settlement_bill sb ON sb.settlement_id = sbi.settlement_id
                                 LEFT JOIN invoice_settlement_allocation allocation ON allocation.settlement_id = sb.settlement_id
                                 LEFT JOIN supplier_invoice si ON si.settlement_id = sb.settlement_id OR si.invoice_id=allocation.invoice_id
                                 LEFT JOIN business_approval_run approval
                                   ON approval.document_key = CONCAT('settlement-reconciliation:settlement-confirm:', sb.settlement_no)
                                WHERE original.consumption_id = dc.consumption_id
                           ), NULL) AS reverseBlockedReason,
                           dc.status, DATE_FORMAT(dc.consume_time, '%Y-%m-%d %H:%i') AS createTime
                      FROM department_consumption dc
                      JOIN sys_dept sd ON sd.dept_id = dc.dept_id
                      JOIN department_consumption_item dci ON dci.consumption_id = dc.consumption_id
                    LEFT JOIN tertiary_loose_return_status tr ON tr.item_id=dci.item_id
                    LEFT JOIN low_value_refund_sum lv ON lv.consumption_item_id=dci.item_id
                      JOIN product p ON p.product_id = dci.product_id
                      LEFT JOIN sys_field_option requisition_option ON requisition_option.field_key = 'requisition_type'
                        AND requisition_option.option_value = dci.requisition_type
                     ORDER BY dc.consume_time DESC LIMIT ? OFFSET ?
                    """, pageReq.size(), pageReq.offset()), countJoinedRows("""
                    SELECT COUNT(*)
                      FROM department_consumption dc
                      JOIN department_consumption_item dci ON dci.consumption_id = dc.consumption_id
                    """), pageReq);
            case "red-flush" -> redFlushRecords(params, pageReq);
            case "settlement" -> settlementDetails(params, pageReq);
            case "pda" -> PageResponse.of(jdbcTemplate.queryForList("""
                    SELECT record_no AS bizNo, device_no AS deviceNo, operation_type AS operationType,
                           payload, status, DATE_FORMAT(upload_time, '%Y-%m-%d %H:%i') AS createTime
                      FROM pda_offline_record ORDER BY upload_time DESC LIMIT ? OFFSET ?
                    """, pageReq.size(), pageReq.offset()), countLong("pda_offline_record", "1 = 1"), pageReq);
            case "cold-chain" -> {
                StringBuilder where = new StringBuilder(" WHERE 1 = 1");
                List<Object> args = new ArrayList<>();
                dataScope.appendDepartmentNameScope(where, args, "warehouse_name");
                appendLike(where, args, "warehouse_name", params.get("warehouseName"));
                appendEquals(where, args, "severity", params.get("severity"));
                appendEquals(where, args, "status", params.get("status"));
                List<Object> pageArgs = new ArrayList<>(args);
                pageArgs.add(pageReq.size());
                pageArgs.add(pageReq.offset());
                Long total = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM cold_chain_exception" + where, Long.class, args.toArray());
                yield PageResponse.of(jdbcTemplate.queryForList("""
                        SELECT event_no AS bizNo, warehouse_name AS warehouseName, product_code AS productCode,
                               product_name AS productName, temperature, severity, status,
                               DATE_FORMAT(event_time, '%Y-%m-%d %H:%i') AS createTime
                          FROM cold_chain_exception
                        """ + where + " ORDER BY event_time DESC LIMIT ? OFFSET ?",
                        pageArgs.toArray()), total == null ? 0 : total, pageReq);
            }
            case "risk" -> {
                StringBuilder coldWhere = new StringBuilder(" WHERE 1 = 1");
                List<Object> coldArgs = new ArrayList<>();
                dataScope.appendDepartmentNameScope(coldWhere, coldArgs, "warehouse_name");
                StringBuilder recallWhere = new StringBuilder(" WHERE 1 = 1");
                List<Object> recallArgs = new ArrayList<>();
                dataScope.appendDepartmentNameScope(recallWhere, recallArgs, "warehouse_name");
                List<Object> pageArgs = new ArrayList<>(coldArgs);
                pageArgs.addAll(recallArgs);
                pageArgs.add(pageReq.size());
                pageArgs.add(pageReq.offset());
                Long coldTotal = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM cold_chain_exception" + coldWhere, Long.class, coldArgs.toArray());
                Long recallTotal = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM recall_event" + recallWhere, Long.class, recallArgs.toArray());
                yield PageResponse.of(jdbcTemplate.queryForList("""
                        SELECT event_no AS bizNo, '冷链异常' AS eventType, product_code AS productCode, product_name AS productName,
                               warehouse_name AS warehouseName, severity AS status, temperature AS quantity,
                               DATE_FORMAT(event_time, '%Y-%m-%d %H:%i') AS createTime
                          FROM cold_chain_exception
                        """ + coldWhere + """
                        UNION ALL
                        SELECT recall_no AS bizNo, CASE business_type WHEN 'isolate' THEN '库存隔离' ELSE '产品召回' END AS eventType, product_code AS productCode, product_name AS productName,
                               warehouse_name AS warehouseName, status, affected_qty AS quantity,
                               DATE_FORMAT(create_time, '%Y-%m-%d %H:%i') AS createTime
                          FROM recall_event
                        """ + recallWhere + " ORDER BY createTime DESC LIMIT ? OFFSET ?", pageArgs.toArray()),
                        (coldTotal == null ? 0 : coldTotal) + (recallTotal == null ? 0 : recallTotal),
                        pageReq);
            }
            case "recall" -> recallRecords(params, pageReq);
            case "high-value" -> highValueChargeDetails(params, pageReq);
            default -> PageResponse.of(List.of(), 0, pageReq);
        };
    }

    public Map<String, Object> requisitionDetails(String requisitionNo) {
        StringBuilder where = new StringBuilder(" WHERE dr.requisition_no = ?");
        List<Object> args = new ArrayList<>();
        args.add(requisitionNo);
        requisitionAccess.appendScope(where, args, "dr.dept_id", "dr.applicant_id");
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT dri.item_id AS itemId, dri.unit AS unit, p.product_code AS productCode,
                       p.product_name AS productName,
                       p.spec_model AS specModel,
                       p.spec_model AS model,
                       COALESCE(m.manufacturer_name, '-') AS manufacturerName,
                       IF(dri.factory_level_id IS NULL,COALESCE(NULLIF(dri.unit_price, 0), p.purchase_price),dri.unit_price) AS unitPrice,
                       dri.quantity AS applyQuantity,
                       dri.item_type AS itemType,
                       (SELECT qpt.template_code FROM quota_package_template qpt
                         WHERE qpt.template_id = dri.quota_template_id) AS templateCode,
                       dri.quota_template_version AS templateVersion,
                       fv.version_no AS factoryVersionNo,dri.factory_barcode AS factoryBarcode,
                       fl.unit AS factoryUnit,fl.base_qty AS factoryBaseQty,
                       dri.quota_package_quantity AS packageQuantity,
                       dri.quota_package_unit AS packageUnit,
                       dri.requested_package_count AS packageCount,
                       COALESCE(picked.pickedQty, dri.picked_quantity, 0) AS pickedQuantity,
                       GREATEST(dri.quantity - COALESCE(picked.pickedQty, dri.picked_quantity, 0), 0) AS remainingQuantity,
                       (SELECT GROUP_CONCAT(tc.unique_code ORDER BY tc.unique_code SEPARATOR ', ')
                          FROM department_requisition_trace_code rtc
                          JOIN udi_trace_code tc ON tc.trace_code_id = rtc.trace_code_id
                         WHERE rtc.requisition_item_id = dri.item_id) AS uniqueCodes,
                       IF(dri.factory_level_id IS NULL,COALESCE(NULLIF(dri.amount, 0), dri.quantity * p.purchase_price),dri.amount) AS applyAmount,
                       CASE WHEN p.is_volume_based = 1 THEN '是' ELSE '否' END AS volumeBased,
                       COALESCE(p.registration_no, '-') AS registrationNo
                  FROM department_requisition dr
                  JOIN department_requisition_item dri ON dri.requisition_id = dr.requisition_id
                  LEFT JOIN factory_pack_level fl ON fl.level_id=dri.factory_level_id
                  LEFT JOIN factory_pack_version fv ON fv.version_id=fl.version_id
                  JOIN product p ON p.product_id = dri.product_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                  LEFT JOIN (
                    SELECT requisition_item_id, SUM(pickedQty) AS pickedQty
                      FROM (
                        SELECT requisition_item_id, SUM(package_quantity) AS pickedQty
                          FROM spd_delivery_package_binding WHERE recalled = 0 AND returned = 0 GROUP BY requisition_item_id
                        UNION ALL
                        SELECT rt.requisition_item_id, COUNT(*) AS pickedQty
                          FROM department_requisition_trace_code rt
                          JOIN spd_delivery_trace_code dt ON dt.trace_code_id = rt.trace_code_id AND dt.recalled = 0
                         GROUP BY rt.requisition_item_id
                        UNION ALL
                        SELECT requisition_item_id, SUM(quantity) AS pickedQty
                          FROM spd_delivery_order WHERE delivery_type = 'loose' AND status<>'released'
                         GROUP BY requisition_item_id
                      ) sources GROUP BY requisition_item_id
                  ) picked ON picked.requisition_item_id = dri.item_id
                """ + where + " ORDER BY dri.item_id", args.toArray());
        if (rows.isEmpty()) {
            Long exists = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM department_requisition WHERE requisition_no = ?", Long.class, requisitionNo);
            if (exists != null && exists > 0) throw new org.springframework.security.access.AccessDeniedException("无权查看该科室申领单");
        }
        return Map.of("rows", rows, "total", rows.size(), "requisitionNo", requisitionNo);
    }

    private Map<String, Object> requisitionRecords(Map<String, String> params, PageRequest pageReq) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        requisitionAccess.appendScope(where, args, "dr.dept_id", "dr.applicant_id");
        appendLike(where, args, "dr.requisition_no", params.get("requisitionNo"));
        appendLike(where, args, "sd.dept_name", params.get("deptName"));
        appendEquals(where, args, "dr.status", params.get("status"));
        appendDateRange(where, args, "dr.apply_time", params);
        String orderBy = switch (params.getOrDefault("sort", "")) {
            case "timeAsc" -> "dr.apply_time ASC, dr.requisition_id ASC";
            case "departmentAsc" -> "sd.dept_name ASC, dr.apply_time DESC, dr.requisition_id DESC";
            case "departmentDesc" -> "sd.dept_name DESC, dr.apply_time DESC, dr.requisition_id DESC";
            default -> "dr.apply_time DESC, dr.requisition_id DESC";
        };
        String countSql = "SELECT COUNT(*) FROM department_requisition dr JOIN sys_dept sd ON sd.dept_id = dr.dept_id" + where;
        Long total = args.isEmpty() ? jdbcTemplate.queryForObject(countSql, Long.class)
                : jdbcTemplate.queryForObject(countSql, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageReq.size());
        pageArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT dr.requisition_no AS bizNo, sd.dept_name AS deptName,
                       COALESCE(w.warehouse_name, '-') AS warehouseName,
                       COALESCE(u.real_name, u.username, '-') AS applicantName,
                       COALESCE(SUM(dri.quantity), 0) AS totalQuantity,
                       COALESCE(SUM(COALESCE(NULLIF(dri.amount, 0), dri.quantity * p.purchase_price)), 0) AS totalAmount,
                       dr.status, DATE_FORMAT(dr.apply_time, '%Y-%m-%d %H:%i') AS createTime
                  FROM department_requisition dr
                  JOIN sys_dept sd ON sd.dept_id = dr.dept_id
                  LEFT JOIN warehouse w ON w.warehouse_id = dr.warehouse_id
                  LEFT JOIN sys_user u ON u.user_id = dr.applicant_id
                  JOIN department_requisition_item dri ON dri.requisition_id = dr.requisition_id
                  JOIN product p ON p.product_id = dri.product_id
                """ + where + """
                 GROUP BY dr.requisition_id, dr.requisition_no, sd.dept_name, w.warehouse_name,
                          u.real_name, u.username, dr.status, dr.apply_time
                """ + " ORDER BY " + orderBy + " LIMIT ? OFFSET ?", pageArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    private LocalDate queryDate(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            LocalDate date = LocalDate.parse(value.trim());
            if (date.getYear() >= 1000 && date.getYear() < 9999) return date;
        } catch (DateTimeParseException ignored) {
            // Return the same validation message for invalid and unsupported dates.
        }
        throw new IllegalArgumentException("请输入有效的日期");
    }

    private void appendDateRange(StringBuilder where, List<Object> args, String column, Map<String, String> params) {
        LocalDate from = queryDate(params.get("dateFrom"));
        LocalDate to = queryDate(params.get("dateTo"));
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("开始日期不能晚于结束日期");
        }
        if (from != null) {
            where.append(" AND ").append(column).append(" >= ?");
            args.add(from.atStartOfDay());
        }
        if (to != null) {
            where.append(" AND ").append(column).append(" < ?");
            args.add(to.plusDays(1).atStartOfDay());
        }
    }

    private Map<String, Object> scopedDepartmentRecords(String type, PageRequest page, Map<String, String> params) {
        String select;
        String from;
        String dept;
        String owner;
        String order;
        if ("shortage".equals(type)) {
            select = "task.task_no AS bizNo, task.dept_name AS deptName, task.product_code AS productCode, task.product_name AS productName, task.fulfilled_qty AS fulfilledQty, task.replenish_qty-task.fulfilled_qty AS remainingQty, task.replenish_qty AS quantity, task.min_qty AS minQty, task.current_qty AS currentQty, task.period_days AS periodDays, task.period_issue_qty AS periodIssueQty, task.avg_daily_issue_qty AS avgDailyIssueQty, task.formula_replenish_qty AS formulaReplenishQty, task.manual_adjusted AS manualAdjusted, task.formula_text AS formulaText, task.status, DATE_FORMAT(task.create_time, '%Y-%m-%d %H:%i') AS createTime";
            from = " FROM shortage_replenishment_task task";
            dept = "(SELECT CASE WHEN COUNT(*) = 1 THEN MIN(d.dept_id) ELSE NULL END FROM sys_dept d WHERE d.dept_name = task.dept_name AND d.deleted = 0)";
            owner = null; order = "task.create_time DESC, task.task_id DESC";
        } else {
            select = """
                    dc.consumption_no AS bizNo, d.dept_name AS deptName, p.product_code AS productCode,
                    p.product_name AS productName, item.quantity-COALESCE(tr.returned_qty,lv.qty,0) AS quantity,
                    item.unit_price AS unitPrice, IF(COALESCE(tr.returned_qty,lv.qty)>0,ROUND((item.quantity-COALESCE(tr.returned_qty,lv.qty))*item.unit_price,2),item.amount) AS amount,
                    item.item_id AS consumptionItemId,tr.label_no AS originLabelNo,
                    tr.returned_qty AS returnedLooseQty,tr.returnable_qty AS tertiaryReturnable,
                    dc.status, dc.consume_time AS createTime, item.requisition_type AS requisitionType,
                    COALESCE(requisition_option.option_label, item.requisition_type) AS requisitionTypeLabel
                    """;
            from = """
                    FROM department_consumption dc
                    JOIN department_consumption_item item ON item.consumption_id = dc.consumption_id
                    LEFT JOIN tertiary_loose_return_status tr ON tr.item_id=item.item_id
                    LEFT JOIN low_value_refund_sum lv ON lv.consumption_item_id=item.item_id
                    JOIN product p ON p.product_id = item.product_id
                    JOIN sys_dept d ON d.dept_id = dc.dept_id
                    LEFT JOIN sys_field_option requisition_option ON requisition_option.field_key = 'requisition_type'
                      AND requisition_option.option_value = item.requisition_type
                    """;
            dept = "dc.dept_id"; owner = "dc.consume_by"; order = "dc.consume_time DESC";
        }
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if ("shortage".equals(type)) {
            String deptName = params.getOrDefault("deptName", "").trim();
            String periodDays = params.getOrDefault("periodDays", "").trim();
            if (!deptName.isEmpty()) {
                where.append(" AND task.dept_name = ?");
                args.add(deptName);
            }
            if (!periodDays.isEmpty()) {
                where.append(" AND task.period_days = ?");
                args.add(Integer.parseInt(periodDays));
            }
        }
        if (!requisitionAccess.isUnrestricted()) requisitionAccess.appendScope(where, args, dept, owner);
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) " + from + where, Long.class, args.toArray());
        args.add(page.size()); args.add(page.offset());
        return PageResponse.of(jdbcTemplate.queryForList("SELECT " + select + from + where + " ORDER BY " + order + " LIMIT ? OFFSET ?", args.toArray()), total == null ? 0 : total, page);
    }

    public Map<String, Object> redFlushOptions() {
        StringBuilder where = new StringBuilder(" WHERE d.deleted = 0 AND d.status = 1");
        List<Object> args = new ArrayList<>();
        requisitionAccess.appendScope(where, args, "d.dept_id", null);
        var departments = jdbcTemplate.queryForList(
                "SELECT d.dept_code AS deptCode, d.dept_name AS deptName FROM sys_dept d" + where
                        + " ORDER BY d.dept_name, d.dept_id", args.toArray());
        var warehouses = jdbcTemplate.queryForList("""
                SELECT d.dept_code AS deptCode, w.warehouse_id AS warehouseId, w.warehouse_name AS warehouseName
                  FROM sys_dept d JOIN warehouse w ON w.dept_id = d.dept_id AND w.deleted = 0
                """ + where + " ORDER BY w.warehouse_name, w.warehouse_id", args.toArray());
        return Map.of("departments", departments, "warehouses", warehouses);
    }

    public Map<String, Object> redFlushDetail(String flushNo) {
        StringBuilder where = new StringBuilder(" WHERE flush.flush_no = ?");
        List<Object> args = new ArrayList<>();
        args.add(flushNo);
        requisitionAccess.appendScope(where, args, "dc.dept_id", "dc.consume_by");
        var headers = jdbcTemplate.queryForList("""
                SELECT flush.flush_no AS flushNo, flush.source_consumption_no AS sourceNo,
                       dc.consumption_id AS consumptionId, d.dept_name AS deptName,
                       w.warehouse_name AS warehouseName, flush.status,
                       flush.affected_settlements IS NOT NULL AS settlementDetailsCaptured
                  FROM consumption_red_flush flush
                  LEFT JOIN department_consumption dc ON dc.consumption_no = flush.source_consumption_no
                  LEFT JOIN sys_dept d ON d.dept_id = dc.dept_id
                  LEFT JOIN warehouse w ON w.warehouse_id = dc.warehouse_id
                """ + where, args.toArray());
        if (headers.isEmpty()) throw new IllegalArgumentException("红冲单不存在或无权查看");
        var header = headers.get(0);
        var items = jdbcTemplate.queryForList("""
                SELECT e.event_id AS eventId, p.product_code AS productCode, p.product_name AS productName,
                       b.system_batch_no AS batchNo, e.qty_change AS quantity, p.unit
                  FROM inventory_event e
                  LEFT JOIN inventory_batch b ON b.batch_id = e.batch_id
                  LEFT JOIN product p ON p.product_id = e.product_id
                 WHERE e.source_biz_type = 'department_consumption' AND e.source_biz_id = ?
                   AND e.event_type = 'department_consumption_reverse_in'
                 ORDER BY e.event_id
                """, header.get("consumptionId"));
        var settlements = jdbcTemplate.queryForList("""
                SELECT detail.settlement_no AS settlementNo, detail.removed_amount AS removedAmount
                  FROM consumption_red_flush flush, JSON_TABLE(COALESCE(flush.affected_settlements, JSON_ARRAY()),
                       '$[*]' COLUMNS (settlement_no VARCHAR(50) PATH '$.settlementNo',
                                       removed_amount DECIMAL(18,4) PATH '$.removedAmount')) detail
                 WHERE flush.flush_no = ? ORDER BY detail.settlement_no
                """, flushNo);
        var lines = jdbcTemplate.queryForList("""
                SELECT d.bill AS settlementNo, d.line_id AS itemId, d.src AS consumptionItemId,
                       d.supplier_id AS supplierId, d.vendor AS supplierName, d.batch_id AS batchId,
                       d.batch_no AS batchNo, d.trace_id AS traceCodeId, d.label_no AS labelNo,
                       d.qty AS quantity, d.price AS unitPrice, d.amt AS amount, d.delta AS rounding
                  FROM consumption_red_flush f, JSON_TABLE(f.affected_settlements,
                   '$[*]' COLUMNS (bill VARCHAR(50) PATH '$.settlementNo',
                   NESTED PATH '$.lines[*]' COLUMNS (
                     line_id BIGINT PATH '$.itemId', src BIGINT PATH '$.consumptionItemId',
                     supplier_id BIGINT PATH '$.supplierId', vendor VARCHAR(255) PATH '$.supplierName',
                     batch_id BIGINT PATH '$.batchId', batch_no VARCHAR(128) PATH '$.batchNo',
                     trace_id BIGINT PATH '$.traceCodeId', label_no VARCHAR(128) PATH '$.labelNo',
                     qty DECIMAL(18,4) PATH '$.quantity', price DECIMAL(18,6) PATH '$.unitPrice',
                     amt DECIMAL(18,4) PATH '$.amount', delta DECIMAL(24,4) PATH '$.rounding'
                   ))) d
                 WHERE f.flush_no=? AND d.line_id IS NOT NULL ORDER BY d.bill,d.line_id
                """, flushNo);
        return Map.of("record", header, "items", items, "settlements", settlements, "settlementLines", lines);
    }

    private Map<String, Object> redFlushRecords(Map<String, String> params, PageRequest pageReq) {
        String from = """
                 FROM consumption_red_flush flush
                 LEFT JOIN department_consumption dc ON dc.consumption_no = flush.source_consumption_no
                 LEFT JOIN sys_dept d ON d.dept_id = dc.dept_id
                 LEFT JOIN warehouse w ON w.warehouse_id = dc.warehouse_id
                """;
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        requisitionAccess.appendScope(where, args, "dc.dept_id", "dc.consume_by");
        appendEquals(where, args, "d.dept_code", params.get("deptCode"));
        String warehouseId = params.get("warehouseId");
        if (warehouseId != null && !warehouseId.isBlank()) {
            try {
                where.append(" AND dc.warehouse_id = ?");
                args.add(Long.parseLong(warehouseId));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("库房参数无效", e);
            }
        }
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*)" + from + where, Long.class, args.toArray());
        args.add(pageReq.size());
        args.add(pageReq.offset());
        var rows = jdbcTemplate.queryForList("""
                SELECT flush.flush_no AS bizNo, flush.source_consumption_no AS sourceNo,
                       d.dept_name AS deptName, w.warehouse_name AS warehouseName,
                       flush.flush_type AS flushType, flush.status, flush.remark,
                       DATE_FORMAT(flush.create_time, '%Y-%m-%d %H:%i') AS createTime
                """ + from + where + " ORDER BY flush.create_time DESC, flush.flush_no DESC LIMIT ? OFFSET ?", args.toArray());
        return PageResponse.of(rows, total == null ? 0L : total, pageReq);
    }

    private Map<String, Object> recallRecords(Map<String, String> params, PageRequest pageReq) {
        String sourceEvents = """
                FROM inventory_event e
                WHERE e.source_biz_type = 'recall_event' AND e.source_biz_id = r.recall_id
                  AND (e.event_type = 'warehouse_transfer_out'
                       OR (e.event_type = 'recall_isolate' AND (r.business_type = 'isolate' OR NOT EXISTS (
                           SELECT 1 FROM inventory_event transfer
                            WHERE transfer.source_biz_type = 'recall_event'
                              AND transfer.source_biz_id = r.recall_id
                              AND transfer.event_type = 'warehouse_transfer_out'
                       ))))
                """;
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        dataScope.appendDepartmentNameScope(where, args, "r.warehouse_name");
        appendDateRange(where, args, "r.create_time", params);
        appendLike(where, args, "r.product_name", params.get("productName"));
        appendLike(where, args, "r.product_code", params.get("productCode"));
        String deptName = params.get("deptName");
        if (deptName != null && !deptName.isBlank()) {
            where.append(" AND EXISTS (SELECT 1 ").append(sourceEvents).append(" AND e.dept_name_snapshot LIKE ?)");
            args.add("%" + deptName.trim() + "%");
        }
        String from = " FROM recall_event r" + where;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*)" + from, Long.class, args.toArray());
        args.add(pageReq.size());
        args.add(pageReq.offset());
        var rows = jdbcTemplate.queryForList("""
                SELECT r.recall_no AS bizNo, r.business_type AS businessType, r.freeze_kind AS freezeKind, r.release_requested_by AS releaseApplicant, r.product_code AS productCode,
                       r.product_name AS productName, r.warehouse_name AS warehouseName,
                       r.affected_qty AS quantity, r.status, r.reason,
                       DATE_FORMAT(r.received_time, '%Y-%m-%d %H:%i:%s') AS receivedTime,
                       DATE_FORMAT(r.create_time, '%Y-%m-%d %H:%i:%s') AS createTime,
                       (SELECT GROUP_CONCAT(DISTINCT e.dept_name_snapshot ORDER BY e.dept_name_snapshot SEPARATOR '、')
                """ + sourceEvents + ") AS sourceDepartments" + from
                + " ORDER BY r.create_time DESC, r.recall_id DESC LIMIT ? OFFSET ?", args.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    private Map<String, Object> deliveryRecords(Map<String, String> params, PageRequest pageReq) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        requisitionAccess.appendScope(where,args,"dr.dept_id","dr.applicant_id");
        appendLike(where, args, "d.delivery_no", params.get("deliveryNo"));
        appendLike(where, args, "d.requisition_no", params.get("requisitionNo"));
        appendLike(where, args, "d.dept_name", params.get("deptName"));
        appendLike(where, args, "d.warehouse_name", params.get("warehouseName"));
        appendAnyLike(where, args, List.of("d.product_code", "d.product_name"), params.get("productKeyword"));
        String labelNo = params.get("labelNo");
        if (labelNo != null && !labelNo.isBlank()) {
            where.append("""
                     AND EXISTS (
                       SELECT 1 FROM spd_delivery_package_binding b
                       JOIN quota_package_label qpl ON qpl.label_id = b.label_id
                       WHERE b.delivery_id = d.delivery_id AND b.recalled = 0 AND qpl.label_no LIKE ?
                     )
                    """);
            args.add("%" + labelNo.trim() + "%");
        }
        appendEquals(where, args, "d.status", params.get("status"));
        String dateColumn = "approval".equals(params.get("dateType")) ? "dr.approve_time" : "d.create_time";
        appendDateBoundary(where, args, dateColumn, params.get("dateFrom"), false);
        appendDateBoundary(where, args, dateColumn, params.get("dateTo"), true);

        String from = """
                 FROM spd_delivery_order d
                 LEFT JOIN department_requisition dr ON dr.requisition_no = d.requisition_no
                 LEFT JOIN sys_field_option requisition_option ON requisition_option.field_key = 'requisition_type'
                   AND requisition_option.option_value = COALESCE(d.requisition_type, dr.requisition_type)
                """ + where;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*)" + from, Long.class, args.toArray());

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT d.delivery_id AS deliveryId, d.delivery_no AS bizNo,
                       d.requisition_no AS sourceNo, d.dept_name AS deptName,
                       COALESCE(d.requisition_type, dr.requisition_type) AS requisitionType,
                       COALESCE(requisition_option.option_label, d.requisition_type, dr.requisition_type) AS requisitionTypeLabel,
                       d.warehouse_name AS warehouseName, d.product_code AS productCode, d.product_name AS productName,
                       d.quantity, d.status, d.delivery_type AS deliveryType,
                       d.handoff_by handoffBy,d.handoff_route handoffRoute,IF(d.status='picked',NULL,d.handoff_box) handoffBox,d.actual_signer actualSigner,
                       d.refusal_action refusalAction,d.refusal_reason refusalReason,d.verified_at verifiedAt,
                       (EXISTS(SELECT 1 FROM spd_delivery_reservation r WHERE r.delivery_id=d.delivery_id AND r.status='return_pending')
                        OR EXISTS(SELECT 1 FROM spd_delivery_package_binding b JOIN quota_package_label q ON q.label_id=b.label_id
                           WHERE b.delivery_id=d.delivery_id AND b.returned=1 AND b.recalled=0 AND q.status='return_pending'
                             AND NOT EXISTS(SELECT 1 FROM spd_delivery_package_binding n WHERE n.label_id=b.label_id AND n.binding_id>b.binding_id)))
                       AS returnPending,
                       DATE_FORMAT(dr.approve_time, '%Y-%m-%d %H:%i:%s') AS requisitionCreatedAt,
                       CASE WHEN dr.status IN ('picked', 'signed') THEN (
                           SELECT DATE_FORMAT(MAX(outgoing.create_time), '%Y-%m-%d %H:%i:%s')
                             FROM spd_delivery_order outgoing
                            WHERE outgoing.requisition_no = dr.requisition_no
                              AND outgoing.status IN ('picked', 'signed')
                       ) END AS pickingCompletedAt,
                       CASE
                         WHEN dr.status = 'partial_picked' THEN (
                           SELECT DATE_FORMAT(MAX(partial.create_time), '%Y-%m-%d %H:%i:%s')
                             FROM spd_delivery_order partial
                            WHERE partial.requisition_no = dr.requisition_no AND partial.status IN ('picked', 'signed')
                         )
                         WHEN dr.status IN ('picked', 'signed') THEN (
                           SELECT DATE_FORMAT(previous.create_time, '%Y-%m-%d %H:%i:%s')
                             FROM spd_delivery_order previous
                            WHERE previous.requisition_no = dr.requisition_no AND previous.status IN ('picked', 'signed')
                            ORDER BY previous.create_time DESC, previous.delivery_id DESC
                            LIMIT 1 OFFSET 1
                         )
                       END AS partialPickingCompletedAt,
                       DATE_FORMAT(d.sign_time, '%Y-%m-%d %H:%i') AS finishTime,
                       DATE_FORMAT(d.create_time, '%Y-%m-%d %H:%i') AS createTime
                """ + from + """
                 ORDER BY d.create_time DESC, d.delivery_id DESC LIMIT ? OFFSET ?
                """, queryArgs.toArray());
        return PageResponse.of(withDeliveryLabelCodes(rows), total == null ? 0L : total, pageReq);
    }

    private List<Map<String, Object>> withDeliveryLabelCodes(List<Map<String, Object>> rows) {
        if (rows.isEmpty()) return rows;
        List<Long> deliveryIds = rows.stream().map(row -> ((Number) row.get("deliveryId")).longValue()).toList();
        String placeholders = String.join(", ", Collections.nCopies(deliveryIds.size(), "?"));
        Map<Long, List<String>> labelsByDelivery = new HashMap<>();
        Map<Long, List<String>> tracesByDelivery = new HashMap<>();
        for (Map<String, Object> label : jdbcTemplate.queryForList("""
                SELECT b.delivery_id AS deliveryId, qpl.label_no AS labelNo
                  FROM spd_delivery_package_binding b
                  JOIN quota_package_label qpl ON qpl.label_id = b.label_id
                 WHERE b.recalled = 0 AND b.delivery_id IN (%s)
                 ORDER BY b.delivery_id, qpl.label_no
                """.formatted(placeholders), deliveryIds.toArray())) {
            long deliveryId = ((Number) label.get("deliveryId")).longValue();
            labelsByDelivery.computeIfAbsent(deliveryId, id -> new ArrayList<>()).add((String) label.get("labelNo"));
        }
        for (Map<String, Object> trace : jdbcTemplate.queryForList("""
                SELECT dtc.delivery_id AS deliveryId, tc.unique_code AS uniqueCode
                  FROM spd_delivery_trace_code dtc
                  JOIN udi_trace_code tc ON tc.trace_code_id = dtc.trace_code_id
                 WHERE dtc.recalled = 0 AND dtc.delivery_id IN (%s)
                 ORDER BY dtc.delivery_id, tc.unique_code
                """.formatted(placeholders), deliveryIds.toArray())) {
            long deliveryId = ((Number) trace.get("deliveryId")).longValue();
            tracesByDelivery.computeIfAbsent(deliveryId, id -> new ArrayList<>()).add((String) trace.get("uniqueCode"));
        }
        return rows.stream().<Map<String, Object>>map(row -> {
            List<String> codes = labelsByDelivery.getOrDefault(((Number) row.get("deliveryId")).longValue(), List.of());
            List<String> traces = tracesByDelivery.getOrDefault(((Number) row.get("deliveryId")).longValue(), List.of());
            Map<String, Object> result = new LinkedHashMap<>(row);
            result.put("labelCodes", codes);
            result.put("labelNos", codes.isEmpty() ? null : String.join(", ", codes));
            result.put("uniqueCodes", traces);
            result.put("packageCount", (long) codes.size());
            return result;
        }).toList();
    }

    private Map<String, Object> settlementDetails(Map<String, String> params, PageRequest pageReq) {
        String goodsType = params.getOrDefault("goodsType", "");
        if (!List.of("", "high_value", "quota_package", "loose", "unknown").contains(goodsType)) {
            throw new IllegalArgumentException("不支持的结算货型");
        }
        String sql = """
                SELECT sbi.item_id AS settlementItemId, sbi.settlement_campus AS settlementCampus, sbi.attribution_basis AS attributionBasis,
                       sb.settlement_id AS settlementId,
                       (EXISTS (SELECT 1 FROM supplier_invoice inv WHERE inv.settlement_id=sb.settlement_id)
                        OR EXISTS (SELECT 1 FROM invoice_settlement_allocation alloc WHERE alloc.settlement_id=sb.settlement_id))
                           AS creditInvoiceLinked,
                       sb.supplier_id AS settlementSupplierId,
                       sb.settlement_no AS settlementNo,
                       COALESCE((SELECT GROUP_CONCAT(k.kind ORDER BY k.kind) FROM billing_conflict_kind k
                         WHERE k.charge_no=hvc.charge_no AND k.occurrences>k.reviewed_count),
                         (SELECT GROUP_CONCAT(k.kind ORDER BY k.kind) FROM low_value_billing_conflict k
                         WHERE k.charge_detail_id=lv.charge_detail_id AND k.occurrences>k.reviewed_count)) AS billingConflicts,
                       COALESCE((SELECT SUM(k.occurrences) FROM billing_conflict_kind k
                         WHERE k.charge_no=hvc.charge_no),
                         (SELECT SUM(k.occurrences) FROM low_value_billing_conflict k
                         WHERE k.charge_detail_id=lv.charge_detail_id)) AS conflictVersion,
                       COALESCE(sd.dept_name, hvc.dept_name, tc.current_department, '-') AS settlementDept,
                       COALESCE(w.warehouse_name, tc.current_location, '-') AS settlementWarehouse,
                       p.product_code AS productCode,
                       p.product_name AS productName,
                       COALESCE(p.generic_name, p.product_name, '-') AS genericName,
                       p.spec_model AS specModel,
                       COALESCE(m.manufacturer_name, '-') AS manufacturerName,
                       COALESCE(p.registration_no, '-') AS registrationNo,
                       s.supplier_name AS settlementSupplier,
                       p.unit,
                       sbi.unit_price AS unitPrice,
                       sbi.quantity AS settlementQuantity,
                       sbi.amount AS settlementAmount,
                       COALESCE(sbi.goods_type, CASE WHEN sbi.source_biz_type = 'high_value_charge' THEN 'high_value'
                            WHEN qpl.label_id IS NOT NULL THEN 'quota_package'
                            WHEN EXISTS (SELECT 1 FROM inventory_batch_trace_code historical_trace WHERE historical_trace.batch_id = sbi.batch_id) THEN 'high_value' ELSE 'loose' END) AS goodsType,
                       qpl.label_id AS packageLabelId,
                       qpl.package_quantity AS packageQuantity,
                       CASE WHEN qpl.label_id IS NOT NULL AND sbi.item_id = (
                           SELECT MIN(other.item_id) FROM settlement_bill_item other
                           LEFT JOIN department_consumption_item oi
                             ON other.source_biz_type = 'department_consumption_item' AND oi.item_id = other.source_biz_id
                           LEFT JOIN department_consumption oc ON oc.consumption_id = oi.consumption_id
                           WHERE other.product_id = qpl.product_id
                             AND (other.trace_code_id = qpl.trace_code_id
                               OR (other.trace_code_id IS NULL AND oc.related_biz_type = 'quota_package_label'
                                   AND oc.related_biz_id = qpl.label_id))
                       ) THEN 1 ELSE 0 END AS packageCount,
                       CASE WHEN qpl.label_id IS NOT NULL THEN sbi.quantity ELSE 0 END AS packageBaseQuantity,
                       CASE WHEN COALESCE(sbi.goods_type, CASE WHEN sbi.source_biz_type = 'high_value_charge' THEN 'high_value'
                            WHEN qpl.label_id IS NOT NULL THEN 'quota_package'
                            WHEN EXISTS (SELECT 1 FROM inventory_batch_trace_code historical_trace WHERE historical_trace.batch_id = sbi.batch_id) THEN 'high_value' ELSE 'loose' END) = 'high_value' THEN sbi.quantity ELSE 0 END AS highValueQuantity,
                       CASE WHEN COALESCE(sbi.goods_type, CASE WHEN sbi.source_biz_type = 'high_value_charge' THEN 'high_value'
                            WHEN qpl.label_id IS NOT NULL THEN 'quota_package'
                            WHEN EXISTS (SELECT 1 FROM inventory_batch_trace_code historical_trace WHERE historical_trace.batch_id = sbi.batch_id) THEN 'high_value' ELSE 'loose' END) = 'loose' THEN sbi.quantity ELSE 0 END AS looseQuantity,
                       ROUND(COALESCE(qpl.settlement_unit_price * qpl.package_quantity,
                           (SELECT SUM(src.source_qty * src.unit_price)
                              FROM quota_package_label_source src WHERE src.label_id = qpl.label_id)), 4) AS packageAmount,
                       CASE WHEN p.is_volume_based = 1 THEN '是' ELSE '否' END AS volumeBased,
                       COALESCE(tc.udi_code, '-') AS uid,
                       COALESCE(tc.unique_code, '-') AS uniqueCode,
                       COALESCE(tc.package_label_no, qpl.label_no, '-') AS quotaPackageCode,
                       CASE WHEN p.is_medical_insurance_payment = 1 THEN '是' ELSE '否' END AS medicalInsurancePayment,
                       COALESCE(p.volume_based_type, '-') AS volumeBasedType,
                       COALESCE(p.medical_insurance_payment_type, '-') AS medicalInsurancePaymentType,
                       COALESCE(al.operator_name, '-') AS settlementOperator,
                       DATE_FORMAT(sb.confirm_time, '%Y-%m-%d %H:%i') AS settlementTime,
                       DATE_FORMAT(sb.generate_time, '%Y-%m-%d %H:%i') AS createTime,
                       COALESCE(sd.finance_dept_name, '-') AS financeDepartment,
                       COALESCE(tc.patient_name_masked,
                                JSON_UNQUOTE(JSON_EXTRACT(dc.patient_info, '$.patientNameMasked')),
                                JSON_UNQUOTE(JSON_EXTRACT(dc.patient_info, '$.patientName')),
                                '-') AS patientName,
                       sb.status,
                       COALESCE(sbi.requisition_type, dci.requisition_type) AS requisitionType,
                       COALESCE(requisition_option.option_label, sbi.requisition_type, dci.requisition_type) AS requisitionTypeLabel,
                       COALESCE(
                           (SELECT dr.apply_time
                              FROM spd_delivery_package_binding pb
                              JOIN spd_delivery_order d ON d.delivery_id = pb.delivery_id
                              JOIN department_requisition dr ON dr.requisition_id = pb.requisition_id
                             WHERE pb.label_id = qpl.label_id AND pb.returned=0 AND pb.recalled=0 AND pb.product_id = sbi.product_id
                               AND d.sign_time <= dc.consume_time
                             ORDER BY d.sign_time DESC, d.delivery_id DESC LIMIT 1),
                           (SELECT dr.apply_time
                              FROM spd_delivery_trace_code dt
                              JOIN spd_delivery_order d ON d.delivery_id = dt.delivery_id
                              JOIN department_requisition dr ON dr.requisition_no = d.requisition_no
                             WHERE dt.trace_code_id = sbi.trace_code_id
                               AND d.sign_time <= COALESCE(hvc.charge_time, hvc.create_time, dc.consume_time)
                             ORDER BY d.sign_time DESC, d.delivery_id DESC LIMIT 1),
                           (SELECT dr.apply_time
                              FROM department_requisition_trace_code rt
                              JOIN department_requisition dr ON dr.requisition_id = rt.requisition_id
                              JOIN department_requisition_item ri ON ri.item_id = rt.requisition_item_id
                             WHERE rt.trace_code_id = sbi.trace_code_id
                               AND ri.product_id = sbi.product_id
                               AND rt.create_time <= COALESCE(hvc.charge_time, hvc.create_time, dc.consume_time))
                       ) AS requisitionAppliedAt,
                       sb.generate_time AS generatedAt,
                       sb.settlement_period AS period
                  FROM settlement_bill_item sbi
                  JOIN settlement_bill sb ON sb.settlement_id = sbi.settlement_id
                  JOIN supplier s ON s.supplier_id = sb.supplier_id
                  JOIN product p ON p.product_id = sbi.product_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                  LEFT JOIN department_consumption_item dci
                    ON sbi.source_biz_type = 'department_consumption_item'
                   AND dci.item_id = sbi.source_biz_id
                  LEFT JOIN sys_field_option requisition_option ON requisition_option.field_key = 'requisition_type'
                    AND requisition_option.option_value = COALESCE(sbi.requisition_type, dci.requisition_type)
                  LEFT JOIN department_consumption dc ON dc.consumption_id = dci.consumption_id
                  LEFT JOIN quota_package_label qpl ON qpl.product_id = sbi.product_id
                    AND sbi.source_biz_type = 'department_consumption_item'
                    AND (qpl.trace_code_id = sbi.trace_code_id
                      OR (sbi.trace_code_id IS NULL AND dc.related_biz_type = 'quota_package_label'
                          AND dc.related_biz_id = qpl.label_id))
                  LEFT JOIN sys_dept sd ON sd.dept_id = dc.dept_id
                  LEFT JOIN warehouse w ON w.warehouse_id = dc.warehouse_id
                  LEFT JOIN high_value_charge hvc
                    ON sbi.source_biz_type = 'high_value_charge'
                   AND hvc.charge_id = sbi.source_biz_id
                  LEFT JOIN low_value_binding_line lv ON lv.consumption_item_id=dci.item_id
                  LEFT JOIN udi_trace_code tc ON tc.trace_code_id = sbi.trace_code_id
                  LEFT JOIN audit_log al
                    ON al.audit_id = (
                      SELECT MAX(confirm_audit.audit_id)
                        FROM audit_log confirm_audit
                       WHERE confirm_audit.biz_type = 'settlement_bill'
                         AND confirm_audit.operation_type = 'confirm_settlement'
                         AND confirm_audit.biz_id = sb.settlement_id
                    )
                """;
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        appendEquals(where, args, "detail.goodsType", goodsType);
        appendLike(where, args, "detail.settlementDept", params.get("deptName"));
        appendLike(where, args, "CONCAT_WS(' ', detail.uid, detail.uniqueCode, detail.quotaPackageCode)", params.get("traceCode"));
        appendLike(where, args, """
                CONCAT_WS(' ', detail.productCode, detail.productName, detail.genericName,
                    detail.specModel, detail.manufacturerName, detail.registrationNo)
                """.strip(), params.get("productKeyword"));
        appendDateRange(where, args, "detail.requisitionAppliedAt", params);
        String orderBy = switch (params.getOrDefault("sort", "")) {
            case "timeAsc" -> "detail.requisitionAppliedAt IS NULL, detail.requisitionAppliedAt ASC, ";
            case "timeDesc" -> "detail.requisitionAppliedAt DESC, ";
            case "departmentAsc" -> "detail.settlementDept ASC, detail.requisitionAppliedAt DESC, ";
            case "departmentDesc" -> "detail.settlementDept DESC, detail.requisitionAppliedAt DESC, ";
            default -> "detail.requisitionAppliedAt DESC, ";
        };
        Map<String, Object> summary = jdbcTemplate.queryForMap("""
                SELECT COUNT(*) AS rowCount,
                       COUNT(DISTINCT detail.settlementId) AS documentCount,
                       COUNT(DISTINCT detail.settlementSupplierId) AS supplierCount,
                       COUNT(DISTINCT detail.packageLabelId) AS packageCount,
                       COALESCE(SUM(detail.settlementQuantity), 0) AS totalQuantity,
                       COALESCE(SUM(detail.settlementAmount), 0) AS totalAmount,
                       COALESCE(SUM(detail.looseQuantity), 0) AS looseQuantity,
                       COALESCE(SUM(detail.highValueQuantity), 0) AS highValueQuantity
                  FROM (
                """ + sql + ") detail" + where, args.toArray());
        long total = ((Number) summary.getOrDefault("rowCount", 0)).longValue();
        args.add(pageReq.size());
        args.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT detail.*, DATE_FORMAT(detail.requisitionAppliedAt, '%Y-%m-%d %H:%i:%s') AS requisitionTime
                  FROM (
                """ + sql + ") detail" + where
                + " ORDER BY " + SettlementDetailSort.orderBy(params, orderBy)
                + " LIMIT ? OFFSET ?", args.toArray());
        return PageResponse.of(rows, total, pageReq, summary);
    }

    @org.springframework.beans.factory.annotation.Value("${SPD_REFUND_TEST_ENABLED:false}")
    private boolean refundTestEnabled;

    private void appendChargeScope(StringBuilder where,List<Object> args) {
        dataScope.appendDepartmentNameScope(where,args,"hvc.dept_name");
        // The display name alone cannot disambiguate departments across campuses.
        dataScope.appendScope(where,args,"(SELECT sw.dept_id FROM warehouse sw WHERE sw.warehouse_id=hvc.deduction_warehouse_id AND sw.deleted=0)",null,true,false);
    }

    String scopedTestCharge(String no) {
        if (!refundTestEnabled) throw new org.springframework.security.access.AccessDeniedException("退费测试未启用");
        if (no == null || no.isBlank()) throw new IllegalArgumentException("请选择计费单");
        StringBuilder where = new StringBuilder("""
                SELECT hvc.external_charge_no FROM high_value_charge hvc
                 WHERE hvc.charge_no=? AND hvc.source_system='HIS' AND hvc.quantity=1
                   AND hvc.trace_code_id IS NOT NULL AND hvc.external_charge_no IS NOT NULL
                   AND hvc.status IN ('charged','refunded')
                """);
        List<Object> args = new ArrayList<>();
        args.add(no);
        appendChargeScope(where,args);
        var charges = jdbcTemplate.queryForList(where.toString(),String.class,args.toArray());
        if (charges.size()!=1) throw new IllegalArgumentException("未找到当前权限范围内可测试的HIS计费单");
        return charges.get(0);
    }

    private Map<String, Object> highValueChargeDetails(Map<String, String> params, PageRequest pageReq) {
        StringBuilder where = new StringBuilder("""
                 WHERE p.deleted = 0
                   AND p.is_chargeable = 1
                   AND (p.is_high_value = 1 OR hvc.charge_id IS NOT NULL)
                """);
        List<Object> args = new ArrayList<>();
        appendChargeScope(where,args);
        appendEquals(where,args,"hvc.source_system",params.get("sourceSystem"));
        appendEquals(where,args,"hvc.status",params.get("chargeStatus"));
        appendEquals(where,args,"hvc.charge_kind",params.get("chargeKind"));
        appendLike(where, args, "hvc.patient_no", params.get("patientNo"));
        appendLike(where, args, "hvc.patient_no", params.get("inpatientNo"));
        appendLike(where, args, "COALESCE(utc.patient_name_masked,hvc.patient_name_masked)", params.get("patientName"));
        appendLike(where, args, "p.product_code", params.get("productCode"));
        appendLike(where, args, "p.product_name", params.get("productName"));
        appendAnyLike(where, args, List.of("p.udi_code", "hvc.udi_code", "utc.udi_code"), params.get("udi"));
        appendAnyLike(where, args, List.of("hvc.unique_code", "utc.unique_code"), params.get("uid"));
        appendLike(where, args, "s.supplier_name", params.get("supplierName"));
        appendLike(where, args, "m.manufacturer_name", params.get("manufacturerName"));
        appendLike(where, args, "p.registration_no", params.get("registrationNo"));
        appendDateFrom(where, args, params.get("dateFrom"));
        appendDateTo(where, args, params.get("dateTo"));

        Object[] countArgs = args.toArray();
        Long total = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                  FROM spd_charge_detail_all hvc
                  JOIN product p ON p.product_code = hvc.product_code
                  LEFT JOIN udi_trace_code utc ON utc.trace_code_id = hvc.trace_code_id
                  LEFT JOIN supplier s ON p.supplier_id = s.supplier_id
                  LEFT JOIN manufacturer m ON p.manufacturer_id = m.manufacturer_id
                """ + where, Long.class, countArgs);

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT hvc.charge_no AS bizNo,hvc.charge_kind AS chargeKind,
                       COALESCE(hvc.external_charge_no, '-') AS externalChargeNo,
                       COALESCE(hvc.source_system, '-') AS sourceSystem,
                       COALESCE(hvc.operation_no, '-') AS operationNo,
                       hvc.dept_name AS deptName,
                       IF(lvb.cost_basis='patient',lvb.cost_dept,hvc.patient_dept) AS patientDept,
                       IF(lvb.cost_basis='ordering',lvb.cost_dept,hvc.ordering_dept) AS orderingDept,
                       IF(lvb.cost_basis='executing',lvb.cost_dept,hvc.executing_dept) AS executingDept,
                       CASE WHEN hvc.charge_kind='low' AND hvc.deduction_warehouse_id IS NOT NULL
                            THEN hvc.dept_name ELSE hvc.actual_dept END AS actualDept,
                       COALESCE(lvb.cost_dept,hvc.cost_dept) AS costDept,
                       (lvb.cost_basis IS NOT NULL AND lvb.cost_dept_id IS NULL AND low_charge.status='charged') AS costPending,
                       (SELECT w.warehouse_name FROM warehouse w WHERE w.warehouse_id=hvc.deduction_warehouse_id) AS deductionWarehouse,
                       hvc.patient_no AS patientNo,
                       COALESCE(COALESCE(utc.patient_name_masked,hvc.patient_name_masked), '-') AS patientName,
                       p.product_code AS productCode,
                       p.product_name AS productName,
                       p.spec_model AS specModel,
                       COALESCE(p.brand, '-') AS brand,
                       p.unit,
                       COALESCE(s.supplier_name, '-') AS supplierName,
                       COALESCE(m.manufacturer_name, '-') AS manufacturerName,
                       p.registration_no AS registrationNo,
                       DATE_FORMAT(p.registration_expire_date, '%Y-%m-%d') AS registrationExpireDate,
                       COALESCE(NULLIF(hvc.udi_code, ''), NULLIF(utc.udi_code, ''), p.udi_code, '-') AS udiCode,
                       COALESCE(NULLIF(hvc.unique_code, ''), utc.unique_code, '-') AS uniqueCode,
                       hvc.quantity AS chargeQuantity,
                       low_charge.unit_price AS recordedUnitPrice,
                       CASE WHEN low_charge.unit_price > 0 THEN 'recorded'
                            WHEN low_charge.unit_price = 0 AND hvc.amount = 0 THEN 'zero'
                            WHEN hvc.quantity = 0 THEN 'unavailable'
                            ELSE 'derived' END AS unitPriceSource,
                       CASE WHEN low_charge.unit_price > 0 THEN low_charge.unit_price
                            WHEN hvc.quantity = 0 THEN 0 ELSE ROUND(hvc.amount / hvc.quantity, 6) END AS unitPrice,
                       hvc.amount AS chargeAmount,
                       hvc.status,
                       (hvc.trace_code_id IS NOT NULL AND hvc.quantity=1 AND hvc.source_system='HIS'
                        AND hvc.status='charged' AND NULLIF(TRIM(hvc.external_charge_no),'') IS NOT NULL) AS testCandidate,
                       DATE_FORMAT(COALESCE(hvc.charge_time, hvc.create_time), '%Y-%m-%d %H:%i') AS chargeTime,
                       DATE_FORMAT(hvc.create_time, '%Y-%m-%d %H:%i') AS createTime
                  FROM spd_charge_detail_all hvc
                  LEFT JOIN his_charge_detail low_charge ON hvc.charge_kind='low' AND low_charge.charge_detail_id=hvc.charge_id
                  LEFT JOIN low_value_his_binding lvb ON lvb.charge_detail_id=low_charge.charge_detail_id
                  JOIN product p ON p.product_code = hvc.product_code
                  LEFT JOIN udi_trace_code utc ON utc.trace_code_id = hvc.trace_code_id
                  LEFT JOIN supplier s ON p.supplier_id = s.supplier_id
                  LEFT JOIN manufacturer m ON p.manufacturer_id = m.manufacturer_id
                """ + where + " ORDER BY COALESCE(hvc.charge_time, hvc.create_time) DESC,hvc.charge_kind,hvc.charge_id DESC LIMIT ? OFFSET ?",
                queryArgs.toArray());

        rows = rows.stream().map(row -> {
            Map<String,Object> result = new java.util.LinkedHashMap<>(row);
            Object candidate = result.remove("testCandidate");
            result.put("refundTestEnabled",refundTestEnabled && (Boolean.TRUE.equals(candidate)
                    || candidate instanceof Number flag && flag.intValue()==1));
            return result;
        }).toList();
        List<Map<String, Object>> summaryRows = jdbcTemplate.queryForList("""
                SELECT COALESCE(SUM(hvc.quantity), 0) AS totalQuantity,
                       COALESCE(SUM(hvc.amount), 0) AS totalAmount
                  FROM spd_charge_detail_all hvc
                  JOIN product p ON p.product_code = hvc.product_code
                  LEFT JOIN udi_trace_code utc ON utc.trace_code_id = hvc.trace_code_id
                  LEFT JOIN supplier s ON p.supplier_id = s.supplier_id
                  LEFT JOIN manufacturer m ON p.manufacturer_id = m.manufacturer_id
                """ + where, countArgs);
        Map<String, Object> summary = summaryRows.isEmpty()
                ? Map.of("totalQuantity", 0, "totalAmount", 0)
                : summaryRows.get(0);
        summary=new java.util.HashMap<>(summary);
        summary.put("lowValueRefundTestEnabled",refundTestEnabled ? 1 : 0);
        return PageResponse.of(rows, total == null ? 0L : total, pageReq, summary);
    }

    private void appendLike(StringBuilder where, List<Object> args, String column, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        where.append(" AND ").append(column).append(" LIKE ?");
        args.add("%" + value.trim() + "%");
    }

    private void appendAnyLike(StringBuilder where, List<Object> args, List<String> columns, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        String like = "%" + value.trim() + "%";
        where.append(" AND (");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                where.append(" OR ");
            }
            where.append(columns.get(i)).append(" LIKE ?");
            args.add(like);
        }
        where.append(")");
    }

    private void appendEquals(StringBuilder where, List<Object> args, String column, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        where.append(" AND ").append(column).append(" = ?");
        args.add(value.trim());
    }

    private void appendDateBoundary(StringBuilder where, List<Object> args, String column, String value, boolean endOfDay) {
        if (value == null || value.isBlank()) {
            return;
        }
        where.append(" AND ").append(column).append(endOfDay ? " <= ?" : " >= ?");
        args.add(value.trim() + (endOfDay ? " 23:59:59" : " 00:00:00"));
    }

    private void appendDateFrom(StringBuilder where, List<Object> args, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        where.append(" AND COALESCE(hvc.charge_time, hvc.create_time) >= ?");
        args.add(value.trim() + " 00:00:00");
    }

    private void appendDateTo(StringBuilder where, List<Object> args, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        where.append(" AND COALESCE(hvc.charge_time, hvc.create_time) <= ?");
        args.add(value.trim() + " 23:59:59");
    }

    private Integer count(String table, String where) {
        Integer value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + where, Integer.class);
        return value == null ? 0 : value;
    }

    private long countLong(String table, String where) {
        Long value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + where, Long.class);
        return value == null ? 0 : value;
    }

    private long countJoinedRows(String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }
}
