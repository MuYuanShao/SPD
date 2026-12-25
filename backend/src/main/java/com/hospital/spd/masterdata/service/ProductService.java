package com.hospital.spd.masterdata.service;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.common.service.DocumentNumberService;
import com.hospital.spd.masterdata.*;
import static com.hospital.spd.common.SqlHelper.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.transaction.annotation.Transactional;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Maintains hospital product catalog records and creates approval applications for catalog changes.
 */
@Service
public class ProductService {

    private final JdbcTemplate jdbcTemplate;
    private final ProductCodeService productCodeService;
    private final DocumentNumberService documentNumberService;
    private final OperatorContextProvider operatorContextProvider;
    private final CatalogApprovalRouteService catalogApprovalRouteService;
    private final AuditLogService auditLogService;
    private final CatalogApplicationSnapshotService snapshotService;

    public ProductService(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new ProductCodeService(jdbcTemplate), new DocumentNumberService(jdbcTemplate),
                OperatorContext::system, null, new AuditLogService(jdbcTemplate),
                new CatalogApplicationSnapshotService(jdbcTemplate, new ObjectMapper()));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ProductService(JdbcTemplate jdbcTemplate, ProductCodeService productCodeService,
                          DocumentNumberService documentNumberService,
                          OperatorContextProvider operatorContextProvider,
                          CatalogApprovalRouteService catalogApprovalRouteService,
                          AuditLogService auditLogService,
                          CatalogApplicationSnapshotService snapshotService) {
        this.jdbcTemplate = jdbcTemplate;
        this.productCodeService = productCodeService;
        this.documentNumberService = documentNumberService;
        this.operatorContextProvider = operatorContextProvider;
        this.catalogApprovalRouteService = catalogApprovalRouteService;
        this.auditLogService = auditLogService;
        this.snapshotService = snapshotService;
    }

    // ==================== 公开方法 ====================

    /** 分页查询医院商品目录 */
    public MasterDataPage hospitalProducts(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("""
                WHERE p.deleted = 0
                """);
        appendLike(where, args, "p.product_code", params.get("productCode"));
        appendLike(where, args, "p.product_name", params.get("productName"));
        appendLike(where, args, "p.generic_name", params.get("genericName"));
        appendLike(where, args, "p.alias_name", params.get("aliasName"));
        appendLike(where, args, "p.spec_model", params.get("specModel"));
        appendLike(where, args, "p.spec_model", params.get("model"));
        appendLike(where, args, "m.manufacturer_name", params.get("manufacturerName"));
        appendLike(where, args, "s.supplier_name", params.get("supplierName"));
        appendLike(where, args, "p.purchase_price", params.get("price"));
        appendStatus(where, args, "p.status", params.get("status"));
        if ("true".equalsIgnoreCase(params.get("purchaseStopped"))) where.append(" AND p.purchase_stopped_at IS NOT NULL");
        if ("false".equalsIgnoreCase(params.get("purchaseStopped"))) where.append(" AND p.purchase_stopped_at IS NULL");
        appendVendorKeyword(where, args, params.get("vendorKeyword"));
        appendBoolean(where, args, "p.is_centralized_procurement", params.get("isCentralized"));
        appendBoolean(where, args, "p.is_domestic", params.get("isDomestic"));
        appendBoolean(where, args, "p.is_quota_managed", params.get("isQuotaManaged"));
        appendBoolean(where, args, "p.is_key_monitored", params.get("isKeyMonitored"));
        appendLike(where, args, "p.tender_sub_code", params.get("tenderCode"));

        Long total = args.isEmpty()
            ? jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM product p
                LEFT JOIN manufacturer m ON p.manufacturer_id = m.manufacturer_id
                LEFT JOIN supplier s ON p.supplier_id = s.supplier_id
                """ + where, Long.class)
            : jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM product p
                LEFT JOIN manufacturer m ON p.manufacturer_id = m.manufacturer_id
                LEFT JOIN supplier s ON p.supplier_id = s.supplier_id
                """ + where, Long.class, args.toArray());

