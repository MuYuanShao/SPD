package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.supplychain.QuotaTemplateRequest;
import com.hospital.spd.supplychain.SupplyChainSupport;
import static com.hospital.spd.common.SqlHelper.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Maintains quota package templates and validates whether catalog items can be packaged for departments.
 */
@Service
public class QuotaTemplateService {

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final QuotaPermissionGuard permissionGuard;
    private final DepartmentRequisitionAccessService requisitionAccess;

    public QuotaTemplateService(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support, new QuotaPermissionGuard(jdbcTemplate, OperatorContext::system),
                new DepartmentRequisitionAccessService(jdbcTemplate, OperatorContext::system,
                        new DataScopeService(OperatorContext::system)));
    }

    public QuotaTemplateService(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                                QuotaPermissionGuard permissionGuard) {
        this(jdbcTemplate, support, permissionGuard,
                new DepartmentRequisitionAccessService(jdbcTemplate, OperatorContext::system,
                        new DataScopeService(OperatorContext::system)));
    }

    @Autowired
    public QuotaTemplateService(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                                QuotaPermissionGuard permissionGuard,
                                DepartmentRequisitionAccessService requisitionAccess) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.permissionGuard = permissionGuard;
        this.requisitionAccess = requisitionAccess;
    }

    public Map<String, Object> templates(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE qpt.deleted = 0 AND qpti.deleted = 0");
        if (!isBlank(params.get("historyCode"))) {
            where.append(" AND qpt.template_code = ?");
            args.add(params.get("historyCode").trim());
        } else {
            where.append(" AND qpt.is_current = 1");
        }
        appendLike(where, args, "qpt.template_code", params.get("templateCode"));
        appendLike(where, args, "p.product_name", params.get("templateName"));
        appendLike(where, args, "p.product_code", params.get("productCode"));
        appendLike(where, args, "p.product_name", params.get("productName"));

        String fromClause = """
                  FROM quota_package_template qpt
                  JOIN (
                    SELECT template_id, MAX(item_id) AS item_id
                      FROM quota_package_template_item
                     WHERE deleted = 0
                     GROUP BY template_id
                  ) current_item ON current_item.template_id = qpt.template_id
                  JOIN quota_package_template_item qpti ON qpti.item_id = current_item.item_id
                  JOIN product p ON p.product_id = qpti.product_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                  LEFT JOIN supplier s ON s.supplier_id = p.supplier_id
                """;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) " + fromClause + where, Long.class, args.toArray());

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT qpt.template_id AS templateId, qpt.template_code AS templateCode,
                       p.product_name AS templateName,
                       qpt.version_no AS versionNo, qpt.is_current AS currentVersion,
                       p.product_code AS productCode, p.product_name AS productName, p.spec_model AS specModel,
                       COALESCE(m.manufacturer_name, '-') AS manufacturerName,
                       COALESCE(s.supplier_name, '-') AS supplierName,
                       qpti.quantity, qpti.unit, p.unit AS baseUnit, p.brand,
                       p.conversion_rate AS middlePackageQty, p.purchase_price AS baseUnitPrice,
                       ROUND(p.purchase_price * qpti.quantity, 6) AS packageUnitPrice,
                       p.catalog_price_version AS catalogPriceVersion,
                       CASE qpt.status WHEN 1 THEN '启用' ELSE '禁用' END AS status,
                       DATE_FORMAT(qpt.create_time, '%Y-%m-%d %H:%i:%s') AS createTime,
                       DATE_FORMAT(qpt.update_time, '%Y-%m-%d %H:%i') AS updateTime
                  FROM quota_package_template qpt
                  JOIN (
                    SELECT template_id, MAX(item_id) AS item_id
                      FROM quota_package_template_item
                     WHERE deleted = 0
                     GROUP BY template_id
                  ) current_item ON current_item.template_id = qpt.template_id
                  JOIN quota_package_template_item qpti ON qpti.item_id = current_item.item_id
                  JOIN product p ON p.product_id = qpti.product_id
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                  LEFT JOIN supplier s ON s.supplier_id = p.supplier_id
                """ + where + (isBlank(params.get("historyCode"))
                        ? " ORDER BY qpt.update_time DESC, qpt.create_time DESC, qpt.template_id DESC"
                        : " ORDER BY qpt.version_no DESC") + " LIMIT ? OFFSET ?",
                queryArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    @Transactional
    public Map<String, Object> createTemplate(QuotaTemplateRequest request) {
        permissionGuard.require("quota-template-maintenance:write");

        if (!isBlank(request.deptName())) throw new IllegalArgumentException("定数包模板统一按全院维护，不支持新增科室专属模板");
        if (isBlank(request.productCode())) {
            throw new IllegalArgumentException("商品编码不能为空");
        }
        BigDecimal quantity = com.hospital.spd.common.QuantityRules.positive(request.quantity(), "定数包模板数量");
        Map<String, Object> product = findEligibleProduct(request.productCode());
        BigDecimal normalizedQuantity = com.hospital.spd.common.QuantityRules.positive(normalizeTemplateQuantity(request.quantity(), request.unit(), product), "包内基本数量");
        String baseUnit = String.valueOf(product.get("unit"));
        String templateName = (String) product.get("productName");
        String productCode = String.valueOf(product.get("productCode")).trim();
        Long deptId = null;
        String templateCode = isBlank(request.templateCode())
                ? nextTemplateCode(productCode)
                : request.templateCode().trim();
        ensureTemplateNotDuplicate(templateCode, deptId, ((Number) product.get("productId")).longValue());

        Long existingTemplateId = findTemplateId(templateCode);
        int versionNo = 1;
        int templateStatus = 1;
        if (existingTemplateId != null) {
            Map<String, Object> existing = jdbcTemplate.queryForMap("""
                    SELECT version_no, status, dept_id,
                           (SELECT qpti.product_id
                              FROM quota_package_template_item qpti
                             WHERE qpti.template_id = qpt.template_id AND qpti.deleted = 0
                             ORDER BY qpti.item_id DESC LIMIT 1) AS product_id
                      FROM quota_package_template qpt
                     WHERE template_id = ? AND is_current = 1
                     FOR UPDATE
                    """, existingTemplateId);
            long existingProductId = ((Number) existing.get("product_id")).longValue();
            if (existingProductId != ((Number) product.get("productId")).longValue()) {
                throw new IllegalArgumentException("模板编码已被其它商品使用，不能跨商品升级版本");
            }
            Object existingDeptId = existing.get("dept_id");
            if (!java.util.Objects.equals(existingDeptId == null ? null : ((Number) existingDeptId).longValue(), deptId)) {
                throw new IllegalArgumentException("模板编码已属于其它科室，不能跨科室升级版本");
            }
            Integer currentVersion = (Integer) existing.get("version_no");
            versionNo = (currentVersion == null ? 1 : currentVersion) + 1;
            templateStatus = ((Number) existing.get("status")).intValue();
            jdbcTemplate.update("""
                    UPDATE quota_package_template
                       SET is_current = 0, status = 0, effective_to = NOW()
                     WHERE template_id = ? AND is_current = 1
                    """, existingTemplateId);
        }
        int insertedVersion = versionNo;
        int insertedStatus = templateStatus;
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO quota_package_template
                      (template_code, template_name, version_no, is_current, dept_id, status, effective_from)
                    VALUES (?, ?, ?, 1, ?, ?, NOW())
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, templateCode);
            ps.setString(2, templateName);
            ps.setInt(3, insertedVersion);
            if (deptId == null) ps.setNull(4, java.sql.Types.BIGINT);
            else ps.setLong(4, deptId);
            ps.setInt(5, insertedStatus);
            return ps;
        }, keyHolder);
        Long templateId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        if (existingTemplateId != null) {
            jdbcTemplate.update("UPDATE quota_package_template SET superseded_by_id = ? WHERE template_id = ?",
                    templateId, existingTemplateId);
        }
        jdbcTemplate.update("""
                INSERT INTO quota_package_template_item (template_id, product_id, quantity, unit)
                VALUES (?, ?, ?, ?)
                """, templateId, product.get("productId"), normalizedQuantity, baseUnit);
        int reviewCount = 0;
        if (existingTemplateId != null) {
            // Compatible revisions follow the template. Changed pack sizes need explicit review.
            jdbcTemplate.update("""
                    UPDATE quota_safety_stock ss JOIN quota_package_template_item old_item
                      ON old_item.template_id=ss.template_id AND old_item.product_id=ss.product_id AND old_item.deleted=0
                       SET ss.template_id=?
                     WHERE ss.template_id=? AND ss.deleted=0 AND old_item.quantity=? AND old_item.unit=?
                    """, templateId, existingTemplateId, normalizedQuantity, baseUnit);
            reviewCount = jdbcTemplate.update("""
                    UPDATE quota_safety_stock SET status=0
                     WHERE template_id=? AND deleted=0 AND status=1
                    """, existingTemplateId);
        }
        if (existingTemplateId == null) {
            support.writeAudit("quota_package", "create_quota_template", templateId, templateCode, "create quota template");
        } else {
            support.writeAudit("quota_package", "version_quota_template", templateId, templateCode, "create immutable quota template version " + versionNo);
        }
        return Map.of("templateCode", templateCode, "templateId", templateId, "versionNo", versionNo, "safetyReviewCount", reviewCount);
    }

    private Long findTemplateId(String templateCode) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT template_id FROM quota_package_template WHERE template_code = ? AND is_current = 1 AND deleted = 0 LIMIT 1 FOR UPDATE",
                Long.class,
                templateCode);
        return ids.isEmpty() ? null : ids.get(0);
    }

    @Transactional
    public Map<String, Object> disableTemplate(String templateCode) {
        permissionGuard.require("quota-template-maintenance:write");

        Long templateId;
        try {
            templateId = jdbcTemplate.queryForObject(
                    "SELECT template_id FROM quota_package_template WHERE template_code = ? AND is_current = 1 AND deleted = 0",
                    Long.class, templateCode.trim());
        } catch (org.springframework.dao.EmptyResultDataAccessException ex) {
            throw new IllegalArgumentException("定数包模板不存在、已停用或不是当前版本");
        }
        jdbcTemplate.update("UPDATE quota_package_template SET status = 0 WHERE template_id = ?", templateId);
        support.writeAudit("quota_package", "disable_quota_template", templateId, templateCode, "disable quota template");
        return Map.of("templateCode", templateCode, "status", "disabled");
    }

    @Transactional
    public Map<String, Object> enableTemplate(String templateCode) {
        permissionGuard.require("quota-template-maintenance:write");

        String code = templateCode.trim();
        var items = jdbcTemplate.queryForList("""
                SELECT t.template_id AS templateId, t.dept_id AS deptId, p.product_code AS productCode
                  FROM quota_package_template t
                  JOIN quota_package_template_item i ON i.template_id=t.template_id AND i.deleted=0
                  JOIN product p ON p.product_id=i.product_id AND p.status=1 AND p.deleted=0
                 WHERE t.template_code=? AND t.is_current=1 AND t.deleted=0
                """, code);
        if (items.size()!=1) throw new IllegalArgumentException("模板不存在、商品不可用或不是单品模板");
        var item = items.get(0);
        if (item.get("deptId") != null) throw new IllegalArgumentException("历史科室专属模板仅供查询");
        Long templateId = ((Number)item.get("templateId")).longValue();
        var product = findEligibleProduct(String.valueOf(item.get("productCode")));
        ensureTemplateNotDuplicate(code, null, ((Number)product.get("productId")).longValue());
        if (jdbcTemplate.update("""
                UPDATE quota_package_template SET status = 1
                 WHERE template_id = ? AND is_current=1 AND deleted=0 AND status=0
                """, templateId) != 1) throw new IllegalArgumentException("模板版本或状态已变化，请刷新");
        support.writeAudit("quota_package", "enable_quota_template", templateId, templateCode, "enable quota template");
        return Map.of("templateCode", templateCode, "status", "enabled");
    }

    /**
     * 科室申领目录以已启用的科室库房目录为准。新科室无需先产生消耗历史，
     * 目录维护完成后即可发起首次申领；已停用目录或商品不展示。
     */
    public Map<String, Object> requisitionCatalog(Map<String, String> params) {
        requisitionAccess.requirePermission("department-requisition:read");
        PageRequest pageReq = PageRequest.from(params);
        Map<String, Object> department = requisitionAccess.resolveDepartment(params.get("deptCode"), params.get("deptName"));
        String deptName = String.valueOf(department.get("deptName"));
        Long deptId = ((Number) department.get("deptId")).longValue();
        String warehouseName = params.getOrDefault("warehouseName", "");
        Long destinationWarehouseId = destinationWarehouseId(params.get("destinationWarehouseId"), warehouseName);
        requisitionAccess.requireDestinationWarehouse(deptId, destinationWarehouseId);
        assertNoRequisitionTemplateConflicts(deptName);
        List<Object> args = new ArrayList<>();
        Long sourceWarehouseId = sourceWarehouseId(params.get("sourceWarehouseId"), destinationWarehouseId);
        StringBuilder sql = new StringBuilder("""
                SELECT p.product_id AS productId, p.product_code AS productCode, p.product_name AS productName,
                       catalog_warehouse.warehouse_name AS warehouseName,
                       __SOURCE_WAREHOUSE__ AS sourceWarehouseId,
                       p.spec_model AS specModel, COALESCE(m.manufacturer_name, '-') AS manufacturerName,
                       COALESCE(s.supplier_name, '-') AS supplierName, p.unit AS baseUnit,
                       p.purchase_unit AS purchaseUnit, p.conversion_rate AS conversionRate,
                       p.purchase_price AS unitPrice, p.is_quota_managed AS quotaManaged,
                       p.is_high_value AS highValue,
                       p.is_centralized_procurement AS centralized, p.is_chargeable AS chargeable,
                       COALESCE(loose.available_qty, 0) AS looseAvailableQty,
                        COALESCE(pkg.package_count, 0) AS packageAvailableQty,
                        COALESCE(hv.unique_code_count, 0) AS uniqueCodeAvailableQty,
                       COALESCE(t.template_code, '-') AS templateCode,
                       COALESCE(t.template_name, '-') AS templateName,
                       t.quantity AS packageQuantity,
                       COALESCE(t.unit, p.unit) AS packageUnit,
                        CASE
                          WHEN p.is_high_value = 1 THEN 'high_value'
                          WHEN p.is_quota_managed = 1 AND COALESCE(t.template_id, 0) > 0
                           THEN 'quota_package'
                         ELSE 'loose'
                       END AS defaultMode,
                        CASE
                          WHEN p.is_high_value = 1 AND COALESCE(hv.unique_code_count, 0) > 0 THEN '高值唯一码申领'
                          WHEN p.is_high_value = 1 THEN '高值唯一码缺货'
                          WHEN p.is_quota_managed = 1 AND COALESCE(t.template_id, 0) > 0 AND COALESCE(pkg.package_count, 0) = 0
                           THEN '定数包缺货，可转散货'
                         WHEN p.is_quota_managed = 1 AND COALESCE(t.template_id, 0) = 0
                           THEN '未配置科室定数包模板'
                         WHEN p.is_quota_managed = 1
                           THEN '定数包优先'
                         ELSE '散货申领'
                       END AS requisitionStatus
                  FROM department_warehouse_catalog dwc
                  JOIN sys_dept catalog_dept ON catalog_dept.dept_id = dwc.dept_id
                   AND catalog_dept.deleted = 0
                  JOIN warehouse catalog_warehouse ON catalog_warehouse.warehouse_id = dwc.warehouse_id
                   AND catalog_warehouse.deleted = 0
                  JOIN product p ON p.product_id = dwc.product_id
                   AND p.deleted = 0
                   AND p.status = 1
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                  LEFT JOIN supplier s ON s.supplier_id = p.supplier_id
                  LEFT JOIN (
                    SELECT product_id, warehouse_id, SUM(available_qty) AS available_qty
                      FROM inventory_balance
                     GROUP BY product_id, warehouse_id
                  ) loose ON loose.product_id = p.product_id AND loose.warehouse_id = __SOURCE_WAREHOUSE__
                  LEFT JOIN (
                    SELECT product_id, warehouse_id, COUNT(*) AS package_count
                      FROM quota_package_label
                     WHERE quota_package_label.status = 'available'
                     GROUP BY product_id, warehouse_id
                   ) pkg ON pkg.product_id = p.product_id AND pkg.warehouse_id = __SOURCE_WAREHOUSE__
                  LEFT JOIN (
                    SELECT ib.product_id, ibtc.current_warehouse_id AS warehouse_id, COUNT(*) AS unique_code_count
                      FROM udi_trace_code utc
                      JOIN inventory_batch_trace_code ibtc ON ibtc.trace_code_id = utc.trace_code_id
                      JOIN inventory_batch ib ON ib.batch_id = ibtc.batch_id
                     WHERE utc.current_status = 'in_stock' AND ibtc.lifecycle_status = 'in_stock'
                     GROUP BY ib.product_id, ibtc.current_warehouse_id
                  ) hv ON hv.product_id = p.product_id AND hv.warehouse_id = __SOURCE_WAREHOUSE__
                  LEFT JOIN (
                    SELECT template_id, template_code, template_name, dept_id, product_id, quantity, unit
                      FROM (
                        SELECT qpt.template_id, qpt.template_code, qpt.template_name, qpt.dept_id,
                               qpti.product_id, qpti.quantity, qpti.unit,
                               ROW_NUMBER() OVER (
                                 PARTITION BY qpti.product_id
                                 ORDER BY CASE WHEN d.dept_name = ? THEN 0 WHEN qpt.dept_id IS NULL THEN 1 ELSE 2 END,
                                          qpt.update_time DESC
                               ) AS rn
                          FROM quota_package_template qpt
                          JOIN quota_package_template_item qpti ON qpti.template_id = qpt.template_id AND qpti.deleted = 0
                          LEFT JOIN sys_dept d ON d.dept_id = qpt.dept_id
                         WHERE qpt.status = 1 AND qpt.deleted = 0 AND qpt.is_current = 1
                           AND (? = '' OR d.dept_name = ? OR qpt.dept_id IS NULL)
                      ) ranked_template
                     WHERE rn = 1
                  ) t ON t.product_id = p.product_id
                 WHERE (? = '' OR catalog_dept.dept_name = ?)
                   AND (? = '' OR catalog_warehouse.warehouse_name = ?)
                   AND dwc.status = 1
                   AND dwc.deleted = 0
                """.replace("__SOURCE_WAREHOUSE__", sourceWarehouseId == null ? "dwc.warehouse_id" : "?"));
        if (sourceWarehouseId != null) {
            args.add(sourceWarehouseId);
            args.add(sourceWarehouseId);
            args.add(sourceWarehouseId);
            args.add(sourceWarehouseId);
        }
        args.add(deptName.trim());
        args.add(deptName.trim());
        args.add(deptName.trim());
        args.add(deptName.trim());
        args.add(deptName.trim());
        args.add(warehouseName.trim());
        args.add(warehouseName.trim());
        sql.append(" AND dwc.warehouse_id = ?");
        args.add(destinationWarehouseId);
        appendLike(sql, args, "p.product_code", params.get("productCode"));
        appendLike(sql, args, "p.product_name", params.get("productName"));
        appendLike(sql, args, "p.spec_model", params.get("specModel"));
        appendLike(sql, args, "m.manufacturer_name", params.get("manufacturerName"));
        if (!isBlank(params.get("mode"))) {
            if ("quota_package".equals(params.get("mode"))) {
                sql.append(" AND p.is_quota_managed = 1 AND t.template_id IS NOT NULL");
            } else if ("unique_code".equals(params.get("mode"))) {
                sql.append(" AND p.is_high_value = 1");
            } else if ("loose".equals(params.get("mode"))) {
                sql.append(" AND p.is_high_value = 0 AND (p.is_quota_managed = 0 OR t.template_id IS NULL OR COALESCE(pkg.package_count, 0) = 0)");
            }
        }
        String baseSql = sql.toString();
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM (" + baseSql + ") catalog_count",
                Long.class,
                args.toArray());
        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> queryRows = jdbcTemplate.queryForList(baseSql + """
                 ORDER BY productName, productId
                 LIMIT ? OFFSET ?
                """, queryArgs.toArray());
        List<Map<String, Object>> rows = queryRows.stream()
                .map(java.util.LinkedHashMap::new)
                .map(row -> (Map<String, Object>) row)
                .toList();
        for (Map<String, Object> row : rows) {
            boolean highValue = row.get("highValue") instanceof Number n && n.intValue() == 1;
            boolean hasTemplate = row.get("templateCode") != null && !"-".equals(String.valueOf(row.get("templateCode")));
            List<String> modes = highValue ? List.of("high_value")
                    : hasTemplate ? List.of("loose", "quota_package") : List.of("loose");
            row.put("allowedModes", modes);
        }
        com.hospital.spd.masterdata.service.ProductPackagingService.enrich(jdbcTemplate,deptId,rows);
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    private Long destinationWarehouseId(String rawId, String warehouseName) {
        if (!isBlank(rawId)) {
            try { return Long.valueOf(rawId.trim()); }
            catch (NumberFormatException ex) { throw new IllegalArgumentException("destinationWarehouseId must be a number"); }
        }
        if (isBlank(warehouseName)) throw new IllegalArgumentException("请选择目标科室库房");
        List<Long> ids = jdbcTemplate.queryForList("""
                SELECT warehouse_id FROM warehouse
                 WHERE warehouse_name = ? AND deleted = 0 AND status = 1
                """, Long.class, warehouseName.trim());
        if (ids.size() != 1) throw new IllegalArgumentException("目标库房不存在、已停用或名称不唯一");
        return ids.get(0);
    }

    private Long sourceWarehouseId(String rawValue, Long destinationWarehouseId) {
        if (isBlank(rawValue)) return RequisitionRoute.resolveSource(jdbcTemplate, destinationWarehouseId, null);
        final Long sourceId;
        try {
            sourceId = Long.valueOf(rawValue.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("sourceWarehouseId must be a number");
        }
        return RequisitionRoute.resolveSource(jdbcTemplate, destinationWarehouseId, sourceId);
    }

    private void assertNoRequisitionTemplateConflicts(String deptName) {
        Integer conflicts;
        if (isBlank(deptName)) {
            conflicts = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM (
                      SELECT qpti.product_id
                        FROM quota_package_template qpt
                        JOIN quota_package_template_item qpti ON qpti.template_id = qpt.template_id AND qpti.deleted = 0
                       WHERE qpt.status = 1 AND qpt.deleted = 0 AND qpt.is_current = 1 AND qpt.dept_id IS NULL
                       GROUP BY qpti.product_id
                      HAVING COUNT(*) > 1
                    ) template_conflicts
                    """, Integer.class);
        } else {
            conflicts = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM (
                      SELECT qpti.product_id
                        FROM quota_package_template qpt
                        JOIN quota_package_template_item qpti ON qpti.template_id = qpt.template_id AND qpti.deleted = 0
                        CROSS JOIN (
                          SELECT dept_id FROM sys_dept
                           WHERE dept_name = ? AND deleted = 0 AND status = 1
                           ORDER BY dept_id LIMIT 1
                        ) requested_dept
                       WHERE qpt.status = 1 AND qpt.deleted = 0 AND qpt.is_current = 1
                         AND (qpt.dept_id = requested_dept.dept_id OR qpt.dept_id IS NULL)
                       GROUP BY qpti.product_id
                      HAVING SUM(qpt.dept_id = requested_dept.dept_id) > 1
                         OR (SUM(qpt.dept_id = requested_dept.dept_id) = 0
                             AND SUM(qpt.dept_id IS NULL) > 1)
                    ) template_conflicts
                    """, Integer.class, deptName.trim());
        }
        if (conflicts != null && conflicts > 0) {
            throw new IllegalArgumentException("定数包模板配置冲突：同一商品存在多个同优先级启用模板");
        }
    }

    // ---- 私有辅助方法 ----

    private Map<String, Object> findEligibleProduct(String productCode) {
        Map<String, Object> product = jdbcTemplate.queryForMap("""
                SELECT product_id AS productId, product_code AS productCode, product_name AS productName,
                       unit, purchase_unit AS purchaseUnit, conversion_rate AS conversionRate,
                       is_quota_managed AS quotaManaged, is_high_value AS highValue, is_cold_chain AS coldChain
                  FROM product
                 WHERE product_code = ? AND deleted = 0 AND status = 1
                   FOR UPDATE
                """, productCode.trim());
        if (((Number) product.get("quotaManaged")).intValue() != 1) {
            throw new IllegalArgumentException("商品未启用定数管理");
        }
        if (((Number) product.get("highValue")).intValue() == 1 || ((Number) product.get("coldChain")).intValue() == 1) {
            throw new IllegalArgumentException("高值耗材和冷链商品不允许维护定数包模板");
        }
        return product;
    }

    private String nextTemplateCode(String productCode) {
        if (productCode.length() > 47) {
            throw new IllegalArgumentException("商品编码过长，无法生成定数包模板编码");
        }
        Integer currentSequence = jdbcTemplate.queryForObject("""
                SELECT COALESCE(MAX(CAST(RIGHT(template_code, 3) AS UNSIGNED)), 0)
                  FROM quota_package_template
                 WHERE CHAR_LENGTH(template_code) = CHAR_LENGTH(?) + 3
                   AND LEFT(template_code, CHAR_LENGTH(?)) = ?
                   AND RIGHT(template_code, 3) REGEXP '^[0-9]{3}$'
                """, Integer.class, productCode, productCode, productCode);
        int nextSequence = (currentSequence == null ? 0 : currentSequence) + 1;
        if (nextSequence > 999) {
            throw new IllegalArgumentException("该商品的定数包模板编码序号已用完");
        }
        return productCode + "%03d".formatted(nextSequence);
    }

    private BigDecimal normalizeTemplateQuantity(BigDecimal value, String unit, Map<String, Object> product) {
        BigDecimal quantity = positive(value, "package quantity must be greater than zero");
        String baseUnit = String.valueOf(product.get("unit"));
        String requestUnit = isBlank(unit) ? baseUnit : unit.trim();
        if (requestUnit.equals(baseUnit)) {
            return quantity;
        }
        String purchaseUnit = product.get("purchaseUnit") == null ? "" : String.valueOf(product.get("purchaseUnit"));
        if (!purchaseUnit.isBlank() && requestUnit.equals(purchaseUnit)) {
            BigDecimal conversionRate = (BigDecimal) product.get("conversionRate");
            if (conversionRate == null || conversionRate.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("商品换算率必须大于零");
            }
            return quantity.multiply(conversionRate);
        }
        throw new IllegalArgumentException("定数包单位必须是商品的基本单位或采购单位");
    }

    private Long resolveDeptId(String deptName) {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT dept_id FROM sys_dept WHERE dept_name = ? AND deleted = 0 AND status = 1 LIMIT 1",
                Long.class, deptName.trim());
        return ids.isEmpty() ? null : ids.get(0);
    }

    private void ensureTemplateNotDuplicate(String templateCode, Long deptId, Long productId) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                  FROM quota_package_template qpt
                  JOIN quota_package_template_item qpti ON qpti.template_id = qpt.template_id AND qpti.deleted = 0
                 WHERE qpt.status = 1 AND qpt.deleted = 0 AND qpt.is_current = 1
                   AND qpti.product_id = ?
                   AND qpt.template_code <> ?
                   AND ((? IS NULL AND qpt.dept_id IS NULL) OR qpt.dept_id = ?) FOR UPDATE
                """, Integer.class, productId, templateCode, deptId, deptId);
        if (count != null && count > 0) {
            throw new IllegalArgumentException("同一商品已存在启用中的定数包模板");
        }
    }

    private static void appendLike(StringBuilder sql, List<Object> args, String column, String value) {
        if (!isBlank(value)) {
            sql.append(" AND ").append(column).append(" LIKE ?");
            args.add("%" + value.trim() + "%");
        }
    }
}
