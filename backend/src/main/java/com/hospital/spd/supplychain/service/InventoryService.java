package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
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
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.*;

/**
 * Serves inventory balances, batch data, stocktaking, price adjustment, and inventory event queries.
 */
@Service
public class InventoryService {
    private static final Set<String> BALANCE_SORT_FIELDS = Set.of(
            "warehouseName", "deptName", "productCode", "productName", "specModel", "registrationNo",
            "unitPrice", "unit", "qty", "amount", "manufacturerName", "supplierName", "updateTime");

    private static final String QUOTA_STOCK_STATUSES = "('pending_print', 'available', 'signed')";

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final OperatorContextProvider operatorContextProvider;
    private final ApprovalFlowGuard approvalFlowGuard;
    private final DataScopeService dataScopes;

    public InventoryService(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support, OperatorContext::system, new ApprovalFlowGuard(jdbcTemplate));
    }

    public InventoryService(JdbcTemplate jdbcTemplate,
                            SupplyChainSupport support,
                            OperatorContextProvider operatorContextProvider) {
        this(jdbcTemplate, support, operatorContextProvider, new ApprovalFlowGuard(jdbcTemplate, operatorContextProvider));
    }

    @Autowired
    public InventoryService(JdbcTemplate jdbcTemplate,
                            SupplyChainSupport support,
                            OperatorContextProvider operatorContextProvider,
                            ApprovalFlowGuard approvalFlowGuard) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.operatorContextProvider = operatorContextProvider;
        this.approvalFlowGuard = approvalFlowGuard;
        this.dataScopes = new DataScopeService(operatorContextProvider);
    }

    // ===== 公开方法 =====

    @Transactional(readOnly = true)
    public PageResponse<Map<String, Object>> looseStock(Map<String, String> params) {
        List<Object> args = new ArrayList<>();
        StringBuilder filters = new StringBuilder(" AND p.deleted = 0 AND p.is_high_value = 0 AND w.deleted = 0 AND w.status = 1");
        dataScopes.appendScope(filters, args, "w.dept_id", null);
        appendLike(filters, args, "w.warehouse_name", params.get("warehouseName"));
        appendLike(filters, args, "p.product_code", params.get("productCode"));
        appendLike(filters, args, "p.product_name", params.get("productName"));
        appendLike(filters, args, "ib.system_batch_no", params.get("systemBatchNo"));
        return LooseStockQuery.fetch(jdbcTemplate, PageRequest.from(params), filters, args);
    }


    /**
     * 库存汇总数量为无货位余额与中心库在库定数包之和；已签收包已进入科室余额，不重复累加。
     * 金额沿用医院目录采购价。
     */
    public Map<String, Object> balances(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("""
                 WHERE p.deleted = 0
                """);
        dataScopes.appendScope(where, args, "w.dept_id", null);
        appendLike(where, args, "w.warehouse_name", params.get("warehouseName"));
        appendLike(where, args, "p.product_code", params.get("productCode"));
        appendLike(where, args, "p.product_name", params.get("productName"));
        appendLike(where, args, "d.dept_name", params.get("deptName"));
        appendLike(where, args, "m.manufacturer_name", params.get("manufacturerName"));
        appendLike(where, args, "s.supplier_name", params.get("supplierName"));

        String fromClause = """
                   FROM product p
                   JOIN (
                     SELECT warehouse_id, product_id FROM inventory_balance WHERE location_id IS NULL
                     UNION
                     SELECT warehouse_id, product_id FROM quota_package_label
                      WHERE status IN ('pending_print', 'available')
                   ) stock ON stock.product_id = p.product_id
                   LEFT JOIN (
                     SELECT warehouse_id, product_id, SUM(available_qty) AS loose_qty
                            , SUM(locked_qty) AS locked_qty, SUM(isolated_qty) AS isolated_qty, MAX(update_time) AS balance_update_time
                       FROM inventory_balance
                      WHERE location_id IS NULL
                      GROUP BY warehouse_id, product_id
                   ) lo ON lo.product_id = stock.product_id AND lo.warehouse_id = stock.warehouse_id
                   LEFT JOIN (
                     SELECT warehouse_id, product_id, SUM(package_quantity) AS packaged_qty,
                            MAX(update_time) AS package_update_time
                       FROM quota_package_label
                      WHERE status IN ('pending_print', 'available')
                      GROUP BY warehouse_id, product_id
                   ) qp ON qp.warehouse_id = stock.warehouse_id AND qp.product_id = stock.product_id
                   LEFT JOIN (
                     SELECT warehouse_id, product_id, COUNT(DISTINCT batch_id) AS batch_count
                       FROM (
                         SELECT warehouse_id, product_id, batch_id FROM inventory_balance WHERE location_id IS NULL
                         UNION ALL
                         SELECT label.warehouse_id, label.product_id, src.batch_id
                           FROM quota_package_label label
                           JOIN quota_package_label_source src ON src.label_id = label.label_id
                          WHERE label.status IN ('pending_print', 'available')
                       ) stock_batches GROUP BY warehouse_id, product_id
                   ) bc ON bc.warehouse_id = stock.warehouse_id AND bc.product_id = stock.product_id
                   JOIN warehouse w ON w.warehouse_id = stock.warehouse_id
                   LEFT JOIN sys_dept d ON d.dept_id = w.dept_id AND d.deleted = 0
                   LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id AND m.deleted = 0
                   LEFT JOIN supplier s ON s.supplier_id = p.supplier_id AND s.deleted = 0
                """;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) " + fromClause + where, Long.class, args.toArray());

        String sortBy = params.getOrDefault("sortBy", "");
        String orderBy = "w.warehouse_name, p.product_code, w.warehouse_id, p.product_id";
        if (BALANCE_SORT_FIELDS.contains(sortBy)) {
            String direction = "desc".equalsIgnoreCase(params.get("sortDirection")) ? " DESC" : " ASC";
            orderBy = sortBy + direction + ", " + orderBy;
        }

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT w.warehouse_name AS warehouseName,
                       COALESCE(d.dept_name, '-') AS deptName,
                       p.product_code AS productCode, p.product_name AS productName, p.spec_model AS specModel,
                       COALESCE(p.registration_no, '-') AS registrationNo,
                       COALESCE(p.purchase_price, 0) AS unitPrice, p.unit AS unit,
                       ROUND(COALESCE(lo.loose_qty, 0) + COALESCE(qp.packaged_qty, 0), 4) AS qty,
                       ROUND((COALESCE(lo.loose_qty, 0) + COALESCE(qp.packaged_qty, 0)) * COALESCE(p.purchase_price, 0), 2) AS amount,
                       COALESCE(m.manufacturer_name, '-') AS manufacturerName,
                       COALESCE(s.supplier_name, '-') AS supplierName,
                       DATE_FORMAT(GREATEST(
                           COALESCE(lo.balance_update_time, qp.package_update_time),
                           COALESCE(qp.package_update_time, lo.balance_update_time),
                           COALESCE(picks.picked_time, lo.balance_update_time, qp.package_update_time)
                       ), '%Y-%m-%d %H:%i:%s') AS updateTime
                """ + fromClause + """
                   LEFT JOIN (
                     SELECT dr.source_warehouse_id AS warehouse_id, binding.product_id,
                            MAX(binding.create_time) AS picked_time
                       FROM spd_delivery_package_binding binding
                       JOIN department_requisition dr ON dr.requisition_id = binding.requisition_id AND binding.returned=0 AND binding.recalled=0
                      GROUP BY dr.source_warehouse_id, binding.product_id
                   ) picks ON picks.warehouse_id = stock.warehouse_id AND picks.product_id = stock.product_id
                """ + where + " ORDER BY " + orderBy + " LIMIT ? OFFSET ?",
                queryArgs.toArray());

        String summarySql = """
                SELECT COALESCE(SUM(bc.batch_count), 0) AS batchCount,
                       COALESCE(SUM(COALESCE(lo.loose_qty, 0) + COALESCE(qp.packaged_qty, 0)), 0) AS availableQty,
                       COALESCE(SUM(lo.locked_qty), 0) AS lockedQty,
                       COALESCE(SUM(lo.isolated_qty), 0) AS isolatedQty
                """ + fromClause + where;
        Map<String, Object> summary = args.isEmpty() ? jdbcTemplate.queryForMap(summarySql)
                : jdbcTemplate.queryForMap(summarySql, args.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq, summary);
    }

    /**
     * 定数包库存按库房与模板汇总待打印、可用和已签收包；同商品散货数量扣除余额中已包含的签收包。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> quotaPackageStock(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE qpl.status IN ").append(QUOTA_STOCK_STATUSES);
        dataScopes.appendScope(where, args, "w.dept_id", null);
        appendLike(where, args, "w.warehouse_name", params.get("warehouseName"));
        appendLike(where, args, "d.dept_name", params.get("deptName"));
        appendLike(where, args, "qpt.template_code", params.get("packageCode"));
        appendLike(where, args, "qpt.template_name", params.get("packageName"));
        appendLike(where, args, "p.product_code", params.get("productCode"));
        appendLike(where, args, "p.product_name", params.get("productName"));

        // Signed packages are already represented in department balances, across all templates.
        String looseQuantity = "CASE WHEN qpl.template_id = (SELECT MIN(owned.template_id) FROM quota_package_label owned "
                + "WHERE owned.warehouse_id = qpl.warehouse_id AND owned.product_id = qpl.product_id "
                + "AND owned.status IN " + QUOTA_STOCK_STATUSES + ") "
                + "THEN GREATEST(COALESCE(lo.loose_qty, 0) - COALESCE(qpl.signed_qty, 0), 0) ELSE 0 END";
        String groupedSql = """
                SELECT qpl.warehouse_id AS warehouseId, qpl.template_id AS templateId, p.product_id AS productId,
                       w.warehouse_name AS warehouseName, COALESCE(d.dept_name, '-') AS deptName,
                       qpt.template_code AS packageCode, qpt.template_name AS packageName,
                       qpt.version_no AS templateVersion, p.product_code AS productCode, p.product_name AS productName,
                       p.spec_model AS specModel, COALESCE(p.registration_no, '-') AS registrationNo,
                       COALESCE(p.purchase_price, 0) AS unitPrice, p.unit AS unit,
                       COUNT(qpl.label_id) AS packageCount,
                       COALESCE(SUM(qpl.package_quantity), 0) AS packageQty,
                       %s AS looseQty,
                       ROUND((COALESCE(SUM(qpl.package_quantity), 0) + %s)
                             * COALESCE(p.purchase_price, 0), 2) AS amount,
                       COALESCE(m.manufacturer_name, '-') AS manufacturerName,
                       COALESCE(s.supplier_name, '-') AS supplierName
                  FROM (
                    SELECT labels.*,
                           SUM(CASE WHEN labels.status = 'signed' THEN labels.package_quantity ELSE 0 END)
                             OVER (PARTITION BY labels.warehouse_id, labels.product_id) AS signed_qty
                      FROM quota_package_label labels
                     WHERE labels.status IN %s
                  ) qpl
                  JOIN quota_package_template qpt ON qpt.template_id = qpl.template_id
                  JOIN product p ON p.product_id = qpl.product_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id AND m.deleted = 0
                  LEFT JOIN supplier s ON s.supplier_id = p.supplier_id AND s.deleted = 0
                  JOIN warehouse w ON w.warehouse_id = qpl.warehouse_id
                  LEFT JOIN sys_dept d ON d.dept_id = w.dept_id AND d.deleted = 0
                  LEFT JOIN (
                    SELECT warehouse_id, product_id, SUM(available_qty) AS loose_qty
                      FROM inventory_balance
                     WHERE location_id IS NULL
                     GROUP BY warehouse_id, product_id
                  ) lo ON lo.warehouse_id = qpl.warehouse_id AND lo.product_id = qpl.product_id
                """.formatted(looseQuantity, looseQuantity, QUOTA_STOCK_STATUSES) + where + """
                 GROUP BY qpl.warehouse_id, qpl.template_id, d.dept_name, w.warehouse_name,
                          qpt.template_code, qpt.template_name, qpt.version_no, p.product_id,
                          p.product_code, p.product_name, p.spec_model,
                          p.registration_no, p.purchase_price, p.unit, m.manufacturer_name,
                          s.supplier_name, lo.loose_qty, qpl.signed_qty
                """;
        // Count the same grouped rows; COUNT(DISTINCT ...) drops groups containing NULL departments.
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM (" + groupedSql + ") package_stock", Long.class, args.toArray());
        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(groupedSql
                + " ORDER BY w.warehouse_name, qpt.template_code, qpl.warehouse_id, qpl.template_id, p.product_id LIMIT ? OFFSET ?",
                queryArgs.toArray());
        return PageResponse.of(withQuotaPackageUniqueCodes(rows), total == null ? 0 : total, pageReq);
    }

    /** Loads complete trace codes for the displayed groups without changing stock counts. */
    private List<Map<String, Object>> withQuotaPackageUniqueCodes(List<Map<String, Object>> rows) {
        if (rows.isEmpty()) return rows;
        var groups = new LinkedHashMap<QuotaStockGroup, List<String>>();
        for (var row : rows) groups.put(QuotaStockGroup.from(row), new ArrayList<>());
        String placeholders = String.join(", ", Collections.nCopies(groups.size(), "(?, ?, ?)"));
        List<Long> args = groups.keySet().stream()
                .flatMap(group -> java.util.stream.Stream.of(group.warehouseId(), group.templateId(), group.productId()))
                .toList();
        // Resolve trace IDs only for the warehouse, template and product groups on this page.
        var codes = jdbcTemplate.queryForList("""
                SELECT label.warehouse_id AS warehouseId, label.template_id AS templateId, label.product_id AS productId,
                       trace.unique_code AS uniqueCode
                  FROM quota_package_label label
                  JOIN udi_trace_code trace ON trace.trace_code_id = label.trace_code_id
                    AND trace.trace_scope = 'low_value_quota_pack'
                 WHERE label.status IN %s
                   AND trace.unique_code IS NOT NULL AND trace.unique_code <> ''
                   AND (label.warehouse_id, label.template_id, label.product_id) IN (
                """.formatted(QUOTA_STOCK_STATUSES) + placeholders + ") ORDER BY trace.unique_code, label.label_id", args.toArray());
        for (var code : codes) groups.get(QuotaStockGroup.from(code)).add((String) code.get("uniqueCode"));
        return rows.stream().map(row -> {
            Map<String, Object> result = new LinkedHashMap<>(row);
            result.put("packageUniqueCodes", groups.get(QuotaStockGroup.from(row)));
            return result;
        }).toList();
    }

    private record QuotaStockGroup(long warehouseId, long templateId, long productId) {
        static QuotaStockGroup from(Map<String, Object> row) {
            return new QuotaStockGroup(((Number) row.get("warehouseId")).longValue(),
                    ((Number) row.get("templateId")).longValue(), ((Number) row.get("productId")).longValue());
        }
    }

    /**
     * 唯一码库存查询：在库唯一码（UDI 追溯单元）关联批次与余额。
     */
    public Map<String, Object> uniqueCodeStock(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("""
                 WHERE bal.available_qty > 0 AND bal.location_id IS NULL
                   AND utc.trace_scope = 'high_value'
                   AND utc.current_status IN ('in_stock', 'requisitioned', 'signed', 'patient_bound')
                   AND ibtc.lifecycle_status IN ('in_stock', 'requisitioned', 'signed', 'patient_bound')
                """);
        dataScopes.appendScope(where, args, "w.dept_id", null);
        appendLike(where, args, "d.dept_name", params.get("deptName"));
        appendLike(where, args, "w.warehouse_name", params.get("warehouseName"));
        appendLike(where, args, "p.product_code", params.get("productCode"));
        appendLike(where, args, "p.product_name", params.get("productName"));
        appendLike(where, args, "ib.system_batch_no", params.get("batchNo"));
        appendLike(where, args, "utc.unique_code", params.get("uniqueCode"));
        appendLike(where, args, "COALESCE(utc.udi_code, roi.udi_code)", params.get("udiCode"));

        String fromClause = """
                  FROM inventory_batch_trace_code ibtc
                  JOIN udi_trace_code utc ON utc.trace_code_id = ibtc.trace_code_id
                  JOIN inventory_batch ib ON ib.batch_id = ibtc.batch_id
                  LEFT JOIN receiving_order_item roi ON roi.item_id = ib.receiving_item_id
                  JOIN inventory_balance bal ON bal.batch_id = ib.batch_id
                   AND bal.product_id = ib.product_id AND bal.warehouse_id = ibtc.current_warehouse_id
                   AND bal.location_id IS NULL
                  JOIN warehouse w ON w.warehouse_id = bal.warehouse_id
                  LEFT JOIN sys_dept d ON d.dept_id = w.dept_id AND d.deleted = 0
                  JOIN product p ON p.product_id = ib.product_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id AND m.deleted = 0
                  LEFT JOIN supplier s ON s.supplier_id = p.supplier_id AND s.deleted = 0
                """;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) " + fromClause + where, Long.class, args.toArray());

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT COALESCE(d.dept_name, '-') AS deptName, w.warehouse_name AS warehouseName,
                       p.product_code AS productCode, p.product_name AS productName,
                       p.spec_model AS specModel, COALESCE(p.registration_no, '-') AS registrationNo,
                       ib.system_batch_no AS batchNo, COALESCE(ib.production_batch_no, '-') AS productionBatchNo,
                       ib.batch_unit_price AS unitPrice, p.unit AS unit,
                       1 AS qty,
                       ROUND(COALESCE(ib.batch_unit_price, 0), 2) AS amount,
                       COALESCE(m.manufacturer_name, '-') AS manufacturerName,
                       COALESCE(s.supplier_name, '-') AS supplierName,
                       COALESCE(utc.unique_code, '-') AS uniqueCode,
                       COALESCE(utc.udi_code, roi.udi_code, '-') AS udiCode
                  FROM inventory_batch_trace_code ibtc
                  JOIN udi_trace_code utc ON utc.trace_code_id = ibtc.trace_code_id
                  JOIN inventory_batch ib ON ib.batch_id = ibtc.batch_id
                  LEFT JOIN receiving_order_item roi ON roi.item_id = ib.receiving_item_id
                  JOIN inventory_balance bal ON bal.batch_id = ib.batch_id
                   AND bal.product_id = ib.product_id AND bal.warehouse_id = ibtc.current_warehouse_id
                   AND bal.location_id IS NULL
                  JOIN warehouse w ON w.warehouse_id = bal.warehouse_id
                  LEFT JOIN sys_dept d ON d.dept_id = w.dept_id AND d.deleted = 0
                  JOIN product p ON p.product_id = ib.product_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id AND m.deleted = 0
                  LEFT JOIN supplier s ON s.supplier_id = p.supplier_id AND s.deleted = 0
                """ + where + " ORDER BY d.dept_name, w.warehouse_name, utc.unique_code LIMIT ? OFFSET ?",
                queryArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    public Map<String, Object> batches(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("""
                 WHERE 1 = 1
                """);
        dataScopes.appendScope(where, args, "w.dept_id", null);
        appendLike(where, args, "ib.system_batch_no", params.get("systemBatchNo"));
        appendLike(where, args, "p.product_name", params.get("productName"));

        String fromClause = """
                  FROM inventory_batch ib
                  JOIN product p ON p.product_id = ib.product_id
                  LEFT JOIN inventory_balance bal ON bal.batch_id = ib.batch_id
                  LEFT JOIN warehouse w ON w.warehouse_id = bal.warehouse_id
                """;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT ib.batch_id) " + fromClause + where,
                Long.class, args.toArray());

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT ib.batch_id AS batchId, ib.system_batch_no AS systemBatchNo,
                       p.product_code AS productCode, p.product_name AS productName,
                       ib.production_batch_no AS productionBatchNo,
                       DATE_FORMAT(ib.expire_date, '%Y-%m-%d') AS expireDate,
                       ib.batch_unit_price AS batchUnitPrice,
                       COALESCE(SUM(bal.available_qty), 0) AS availableQty,
                       ib.ownership_type AS ownershipType, ib.settlement_mode AS settlementMode
                  FROM inventory_batch ib
                  JOIN product p ON p.product_id = ib.product_id
                  LEFT JOIN inventory_balance bal ON bal.batch_id = ib.batch_id
                  LEFT JOIN warehouse w ON w.warehouse_id = bal.warehouse_id
                """ + where + " GROUP BY ib.batch_id ORDER BY ib.create_time DESC LIMIT ? OFFSET ?",
                queryArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> createStocktaking(StocktakingRequest request) {
        Map<String, Object> row = findBalance(request.warehouseName(), request.systemBatchNo());
        requireStocktakingScope(((Number) row.get("warehouseId")).longValue(), null);
        requireNoReservations(((Number) row.get("warehouseId")).longValue(), ((Number) row.get("productId")).longValue());
        BigDecimal systemQty = (BigDecimal) row.get("availableQty");
        BigDecimal actualQty = com.hospital.spd.common.QuantityRules.nonNegative(request.actualQty() == null ? BigDecimal.ZERO : request.actualQty(), "实盘数量");
        BigDecimal diffQty = actualQty.subtract(systemQty);
        String stocktakingNo = support.nextNo(INVENTORY_STOCKTAKING);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO inventory_stocktaking (stocktaking_no, warehouse_id, stocktaking_type, status, reason)
                    VALUES (?, ?, '动态盘', 'draft', ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, stocktakingNo);
            ps.setLong(2, ((Number) row.get("warehouseId")).longValue());
            ps.setString(3, nullIfBlank(request.reason()));
            return ps;
        }, keyHolder);
        Long stocktakingId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        jdbcTemplate.update("""
                INSERT INTO inventory_stocktaking_item (
                  stocktaking_id, balance_id, product_id, batch_id, system_qty, actual_qty, diff_qty, diff_reason
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, stocktakingId, row.get("balanceId"), row.get("productId"), row.get("batchId"), systemQty,
                actualQty, diffQty, nullIfBlank(request.reason()));
        captureStocktakingSnapshot(stocktakingId);
        writeAudit("create_stocktaking", stocktakingId, stocktakingNo, "create stocktaking");
        return Map.of("stocktakingNo", stocktakingNo, "diffQty", diffQty);
    }

    /**
     * 新增盘点表：按所选商品范围（高值耗材/可收费耗材/不可收费耗材/定数包）生成该库房散货商品的
     * 盘点明细，库存数量 = 无货位可用余额合计；盘点数量由盘点人录入，差异数量 = 库存数量 - 盘点数量。
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> createStocktakingSheet(StocktakingSheetRequest request) {
        List<Map<String, Object>> balances = loadStocktakingSheetBalances(request);
        Long warehouseId = findStocktakingWarehouseId(request);
        if (balances.isEmpty()) throw new IllegalArgumentException("所选范围没有可盘点的库房目录商品");
        for (Map<String, Object> balance : balances) {
            requireNoReservations(warehouseId, ((Number) balance.get("productId")).longValue());
        }
        String stocktakingNo = support.nextNo(INVENTORY_STOCKTAKING);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO inventory_stocktaking (stocktaking_no, warehouse_id, dept_name, stocktaking_type, status, reason)
                    VALUES (?, ?, ?, '范围盘点', 'draft', NULL)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, stocktakingNo);
            ps.setLong(2, warehouseId);
            ps.setString(3, nullIfBlank(request.deptName()));
            return ps;
        }, keyHolder);
        Long stocktakingId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        for (Map<String, Object> balance : balances) {
            jdbcTemplate.update("""
                    INSERT INTO inventory_stocktaking_item (
                      stocktaking_id, balance_id, product_id, batch_id, system_qty, actual_qty, diff_qty, diff_reason
                    ) VALUES (?, NULL, ?, NULL, ?, NULL, NULL, NULL)
                    """, stocktakingId, ((Number) balance.get("productId")).longValue(),
                    (BigDecimal) balance.get("systemQty"));
        }
        captureStocktakingSnapshot(stocktakingId);
        writeAudit("create_stocktaking_sheet", stocktakingId, stocktakingNo,
                "create scope stocktaking sheet with scopes " + request.scopes());
        return Map.of("stocktakingNo", stocktakingNo, "rowCount", balances.size());
    }

    /** 选择盘点范围时预览当前库房库存，不创建盘点单。 */
    public Map<String, Object> previewStocktakingSheet(StocktakingSheetRequest request) {
        return Map.of("rows", loadStocktakingSheetBalances(request));
    }

    private List<Map<String, Object>> loadStocktakingSheetBalances(StocktakingSheetRequest request) {
        if (request == null || request.scopes() == null || request.scopes().isEmpty()) {
            throw new IllegalArgumentException("请至少选择一个盘点商品范围");
        }
        Long warehouseId = findStocktakingWarehouseId(request);
        StringBuilder scopeWhere = new StringBuilder();
        List<Object> scopeArgs = new ArrayList<>();
        for (String scope : request.scopes()) {
            String condition = switch (scope.trim()) {
                case "highValue" -> "p.is_high_value = 1";
                case "chargeable" -> "p.is_chargeable = 1";
                case "nonChargeable" -> "p.is_chargeable = 0";
                case "quotaPackage" -> "p.is_quota_managed = 1";
                default -> null;
            };
            if (condition != null) {
                if (scopeWhere.length() > 0) {
                    scopeWhere.append(" OR ");
                }
                scopeWhere.append("(").append(condition).append(")");
            }
        }
        if (scopeWhere.length() == 0) {
            throw new IllegalArgumentException("盘点商品范围不正确");
        }
        return jdbcTemplate.queryForList("""
                SELECT p.product_id AS productId, p.product_code AS productCode, p.product_name AS productName,
                       p.spec_model AS specModel, COALESCE(m.manufacturer_name, '-') AS manufacturerName,
                       p.unit, COALESCE(SUM(bal.available_qty), 0) AS systemQty
                  FROM product p
                  LEFT JOIN inventory_balance bal ON bal.product_id = p.product_id
                    AND bal.warehouse_id = ? AND bal.location_id IS NULL
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                 WHERE p.deleted = 0 AND p.status = 1
                   AND (bal.balance_id IS NOT NULL
                     OR EXISTS(SELECT 1 FROM warehouse_product_binding binding
                       WHERE binding.product_id = p.product_id AND binding.warehouse_id = ? AND binding.deleted = 0 AND binding.status = 1)
                     OR EXISTS(SELECT 1 FROM department_warehouse_catalog catalog
                       WHERE catalog.product_id = p.product_id AND catalog.warehouse_id = ? AND catalog.deleted = 0 AND catalog.status = 1))
                   AND (
                """ + scopeWhere + " ) GROUP BY p.product_id, p.product_code, p.product_name, p.spec_model, m.manufacturer_name, p.unit ORDER BY p.product_code",
                new Object[] {warehouseId, warehouseId, warehouseId});
    }

    private Long findStocktakingWarehouseId(StocktakingSheetRequest request) {
        if (request == null || request.warehouseName() == null || request.warehouseName().isBlank()) {
            throw new IllegalArgumentException("请选择盘点库房");
        }
        Long warehouseId = jdbcTemplate.queryForObject("""
                SELECT warehouse_id FROM warehouse
                 WHERE warehouse_name = ? AND deleted = 0 AND status = 1 LIMIT 1
                """, Long.class, request.warehouseName().trim());
        requireStocktakingScope(warehouseId, null);
        return warehouseId;
    }

    private void requireStocktakingScope(Long warehouseId, String documentNo) {
        if (operatorContextProvider.current().canViewAllData()) return;
        StringBuilder where = new StringBuilder(" WHERE w.deleted = 0");
        List<Object> args = new ArrayList<>();
        if (documentNo != null) {
            where.append(" AND EXISTS (SELECT 1 FROM inventory_stocktaking st WHERE st.warehouse_id = w.warehouse_id AND st.stocktaking_no = ?)");
            args.add(documentNo.trim());
        } else {
            where.append(" AND w.warehouse_id = ?");
            args.add(warehouseId);
        }
        dataScopes.appendScope(where, args, "w.dept_id", null);
        if (jdbcTemplate.queryForList("SELECT w.warehouse_id FROM warehouse w" + where + " FOR SHARE",
                Long.class, args.toArray()).size() != 1) {
            throw new org.springframework.security.access.AccessDeniedException("无权操作该库房的盘点数据");
        }
    }

    /** 盘点表明细：商品、库存数量、盘点数量；差异数量由实盘数量减账面数量计算得出。 */
    public Map<String, Object> stocktakingItems(String stocktakingNo) {
        requireStocktakingScope(null, stocktakingNo);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT si.item_id AS itemId, p.product_code AS productCode, p.product_name AS productName,
                       p.spec_model AS specModel, COALESCE(m.manufacturer_name, '-') AS manufacturerName,
                       p.unit, si.system_qty AS systemQty, si.actual_qty AS actualQty,
                       si.diff_qty AS diffQty
                  FROM inventory_stocktaking st
                  JOIN inventory_stocktaking_item si ON si.stocktaking_id = st.stocktaking_id
                  JOIN product p ON p.product_id = si.product_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                 WHERE st.stocktaking_no = ?
                 ORDER BY si.item_id
                """, stocktakingNo.trim());
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("盘点表不存在或没有明细");
        }
        return Map.of("rows", rows);
    }

    /** 保存盘点数量：写入实盘数量并计算差异（差异 = 实盘 - 库存，正数盘盈负数盘亏）。 */
    @Transactional
    public Map<String, Object> updateStocktakingItems(String stocktakingNo, StocktakingItemsUpdateRequest request) {
        requireStocktakingScope(null, stocktakingNo);
        Map<String, Object> doc = jdbcTemplate.queryForMap("""
                SELECT stocktaking_id AS stocktakingId, status
                  FROM inventory_stocktaking
                 WHERE stocktaking_no = ?
                 FOR UPDATE
                """, stocktakingNo.trim());
        approvalFlowGuard.requireNotStarted("stocktaking-management", "stocktaking-approval", stocktakingNo);
        if (!"draft".equals(String.valueOf(doc.get("status")))) {
            throw new IllegalArgumentException("盘点表已复核，不能再保存盘点数量");
        }
        if (request.items() == null || request.items().isEmpty()) {
            throw new IllegalArgumentException("请至少填写一条盘点数量");
        }
        int updated = 0;
        for (StocktakingItemsUpdateRequest.Item item : request.items()) {
            if (item == null || item.itemId() == null) {
                continue;
            }
            BigDecimal actualQty = com.hospital.spd.common.QuantityRules.nonNegative(item.actualQty() == null ? BigDecimal.ZERO : item.actualQty(), "实盘数量");
            int changed = jdbcTemplate.update("""
                    UPDATE inventory_stocktaking_item si
                    JOIN inventory_stocktaking st ON st.stocktaking_id = si.stocktaking_id
                       SET si.actual_qty = ?, si.diff_qty = ? - si.system_qty
                     WHERE st.stocktaking_no = ? AND si.item_id = ? AND st.status = 'draft'
                    """, actualQty, actualQty, stocktakingNo.trim(), item.itemId());
            updated += changed;
        }
        return Map.of("stocktakingNo", stocktakingNo, "updatedRows", updated);
    }

    private void captureStocktakingSnapshot(Long id) {
        // Plain reads share the explicitly repeatable-read snapshot used for system_qty.
        // An UPDATE/subquery here would instead read newer events and validate stale quantities.
        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT item.item_id AS itemId, item.product_id AS productId, doc.warehouse_id AS warehouseId
                  FROM inventory_stocktaking_item item
                  JOIN inventory_stocktaking doc ON doc.stocktaking_id = item.stocktaking_id
                 WHERE item.stocktaking_id = ?
                """, id);
        for (Map<String, Object> item : items) {
            Long anchor = jdbcTemplate.queryForObject("SELECT COALESCE(MAX(event_id), 0) FROM inventory_event WHERE warehouse_id = ? AND product_id = ?",
                    Long.class, item.get("warehouseId"), item.get("productId"));
            jdbcTemplate.update("UPDATE inventory_stocktaking_item SET snapshot_event_id = ? WHERE item_id = ?", anchor == null ? 0L : anchor, item.get("itemId"));
        }
    }

    private void requireStocktakingSnapshot(Map<String, Object> item, long warehouseId) {
        Long productId = ((Number) item.get("productId")).longValue();
        jdbcTemplate.queryForList("SELECT balance_id FROM inventory_balance WHERE warehouse_id = ? AND product_id = ? ORDER BY balance_id FOR UPDATE", warehouseId, productId);
        List<Long> events = jdbcTemplate.queryForList("SELECT event_id FROM inventory_event WHERE warehouse_id = ? AND product_id = ? ORDER BY event_id DESC LIMIT 1 FOR SHARE", Long.class, warehouseId, productId);
        long current = events.isEmpty() ? 0 : events.get(0);
        if (!(item.get("snapshotEventId") instanceof Number snapshot) || snapshot.longValue() != current) {
            throw new IllegalArgumentException("盘点快照后库存已发生变化或历史快照缺失，请重新盘点");
        }
        requireNoReservations(warehouseId, productId);
        BigDecimal diff = (BigDecimal) item.get("diffQty");
        if (diff == null || diff.signum() == 0) return;
        Long protectedStock = jdbcTemplate.queryForObject("""
                SELECT (
                  EXISTS(SELECT 1 FROM product WHERE product_id = ? AND is_high_value = 1 FOR SHARE)
                  OR EXISTS(SELECT 1 FROM quota_package_label WHERE warehouse_id = ? AND product_id = ?
                       AND status IN ('pending_print','available','delivered','signed') FOR SHARE)
                  OR EXISTS(SELECT 1 FROM inventory_batch_trace_code trace JOIN inventory_batch batch ON batch.batch_id = trace.batch_id
                       WHERE trace.current_warehouse_id = ? AND batch.product_id = ?
                         AND trace.lifecycle_status NOT IN ('consumed','settled','void','cancelled') FOR SHARE)
                )
                """, Long.class, productId, warehouseId, productId, warehouseId, productId);
        if (protectedStock != null && protectedStock != 0) throw new IllegalArgumentException("高值唯一码或完整定数包库存不能直接按散货盘盈盘亏，请使用追溯身份核对流程");
    }

    private void requireNoReservations(long warehouseId, long productId) {
        List<Long> reserved = jdbcTemplate.queryForList("""
                SELECT balance_id FROM inventory_balance
                 WHERE warehouse_id = ? AND product_id = ? AND locked_qty > 0 FOR UPDATE
                """, Long.class, warehouseId, productId);
        if (!reserved.isEmpty()) throw new IllegalArgumentException("商品存在打包预占库存，请先取消或完成预占后重新盘点");
    }

    private static Object[] prepend(Object first, List<Object> rest) {
        List<Object> args = new ArrayList<>();
        args.add(first);
        args.addAll(rest);
        return args.toArray();
    }

    @Transactional
    public Map<String, Object> approveStocktaking(String stocktakingNo) {
        requireStocktakingScope(null, stocktakingNo);
        OperatorContext operator = operatorContextProvider.current();
        Map<String, Object> doc = jdbcTemplate.queryForMap("""
                SELECT stocktaking_id AS stocktakingId, warehouse_id AS warehouseId, status,
                       (SELECT w.dept_id FROM warehouse w WHERE w.warehouse_id = inventory_stocktaking.warehouse_id) AS deptId
                  FROM inventory_stocktaking
                 WHERE stocktaking_no = ?
                 FOR UPDATE
                """, stocktakingNo);
        if (!"draft".equals(String.valueOf(doc.get("status")))) {
            throw new IllegalArgumentException("stocktaking document has already been processed");
        }
        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT item_id AS itemId, balance_id AS balanceId, product_id AS productId,
                       batch_id AS batchId, diff_qty AS diffQty, actual_qty AS actualQty, snapshot_event_id AS snapshotEventId
                  FROM inventory_stocktaking_item
                 WHERE stocktaking_id = ?
                """, doc.get("stocktakingId"));
        if (items.isEmpty() || items.stream().anyMatch(item ->
                !(item.get("actualQty") instanceof BigDecimal actualQty) || actualQty.signum() < 0
                        || item.get("diffQty") == null)) {
            throw new IllegalArgumentException("请先填写全部明细的合法实盘数量，再复核盘点单");
        }
        List<Long> productIds = items.stream().map(item -> ((Number) item.get("productId")).longValue()).distinct().sorted().toList();
        new QuotaPackagePricingService(jdbcTemplate).lockProducts(productIds);
        for (Map<String, Object> item : items) {
            requireStocktakingSnapshot(item, ((Number) doc.get("warehouseId")).longValue());
        }
        if (!approvalFlowGuard.recordDecision("stocktaking-management", "stocktaking-approval", stocktakingNo,
                doc.get("deptId") instanceof Number department ? department.longValue() : null, null, true))
            return Map.of("stocktakingNo", stocktakingNo, "status", "draft", "approvalRecorded", true);
        for (Map<String, Object> item : items) {
            BigDecimal diffQty = (BigDecimal) item.get("diffQty");
            if (diffQty == null || diffQty.compareTo(BigDecimal.ZERO) == 0) {
                continue;
            }
            Long productId = ((Number) item.get("productId")).longValue();
            if (item.get("balanceId") == null) {
                // 范围盘点按商品汇总，盘盈必须唯一确定本库房来源批次
                if (diffQty.compareTo(BigDecimal.ZERO) < 0) {
                    support.consumeAvailableFifo(((Number) doc.get("warehouseId")).longValue(), productId,
                            diffQty.negate(), "stocktaking_loss", "inventory_stocktaking",
                            ((Number) doc.get("stocktakingId")).longValue(),
                            "stocktaking approval generated inventory adjustment");
                } else {
                    List<Long> batches = jdbcTemplate.queryForList("""
                            SELECT batch_id FROM inventory_balance WHERE warehouse_id = ? AND product_id = ?
                            UNION
                            SELECT batch_id FROM inventory_event WHERE warehouse_id = ? AND product_id = ?
                            """, Long.class, doc.get("warehouseId"), productId, doc.get("warehouseId"), productId);
                    if (batches.size() != 1) throw new IllegalArgumentException("盘盈无法唯一确定本库房来源批次，请按批次盘点或先登记合法收货来源");
                    Long batchId = batches.get(0);
                    support.receiveAvailable(((Number) doc.get("warehouseId")).longValue(), productId, batchId,
                            diffQty, "stocktaking_profit", "inventory_stocktaking",
                            ((Number) doc.get("stocktakingId")).longValue(),
                            "stocktaking approval generated inventory adjustment");
                }
                continue;
            }
            support.adjustAvailable(((Number) item.get("balanceId")).longValue(),
                    ((Number) doc.get("warehouseId")).longValue(),
                    productId,
                    ((Number) item.get("batchId")).longValue(),
                    diffQty,
                    diffQty.compareTo(BigDecimal.ZERO) >= 0 ? "stocktaking_profit" : "stocktaking_loss",
                    "inventory_stocktaking", ((Number) doc.get("stocktakingId")).longValue(),
                    "stocktaking approval generated inventory adjustment");
        }
        int updated = jdbcTemplate.update("UPDATE inventory_stocktaking SET status = 'approved', approve_time = NOW(), approve_by = ? WHERE stocktaking_no = ? AND status = 'draft'",
                operator.userId(), stocktakingNo);
        requireSingleStateChange(updated, "stocktaking document has already been processed");
        writeAudit("approve_stocktaking", ((Number) doc.get("stocktakingId")).longValue(), stocktakingNo, "盘点复核通过");
        return Map.of("stocktakingNo", stocktakingNo, "status", "approved");
    }

    public Map<String, Object> stocktakingList(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        String fromClause = """
                  FROM inventory_stocktaking st
                  JOIN warehouse w ON w.warehouse_id = st.warehouse_id
                  LEFT JOIN inventory_stocktaking_item si ON si.stocktaking_id = st.stocktaking_id
                """;
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        dataScopes.appendScope(where, args, "w.dept_id", null);
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT st.stocktaking_id) " + fromClause + where,
                Long.class, args.toArray());
        args.add(pageReq.size());
        args.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT st.stocktaking_no AS stocktakingNo, w.warehouse_name AS warehouseName,
                       st.dept_name AS deptName,
                       st.stocktaking_type AS stocktakingType, st.status, st.reason,
                       DATE_FORMAT(st.create_time, '%Y-%m-%d %H:%i') AS createTime,
                       COALESCE(SUM(si.diff_qty), 0) AS diffQty
                """ + fromClause + where + """
                 GROUP BY st.stocktaking_id
                 ORDER BY st.create_time DESC
                 LIMIT ? OFFSET ?
                """, args.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    // ===== 私有辅助方法 =====

    private Map<String, Object> findBalance(String warehouseName, String systemBatchNo) {
        return jdbcTemplate.queryForMap("""
                SELECT bal.balance_id AS balanceId, bal.warehouse_id AS warehouseId,
                       bal.product_id AS productId, bal.batch_id AS batchId,
                       bal.available_qty AS availableQty
                  FROM inventory_balance bal
                  JOIN warehouse w ON w.warehouse_id = bal.warehouse_id
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id
                 WHERE w.warehouse_name = ? AND ib.system_batch_no = ?
                 ORDER BY bal.balance_id DESC
                 LIMIT 1
                """, warehouseName, systemBatchNo);
    }

    private void writeAudit(String operationType, Long bizId, String bizNo, String remark) {
        support.writeAudit("inventory", operationType, bizId, bizNo, remark);
    }

    private static void requireSingleStateChange(int updated, String message) {
        if (updated != 1) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void appendLike(StringBuilder sql, List<Object> args, String column, String value) {
        if (value != null && !value.isBlank()) {
            sql.append(" AND ").append(column).append(" LIKE ?");
            args.add("%" + value.trim() + "%");
        }
    }

}