        // 统计汇总：按当前筛选条件 + 全院范围（不过滤状态）便于展示
        String baseFrom = " FROM product p LEFT JOIN manufacturer m ON p.manufacturer_id = m.manufacturer_id "
                + "LEFT JOIN supplier s ON p.supplier_id = s.supplier_id ";
        Map<String, Long> scopeRow = jdbcTemplate.queryForObject("""
                SELECT
                  COUNT(*) AS scopeTotal,
                  SUM(CASE WHEN p.is_centralized_procurement = 1 THEN 1 ELSE 0 END) AS centralizedTotal,
                  SUM(CASE WHEN p.is_domestic = 1 THEN 1 ELSE 0 END) AS domesticTotal,
                  SUM(CASE WHEN p.status = 0 THEN 1 ELSE 0 END) AS disabledTotal
                """ + baseFrom, (rs, n) -> {
            Map<String, Long> map = new java.util.LinkedHashMap<>();
            map.put("scopeTotal", rs.getLong("scopeTotal"));
            map.put("centralizedTotal", rs.getLong("centralizedTotal"));
            map.put("domesticTotal", rs.getLong("domesticTotal"));
            map.put("disabledTotal", rs.getLong("disabledTotal"));
            return map;
        });
        Map<String, Object> summary = new java.util.LinkedHashMap<>();
        summary.put("scopeTotal", scopeRow.get("scopeTotal"));
        summary.put("centralizedTotal", scopeRow.get("centralizedTotal"));
        summary.put("domesticTotal", scopeRow.get("domesticTotal"));
        summary.put("disabledTotal", scopeRow.get("disabledTotal"));

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT p.product_code AS code, p.product_name AS name, p.generic_name AS genericName, p.alias_name AS aliasName, p.spec_model AS spec,
                       COALESCE(p.brand, '-') AS brand,
                       COALESCE(m.manufacturer_name, '-') AS manufacturer,
                       COALESCE(s.supplier_name, '-') AS supplier,
                       CASE p.is_quota_managed WHEN 1 THEN '是' ELSE '否' END AS quotaManaged,
                       p.registration_no AS registrationNo,
                       COALESCE(p.contract_code, '-') AS contractCode,
                       COALESCE(p.first_category, '-') AS firstCategory,
                       COALESCE(p.second_category, '-') AS secondCategory,
                       COALESCE(p.third_category, '-') AS thirdCategory,
                       CASE p.is_volume_based WHEN 1 THEN '是' ELSE '否' END AS volumeBased,
                       CASE p.is_centralized_procurement WHEN 1 THEN '是' ELSE '否' END AS centralized,
                       CASE p.is_domestic WHEN 1 THEN '是' ELSE '否' END AS domestic,
                       CASE p.is_chargeable WHEN 1 THEN '是' ELSE '否' END AS chargeable,
                       CASE p.is_key_monitored WHEN 1 THEN '是' ELSE '否' END AS keyMonitored,
                       COALESCE(p.tender_sub_code, '-') AS tenderSubCode,
                       p.unit AS unit, p.purchase_price AS price,
                       IF(p.medical_insurance_code IS NULL, p.additional_fields,
                          JSON_SET(COALESCE(p.additional_fields,JSON_OBJECT()), '$.medicalInsuranceCode',p.medical_insurance_code)) AS additional_fields,
                       p.conversion_rate AS conversionRate, p.purchase_unit AS purchaseUnit,
                       DATE_FORMAT(p.purchase_stopped_at, '%Y-%m-%d %H:%i:%s') AS purchaseStoppedAt,
                       CASE p.status WHEN 1 THEN '启用' ELSE '停用' END AS status,
                       DATE_FORMAT(p.create_time, '%Y-%m-%d %H:%i:%s') AS createTime,
                       DATE_FORMAT(p.update_time, '%Y-%m-%d %H:%i:%s') AS updateTime
                FROM product p
                LEFT JOIN manufacturer m ON p.manufacturer_id = m.manufacturer_id
                LEFT JOIN supplier s ON p.supplier_id = s.supplier_id
                """ + where + " ORDER BY p.update_time DESC, p.product_id DESC LIMIT ? OFFSET ?",
                queryArgs.toArray());

        return new MasterDataPage(
                "医院目录",
                "审批通过后的院内正式可用商品。",
                List.of("商品编码", "商品名称", "商品通用名", "商品别名", "规格型号", "厂家", "供应商", "注册证号", "合同编码",
                        "一级分类", "二级分类", "三级分类", "是否带量", "是否集采", "是否国产", "是否收费",
                        "重点监控", "招采子编码", "单位", "采购价", "状态"),
                rows.stream().map(row -> {
                    var response=CatalogAdditionalFields.mapResponse(row);
                    response.put("purchaseStopped",row.get("purchaseStoppedAt")!=null);
                    return response;
                }).toList(),
                total == null ? 0 : total,
                pageReq.page(),
                pageReq.size(),
                summary
        );
    }

    /** 创建医院商品（提交审批）。商品编码可留空：留空时取招采子编码，两者皆空时自动生成 SPD 编码。 */
    @Transactional
    public Map<String, Object> createHospitalProduct(ProductCreateRequest request) {
        if (isBlank(request.productName()) || isBlank(request.specModel()) ||
                isBlank(request.unit())) {
            throw new IllegalArgumentException("商品名称、规格型号、单位为必填项");
        }
        if (request.purchasePrice() != null && request.purchasePrice().signum() < 0
                || request.retailPrice() != null && request.retailPrice().signum() < 0) throw new IllegalArgumentException("目录价格不能为负数");
        validateQuotaEligibility(request.highValue(), request.coldChain(), request.quotaManaged());
        com.hospital.spd.common.QuantityRules.positive(defaultDecimal(request.minPurchaseQty(), BigDecimal.ONE), "最小采购数量");
        com.hospital.spd.common.QuantityRules.positive(defaultDecimal(request.conversionRate(), BigDecimal.ONE), "中包装数量");
        com.hospital.spd.common.QuantityRules.positive(defaultDecimal(request.purchasePackageQty(), BigDecimal.ONE), "采购包装数量");

        String productCode = productCodeService.resolveNewProductCode(request.productCode(), request.tenderSubCode());
        productCodeService.requireAvailable(productCode, null);
        new CatalogDuplicateGuard(jdbcTemplate).requireAvailable(new CatalogDuplicateGuard.Identity(request.productName(), request.specModel(),
                request.manufacturerName(), request.supplierName(), request.registrationNo()), null);
        String applicationNo = createPendingApplication("新品准入", request, productCode, "医院目录新增提交审批");
        return Map.of("productCode", productCode, "applicationNo", applicationNo);
    }

    /** 更新医院商品（提交审批） */
    @Transactional
    public Map<String, Object> updateHospitalProduct(String productCode, ProductCreateRequest request) {
        if (isBlank(productCode) || isBlank(request.productName()) || isBlank(request.specModel()) ||
                isBlank(request.unit())) {
            throw new IllegalArgumentException("商品名称、规格型号、单位为必填项");
        }
        if (request.purchasePrice() != null && request.purchasePrice().signum() < 0
                || request.retailPrice() != null && request.retailPrice().signum() < 0) throw new IllegalArgumentException("目录价格不能为负数");
        validateQuotaEligibility(request.highValue(), request.coldChain(), request.quotaManaged());
        com.hospital.spd.common.QuantityRules.positive(defaultDecimal(request.minPurchaseQty(), BigDecimal.ONE), "最小采购数量");
        com.hospital.spd.common.QuantityRules.positive(defaultDecimal(request.conversionRate(), BigDecimal.ONE), "中包装数量");
        com.hospital.spd.common.QuantityRules.positive(defaultDecimal(request.purchasePackageQty(), BigDecimal.ONE), "采购包装数量");
        ProductDetail current = hospitalProductDetail(productCode.trim());

        String applicationType = classifyApplication(current, request);
        if ("信息变更".equals(applicationType)) {
            assertInformationChangeHasDifference(current, request);
        }
        String applicationNo = createPendingApplication(applicationType, request, productCode.trim(), "医院目录修改提交审批");
        return Map.of("productCode", productCode.trim(), "applicationNo", applicationNo);
    }

    /** 批量更新医院商品（提交审批） */
    @Transactional
    public Map<String, Object> batchUpdateHospitalProducts(ProductBatchUpdateRequest request) {
        if (request.productCodes() == null || request.productCodes().isEmpty()) {
            throw new IllegalArgumentException("请选择需要批量修改的商品");
        }

        if (!hasBatchChange(request)) {
            throw new IllegalArgumentException("请至少填写一个批量修改字段");
        }

        int submittedRows = 0;
        for (String productCode : request.productCodes()) {
            ProductDetail detail = hospitalProductDetail(productCode.trim());
            ProductCreateRequest merged = mergeBatchUpdate(detail, request);
            validateQuotaEligibility(merged.highValue(), merged.coldChain(), merged.quotaManaged());
            String applicationType = classifyApplication(detail, merged);
            if ("信息变更".equals(applicationType) && !hasInformationChangeDifference(detail, merged)) {
                continue;
            }
            createPendingApplication(applicationType, merged, detail.productCode(), "医院目录批量修改提交审批");
            submittedRows++;
        }

        if (submittedRows == 0) {
            throw new IllegalArgumentException("未检测到与医院目录当前数据的差异，不需要提交信息变更审批");
        }
        return Map.of("updatedRows", submittedRows);
    }

    @Transactional
    public Map<String,Object> stopPurchase(String code) {
        var actor = operatorContextProvider.current();
        if (actor.userId() == null || !actor.canViewAllData()) {
            throw new org.springframework.security.access.AccessDeniedException("院内停采需要全院数据权限");
        }
        var rows = jdbcTemplate.queryForList("""
                SELECT product_id, product_code, status, purchase_stopped_at FROM product
                 WHERE product_code=? AND deleted=0 FOR UPDATE
                """, code.trim());
        if (rows.size()!=1) throw new IllegalArgumentException("未找到唯一的医院目录耗材");
        var row=rows.get(0);
        long id=((Number)row.get("product_id")).longValue();
        String productCode=(String)row.get("product_code");
        boolean disabled="0".equals(String.valueOf(row.get("status"))) || Boolean.FALSE.equals(row.get("status"));
        if (row.get("purchase_stopped_at")==null) {
            if (disabled) throw new IllegalArgumentException("已停用的耗材无需停采");
            jdbcTemplate.update("UPDATE product SET purchase_stopped_at=NOW(6), purchase_stopped_by=? WHERE product_id=?",actor.userId(),id);
            auditLogService.record("product","stop_purchase",id,productCode,"医院目录停采，已有库存可继续流转");
        }
        return Map.of("productCode",productCode,"purchaseStopped",true,
                "disabled",disabled || disableDepletedProduct(id,productCode));
    }

    // Include all open orders without a date cutoff. This also covers the five working
    // days before stopping, earlier overdue deliveries and same-day pending receipts.
    @Transactional
    public boolean disableDepletedProduct(long id,String code) {
        int changed=jdbcTemplate.update("""
                UPDATE product p SET p.status=0
                 WHERE p.product_id=? AND p.product_code=? AND p.deleted=0 AND p.status=1 AND p.purchase_stopped_at IS NOT NULL
                   AND NOT EXISTS (SELECT 1 FROM inventory_balance b WHERE b.product_id=p.product_id
                         AND (b.available_qty<>0 OR b.locked_qty<>0 OR b.in_transit_qty<>0 OR b.isolated_qty<>0))
                   AND NOT EXISTS (SELECT 1 FROM quota_package_label q WHERE q.product_id=p.product_id
                         AND q.status IN ('pending_print','available','delivered','signed','return_reserved','isolated'))
                   AND NOT EXISTS (SELECT 1 FROM spd_delivery_order d WHERE d.product_code=p.product_code AND d.status='picked')
                   AND NOT EXISTS (SELECT 1 FROM purchase_order_item i JOIN purchase_order o ON o.purchase_order_id=i.purchase_order_id
                         WHERE i.product_id=p.product_id AND o.order_status IN ('approved','sent') AND i.received_quantity<i.quantity)
                   AND NOT EXISTS (SELECT 1 FROM procurement_dispatch d JOIN procurement_clearance c ON c.id=d.clearance_id
                         WHERE c.product_id=p.product_id AND d.quantity>d.received+d.rejected_qty)
                   AND NOT EXISTS (SELECT 1 FROM receiving_order_item i JOIN receiving_order r ON r.receiving_order_id=i.receiving_order_id
                         WHERE i.product_id=p.product_id AND r.receiving_status='draft')
                """,id,code);
        if (changed==1) auditLogService.record("product","auto_disable",id,code,"停采后库存清零且无待收在途，自动停用");
        return changed==1;
    }

    // Lock the same row as stopPurchase so an earlier status application cannot override a stop.
    static void requireManualStatusChangeAllowed(JdbcTemplate db, String code) {
        var rows = db.queryForList("""
                SELECT purchase_stopped_at FROM product
                 WHERE product_code=? AND deleted=0 FOR UPDATE
                """, code.trim());
        if (rows.stream().anyMatch(row -> row.get("purchase_stopped_at") != null)) {
            throw new IllegalArgumentException("该商品已停采，不能手工启用或停用，库存清零且无在途后系统自动停用");
        }
    }

    /** 更新医院商品状态（提交审批） */
    @Transactional
    public Map<String, Object> updateHospitalProductStatus(ProductStatusUpdateRequest request) {
        if (request.productCodes() == null || request.productCodes().isEmpty()) {
            throw new IllegalArgumentException("请选择需要停用的商品");
        }

        int submittedRows = 0;
        for (String productCode : request.productCodes()) {
            requireManualStatusChangeAllowed(jdbcTemplate, productCode);
            ProductDetail detail = hospitalProductDetail(productCode.trim());
            boolean enable = Integer.valueOf(1).equals(request.status());
            if (enable && !"停用".equals(detail.statusLabel())) {
                throw new IllegalArgumentException("只能对停用状态的商品发起启用申请");
            }
            createPendingApplication(enable ? "信息变更" : "停用申请",
                    toRequest(detail), detail.productCode(), CatalogApplicationSnapshotService.STATUS_CHANGE_REASON);
            submittedRows++;
        }

        return Map.of("updatedRows", submittedRows);
    }
    public Map<String, List<Map<String, Object>>> partnerOptions() {
        List<Map<String, Object>> manufacturers = jdbcTemplate.queryForList("""
                SELECT manufacturer_code AS code, manufacturer_name AS name,
                       license_no AS licenseNo, status
                  FROM manufacturer
                 WHERE deleted = 0
                 ORDER BY status DESC, manufacturer_name, manufacturer_id
                """);
        List<Map<String, Object>> suppliers = jdbcTemplate.queryForList("""
                SELECT supplier_code AS code, supplier_name AS name,
                       business_license_no AS businessLicenseNo, status
                  FROM supplier
                 WHERE deleted = 0
                 ORDER BY status DESC, supplier_name, supplier_id
                """);
        return Map.of("manufacturers", manufacturers, "suppliers", suppliers);
    }

    /** 提交医院商品（提交审批） */
    public Map<String, Object> submitHospitalProducts(ProductSubmitRequest request) {
        throw new IllegalArgumentException("该接口已弃用，请使用修改、批量修改或启停操作");
    }

    /** 导出医院商品 */
    public List<Map<String, Object>> exportHospitalProducts(Map<String, String> params) {
        return com.hospital.spd.common.PagedExport.collect(this::hospitalProducts, params);
    }

    /** 查询商品详情 */
    public ProductDetail hospitalProductDetail(String productCode) {
        try {
            return jdbcTemplate.queryForObject("""
                SELECT p.product_id AS product_id, p.product_code, p.product_name, p.generic_name, p.alias_name, p.spec_model,
                       IF(p.medical_insurance_code IS NULL, p.additional_fields,
                          JSON_SET(COALESCE(p.additional_fields,JSON_OBJECT()), '$.medicalInsuranceCode',p.medical_insurance_code)) AS additional_fields,
                       p.brand, COALESCE(c.category_name, '-') AS category_name,
                       COALESCE(m.manufacturer_name, '-') AS manufacturer_name,
                       COALESCE(s.supplier_name, '-') AS supplier_name,
                       p.unit, p.purchase_price, p.retail_price, p.min_purchase_qty,
                       p.purchase_unit, p.conversion_rate, p.purchase_package_qty, p.udi_code, p.registration_no,
                       p.registration_expire_date, p.production_license_no, p.business_license_no,
                       p.is_volume_based, p.is_centralized_procurement, p.is_domestic, p.contract_code,
                       p.first_category, p.second_category, p.third_category, p.is_chargeable,
                       p.tender_sub_code,
                       p.is_high_value, p.is_cold_chain, p.is_quota_managed, p.is_key_monitored,
                       p.storage_condition,
                       p.status,
                       DATE_FORMAT(p.create_time, '%Y-%m-%d %H:%i:%s') AS createTime,
                       DATE_FORMAT(p.update_time, '%Y-%m-%d %H:%i:%s') AS updateTime
                FROM product p
                LEFT JOIN product_category c ON p.category_id = c.category_id
                LEFT JOIN manufacturer m ON p.manufacturer_id = m.manufacturer_id
                LEFT JOIN supplier s ON p.supplier_id = s.supplier_id
                WHERE p.product_code = ? AND p.deleted = 0
                """, (rs, rowNum) -> {
            Long productId = rs.getLong("product_id");
            List<ProductAttachment> attachments = loadProductAttachments(productId);

            return new ProductDetail(
                    productId,
                    rs.getString("product_code"),
                    rs.getString("product_name"),
                    rs.getString("spec_model"),
                    fallback(rs.getString("brand")),
                    fallback(rs.getString("category_name")),
                    fallback(rs.getString("manufacturer_name")),
                    fallback(rs.getString("supplier_name")),
                    rs.getString("unit"),
                    rs.getBigDecimal("purchase_price"),
                    rs.getBigDecimal("retail_price"),
                    rs.getBigDecimal("min_purchase_qty"),
                    fallback(rs.getString("purchase_unit")),
                    rs.getBigDecimal("conversion_rate"),
                    rs.getBigDecimal("purchase_package_qty"),
                    fallback(rs.getString("udi_code")),
                    fallback(rs.getString("registration_no")),
                    dateString(rs.getDate("registration_expire_date")),
                    fallback(rs.getString("production_license_no")),
                    fallback(rs.getString("business_license_no")),
                    rs.getInt("is_volume_based") == 1,
                    rs.getInt("is_centralized_procurement") == 1,
                    rs.getInt("is_domestic") == 1,
                    fallback(rs.getString("contract_code")),
                    fallback(rs.getString("first_category")),
                    fallback(rs.getString("second_category")),
                    fallback(rs.getString("third_category")),
                    rs.getInt("is_chargeable") == 1,
                    fallback(rs.getString("tender_sub_code")),
                    rs.getInt("is_high_value") == 1,
                    rs.getInt("is_cold_chain") == 1,
                    rs.getInt("is_quota_managed") == 1,
                    rs.getInt("is_key_monitored") == 1,
                    fallback(rs.getString("storage_condition")),
                    rs.getInt("status") == 1 ? "启用" : "停用",
                    attachments,
                    rs.getString("createTime"),
                    rs.getString("updateTime"),
                    rs.getString("generic_name"),
                    rs.getString("alias_name"),
                    CatalogAdditionalFields.read(rs.getString("additional_fields"))
            );
            }, productCode);
        } catch (org.springframework.dao.EmptyResultDataAccessException ex) {
            throw new IllegalArgumentException("商品不存在或尚未通过准入审批");
        }
    }

    // ==================== 私有辅助方法 ====================

    private List<ProductAttachment> loadProductAttachments(Long productId) {
        return jdbcTemplate.query("""
                SELECT a.attachment_id,a.file_name,a.category,a.valid_date,p.product_code
                FROM sys_attachment a JOIN product p ON p.product_id=a.biz_id
                WHERE a.biz_type = 'product' AND a.biz_id = ? AND a.deleted = 0
                ORDER BY a.attachment_id DESC
                """, (rs, rowNum) -> new ProductAttachment(
                rs.getString("file_name"),
                attachmentCategory(rs.getString("category")),
                "可查看",
                "/master-data/hospital-products/"+org.springframework.web.util.UriUtils.encodePathSegment(rs.getString("product_code"),java.nio.charset.StandardCharsets.UTF_8)+"/attachments/"+rs.getLong("attachment_id")+"/file",
                dateString(rs.getDate("valid_date"))
        ), productId);
    }

    private Long ensureCategory(String firstCategory, String secondCategory, String thirdCategory) {
        String categoryName = firstNonBlank(thirdCategory, secondCategory, firstCategory, "未分类");
        List<Long> existing = jdbcTemplate.queryForList("""
                SELECT category_id
                FROM product_category
                WHERE category_name = ? AND deleted = 0
                ORDER BY level DESC, category_id DESC
                LIMIT 1
                """, Long.class, categoryName);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO product_category (parent_id, category_code, category_name, level, sort_order, status)
                    VALUES (0, ?, ?, 1, 999, 1)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, "CAT-" + System.currentTimeMillis());
            ps.setString(2, categoryName);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }

    private Long findIdByName(String table, String idColumn, String nameColumn, String name) {
        if (isBlank(name)) {
            return null;
        }
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT " + idColumn + " FROM " + table + " WHERE " + nameColumn + " = ? AND deleted = 0 AND status = 1 LIMIT 2",
                Long.class,
                name.trim()
        );
        if (ids.size() > 1) throw new IllegalArgumentException("存在重名的启用档案，请先核对厂家或供应商");
        return ids.isEmpty() ? null : ids.get(0);
    }

    private String createPendingApplication(String applicationType, ProductCreateRequest request,
                                            String productCode, String reason) {
        String applicationNo = nextApplicationNo();
        String normalizedType = normalizeApplicationType(applicationType);
        if (!"新品准入".equals(normalizedType)) {
            jdbcTemplate.queryForList("SELECT product_id FROM product WHERE product_code=? AND deleted=0 FOR UPDATE",
                    Long.class, productCode);
            Integer active = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM pending_product_application
                     WHERE product_code = ? AND (approval_status LIKE 'pending_step_%'
                       OR approval_status IN ('pending_initial','pending_final','routing','returned')) FOR UPDATE
                    """, Integer.class, productCode);
            if (active != null && active > 0) {
                throw new IllegalArgumentException("该商品已有进行中的目录申请，请勿重复提交");
            }
        }
        OperatorContext operator = operatorContextProvider.current();
        Long manufacturerId = findIdByName("manufacturer", "manufacturer_id", "manufacturer_name", request.manufacturerName());
        Long supplierId = findIdByName("supplier", "supplier_id", "supplier_name", request.supplierName());
        new com.hospital.spd.licenses.LicenseEligibilityService(jdbcTemplate)
                .requireCatalog(normalizedType, productCode, supplierId, manufacturerId, request.contractCode(),
                        request.registrationNo(), request.registrationExpireDate());
        boolean enableOnly = "信息变更".equals(normalizedType)
                && CatalogApplicationSnapshotService.STATUS_CHANGE_REASON.equals(reason);
        Long categoryId = enableOnly ? jdbcTemplate.queryForObject("""
                SELECT category_id FROM product WHERE product_code = ? AND deleted = 0 FOR SHARE
                """, Long.class, productCode) : ensureCategory(request.firstCategory(), request.secondCategory(), request.thirdCategory());

        jdbcTemplate.update("""
                INSERT INTO pending_product_application (
                  application_no, application_type, supplier_id, product_name, generic_name, alias_name, product_code, spec_model,
                  brand, manufacturer_id, manufacturer_name, category_id, unit, purchase_price, retail_price,
                  min_purchase_qty, purchase_unit, conversion_rate, purchase_package_qty, udi_code, registration_no,
                  registration_expire_date, production_license_no, business_license_no,
                  is_volume_based, is_centralized_procurement, is_domestic, contract_code,
                  first_category, second_category, third_category, is_chargeable, tender_sub_code,
                  qualification_attachment_count, is_high_value, is_cold_chain, is_quota_managed, is_key_monitored,
                  storage_condition, product_snapshot, change_diff, approval_status, submit_by, submit_time
                 ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                  JSON_OBJECT('source','manual','changeReason', ?), JSON_OBJECT('changeReason', ?),
                  ?, ?, NOW())
                """,
                applicationNo,
                normalizedType,
                supplierId,
                request.productName().trim(),
                request.genericName() == null ? null : request.genericName().trim(),
                request.aliasName() == null ? null : request.aliasName().trim(),
                productCode,
                request.specModel().trim(),
                nullIfBlank(request.brand()),
                manufacturerId,
                nullIfBlank(request.manufacturerName()),
                categoryId,
                request.unit().trim(),
                defaultDecimal(request.purchasePrice(), BigDecimal.ZERO),
                request.retailPrice(),
                defaultDecimal(request.minPurchaseQty(), BigDecimal.ONE),
                nullIfBlank(request.purchaseUnit()),
                defaultDecimal(request.conversionRate(), BigDecimal.ONE),
                defaultDecimal(request.purchasePackageQty(), BigDecimal.ONE),
                nullIfBlank(request.udiCode()),
                nullIfBlank(request.registrationNo()),
                toSqlDate(request.registrationExpireDate()),
                nullIfBlank(request.productionLicenseNo()),
                nullIfBlank(request.businessLicenseNo()),
                Boolean.TRUE.equals(request.volumeBased()) ? 1 : 0,
                Boolean.TRUE.equals(request.centralizedProcurement()) ? 1 : 0,
                Boolean.FALSE.equals(request.domestic()) ? 0 : 1,
                nullIfBlank(request.contractCode()),
                nullIfBlank(request.firstCategory()),
                nullIfBlank(request.secondCategory()),
                nullIfBlank(request.thirdCategory()),
                Boolean.FALSE.equals(request.chargeable()) ? 0 : 1,
                nullIfBlank(request.tenderSubCode()),
                0,
                Boolean.TRUE.equals(request.highValue()) ? 1 : 0,
                Boolean.TRUE.equals(request.coldChain()) ? 1 : 0,
                Boolean.TRUE.equals(request.quotaManaged()) ? 1 : 0,
                Boolean.TRUE.equals(request.keyMonitored()) ? 1 : 0,
                nullIfBlank(request.storageCondition()),
                nullIfBlank(reason),
                nullIfBlank(reason),
                catalogApprovalRouteService == null ? "pending_initial" : "routing",
                operator.userId()
        );

        Long applicationId = jdbcTemplate.queryForObject(
                "SELECT application_id FROM pending_product_application WHERE application_no = ?",
                Long.class, applicationNo);
        Integer explicitTargetStatus = reason != null && reason.contains("启停")
                ? ("停用申请".equals(normalizedType) ? 0 : 1) : null;
        CatalogAdditionalFields.saveApplication(jdbcTemplate, applicationNo, request.additionalFields(), normalizedType);
        snapshotService.write(applicationId, normalizedType, reason, explicitTargetStatus, enableOnly);
        if (catalogApprovalRouteService != null) {
            String status = catalogApprovalRouteService.snapshotRoute(
                    applicationId, 1, normalizedType, operator.deptId());
            jdbcTemplate.update("UPDATE pending_product_application SET approval_status = ? WHERE application_id = ?",
                    status, applicationId);
        }
        auditLogService.record("pending_product_application", "submit", applicationId, applicationNo, reason);

        return applicationNo;
    }

    private String nextApplicationNo() {
        return documentNumberService.next(DocumentKind.PENDING_PRODUCT_APPLICATION);
    }

    private static void appendVendorKeyword(StringBuilder sql, List<Object> args, String value) {
        if (isBlank(value)) {
            return;
        }
        String like = "%" + value.trim() + "%";
        sql.append(" AND (m.manufacturer_name LIKE ? OR s.supplier_name LIKE ?)");
        args.add(like);
        args.add(like);
    }

    private static String normalizeApplicationType(String value) {
        if (isBlank(value)) {
            return "新品准入";
        }
        return switch (value.trim()) {
            case "new" -> "新品准入";
            case "change" -> "信息变更";
            case "qualification" -> "资质更新";
            case "price" -> "价格调整";
            case "disable" -> "停用申请";
            case "新品准入", "信息变更", "资质更新", "价格调整", "停用申请" -> value.trim();
            default -> throw new IllegalArgumentException("不支持的申请类型");
        };
    }

    private ProductCreateRequest toRequest(ProductDetail detail) {
        return new ProductCreateRequest(
                detail.productCode(),
                detail.productName(),
                detail.specModel(),
                cleanFallback(detail.brand()),
                cleanFallback(detail.manufacturerName()),
                cleanFallback(detail.supplierName()),
                detail.unit(),
                detail.purchasePrice(),
                detail.retailPrice(),
                detail.minPurchaseQty(),
                cleanFallback(detail.purchaseUnit()),
                detail.conversionRate(),
                detail.purchasePackageQty(),
                cleanFallback(detail.udiCode()),
                cleanFallback(detail.registrationNo()),
                cleanFallback(detail.registrationExpireDate()),
                cleanFallback(detail.productionLicenseNo()),
                cleanFallback(detail.businessLicenseNo()),
                detail.volumeBased(),
                detail.centralizedProcurement(),
                detail.domestic(),
                cleanFallback(detail.contractCode()),
                cleanFallback(detail.firstCategory()),
                cleanFallback(detail.secondCategory()),
                cleanFallback(detail.thirdCategory()),
                detail.chargeable(),
                cleanFallback(detail.tenderSubCode()),
                detail.highValue(),
                detail.coldChain(),
                detail.quotaManaged(),
                detail.keyMonitored(),
                cleanFallback(detail.storageCondition()), detail.genericName(), detail.aliasName()
        );
    }

    private ProductCreateRequest mergeBatchUpdate(ProductDetail detail, ProductBatchUpdateRequest request) {
        ProductCreateRequest base = toRequest(detail);
        return new ProductCreateRequest(
                base.productCode(),
                base.productName(),
                base.specModel(),
                base.brand(),
                base.manufacturerName(),
                base.supplierName(),
                prefer(request.unit(), base.unit()),
                request.purchasePrice() == null ? base.purchasePrice() : request.purchasePrice(),
                base.retailPrice(),
                base.minPurchaseQty(),
                base.purchaseUnit(),
                base.conversionRate(),
                base.purchasePackageQty(),
                base.udiCode(),
                prefer(request.registrationNo(), base.registrationNo()),
                base.registrationExpireDate(),
                base.productionLicenseNo(),
                base.businessLicenseNo(),
                parseYesNo(request.volumeBased(), base.volumeBased()),
                base.centralizedProcurement(),
                parseYesNo(request.domestic(), base.domestic()),
                prefer(request.contractCode(), base.contractCode()),
                prefer(request.firstCategory(), base.firstCategory()),
                prefer(request.secondCategory(), base.secondCategory()),
                prefer(request.thirdCategory(), base.thirdCategory()),
                parseYesNo(request.chargeable(), base.chargeable()),
                base.tenderSubCode(),
                base.highValue(),
                base.coldChain(),
                base.quotaManaged(),
                base.keyMonitored(),
                base.storageCondition(), base.genericName(), base.aliasName()
        );
    }

    private boolean hasBatchChange(ProductBatchUpdateRequest request) {
        return !isBlank(request.volumeBased()) || !isBlank(request.domestic()) || request.purchasePrice() != null ||
                !isBlank(request.unit()) || !isBlank(request.registrationNo()) || !isBlank(request.contractCode()) ||
                !isBlank(request.firstCategory()) || !isBlank(request.secondCategory()) ||
                !isBlank(request.thirdCategory()) || !isBlank(request.chargeable());
    }

    private void assertInformationChangeHasDifference(ProductDetail current, ProductCreateRequest request) {
        if (!hasInformationChangeDifference(current, request)) {
            throw new IllegalArgumentException("未检测到与医院目录当前数据的差异，不需要提交信息变更审批");
        }
    }

    private boolean hasInformationChangeDifference(ProductDetail current, ProductCreateRequest request) {
        return differentText(current.productName(), request.productName()) ||
                hasAdditionalFieldDifference(current, request) ||
                differentText(current.specModel(), request.specModel()) ||
                differentText(current.brand(), request.brand()) ||
                differentText(current.manufacturerName(), request.manufacturerName()) ||
                differentText(current.supplierName(), request.supplierName()) ||
                differentText(current.unit(), request.unit()) ||
                differentDecimal(current.purchasePrice(), request.purchasePrice()) ||
                differentDecimal(current.retailPrice(), request.retailPrice()) ||
                differentDecimal(current.minPurchaseQty(), request.minPurchaseQty()) ||
                differentText(current.purchaseUnit(), request.purchaseUnit()) ||
                differentDecimal(current.conversionRate(), request.conversionRate()) ||
                differentDecimal(current.purchasePackageQty(), request.purchasePackageQty()) ||
                differentText(current.udiCode(), request.udiCode()) ||
                differentText(current.registrationNo(), request.registrationNo()) ||
                differentText(current.registrationExpireDate(), request.registrationExpireDate()) ||
                differentText(current.productionLicenseNo(), request.productionLicenseNo()) ||
                differentText(current.businessLicenseNo(), request.businessLicenseNo()) ||
                current.volumeBased() != request.volumeBased() ||
                current.centralizedProcurement() != request.centralizedProcurement() ||
                current.domestic() != request.domestic() ||
                differentText(current.contractCode(), request.contractCode()) ||
                differentText(current.firstCategory(), request.firstCategory()) ||
                differentText(current.secondCategory(), request.secondCategory()) ||
                differentText(current.thirdCategory(), request.thirdCategory()) ||
                current.chargeable() != request.chargeable() ||
                differentText(current.tenderSubCode(), request.tenderSubCode()) ||
                current.highValue() != request.highValue() ||
                current.coldChain() != request.coldChain() ||
                current.quotaManaged() != request.quotaManaged() ||
                current.keyMonitored() != request.keyMonitored() ||
                differentText(current.storageCondition(), request.storageCondition());
    }

    private String classifyApplication(ProductDetail current, ProductCreateRequest request) {
        if (hasAdditionalFieldDifference(current, request)) return "信息变更";
        if (differentDecimal(current.purchasePrice(), request.purchasePrice())) return "价格调整";
        boolean qualificationChanged = differentText(current.registrationNo(), request.registrationNo())
                || differentText(current.registrationExpireDate(), request.registrationExpireDate())
                || differentText(current.productionLicenseNo(), request.productionLicenseNo())
                || differentText(current.businessLicenseNo(), request.businessLicenseNo());
        return qualificationChanged && !hasNonQualificationDifference(current, request)
                ? "资质更新" : "信息变更";
    }

    private boolean hasAdditionalFieldDifference(ProductDetail current, ProductCreateRequest request) {
        return (request.genericName() != null && differentText(current.genericName(), request.genericName()))
                || (request.aliasName() != null && differentText(current.aliasName(), request.aliasName()))
                || CatalogAdditionalFields.hasDifference(current.additionalFields(), request.additionalFields());
    }

    private boolean hasNonQualificationDifference(ProductDetail current, ProductCreateRequest request) {
        return differentText(current.productName(), request.productName())
                || differentText(current.specModel(), request.specModel())
                || differentText(current.brand(), request.brand())
                || differentText(current.manufacturerName(), request.manufacturerName())
                || differentText(current.supplierName(), request.supplierName())
                || differentText(current.unit(), request.unit())
                || differentDecimal(current.retailPrice(), request.retailPrice())
                || differentDecimal(current.minPurchaseQty(), request.minPurchaseQty())
                || differentText(current.purchaseUnit(), request.purchaseUnit())
                || differentDecimal(current.conversionRate(), request.conversionRate())
                || differentDecimal(current.purchasePackageQty(), request.purchasePackageQty())
                || differentText(current.udiCode(), request.udiCode())
                || current.volumeBased() != request.volumeBased()
                || current.centralizedProcurement() != request.centralizedProcurement()
                || current.domestic() != request.domestic()
                || differentText(current.contractCode(), request.contractCode())
                || differentText(current.firstCategory(), request.firstCategory())
                || differentText(current.secondCategory(), request.secondCategory())
                || differentText(current.thirdCategory(), request.thirdCategory())
                || current.chargeable() != request.chargeable()
                || differentText(current.tenderSubCode(), request.tenderSubCode())
                || current.highValue() != request.highValue()
                || current.coldChain() != request.coldChain()
                || current.quotaManaged() != request.quotaManaged()
                || current.keyMonitored() != request.keyMonitored()
                || differentText(current.storageCondition(), request.storageCondition());
    }

    private static boolean differentText(String before, String after) {
        return !Objects.equals(normalizeText(before), normalizeText(after));
    }

    private static String normalizeText(String value) {
        if (value == null || value.isBlank() || "-".equals(value.trim())) {
            return "";
        }
        return value.trim();
    }

    private static boolean differentDecimal(BigDecimal before, BigDecimal after) {
        BigDecimal left = before == null ? BigDecimal.ZERO : before;
        BigDecimal right = after == null ? BigDecimal.ZERO : after;
        return left.compareTo(right) != 0;
    }

    private boolean differs(String productCode, String column, BigDecimal nextValue) {
        List<BigDecimal> values = jdbcTemplate.queryForList(
                "SELECT " + column + " FROM product WHERE product_code = ? AND deleted = 0 LIMIT 1",
                BigDecimal.class,
                productCode
        );
        return values.isEmpty() || values.get(0) == null || values.get(0).compareTo(nextValue) != 0;
    }

    private static int estimateAttachmentCount(ProductCreateRequest request) {
        int count = 0;
        if (!isBlank(request.registrationNo())) {
            count++;
        }
        if (!isBlank(request.productionLicenseNo())) {
            count++;
        }
        if (!isBlank(request.businessLicenseNo())) {
            count++;
        }
        return count;
    }

    private static void validateQuotaEligibility(boolean highValue, boolean coldChain, boolean quotaManaged) {
        if (quotaManaged && (highValue || coldChain)) {
            throw new IllegalArgumentException("高值耗材或冷链耗材不能设置为定数管理");
        }
    }
}
