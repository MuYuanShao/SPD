package com.hospital.spd.licenses;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.Map;
import java.util.stream.Collectors;

/** Checks current linked licenses when admitting products or committing new purchases; never changes historical documents. */
@Service
public class LicenseEligibilityService {
    private final JdbcTemplate jdbc;
    public LicenseEligibilityService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void requireEligible(String productCode, Long supplierId, Long manufacturerId, String contractCode, String registrationExpiry) {
        requireCandidateRegistration(registrationExpiry);
        requireEligible(productCode, supplierId, manufacturerId, contractCode);
    }

    public void requireCandidateRegistration(String expiry) {
        if (expiry == null || expiry.isBlank()) return;
        java.time.LocalDate date;
        try { date = java.time.LocalDate.parse(expiry.trim()); }
        catch (java.time.format.DateTimeParseException error) { throw new IllegalArgumentException("注册证有效期格式不正确"); }
        if (date.isBefore(java.time.LocalDate.now())) throw new IllegalArgumentException("注册证已过期，不能提交或通过新品准入，请更新有效期");
    }

    public void requireEligible(String productCode, Long supplierId, Long manufacturerId, String contractCode) {
        new com.hospital.spd.integration.McpLicenseLifecycleService(jdbc).requireEligible(productCode);
        var blocked = jdbc.queryForList("""
                SELECT l.license_id AS licenseId, l.license_name AS licenseName, l.license_no AS licenseNo,
                       l.expire_date AS expireDate
                  FROM license_document l
                 WHERE l.deleted=0 AND (l.status=0 OR l.expire_date < CURRENT_DATE OR l.issue_date > CURRENT_DATE)
                   AND (l.license_type <> 'contract' OR l.license_no = ?)
                   AND (
                     (COALESCE(NULLIF(l.owner_type,''),l.license_type)='product' AND
                       (l.owner_id=(SELECT product_id FROM product WHERE product_code=? AND deleted=0 LIMIT 1)
                        OR (l.owner_id IS NULL AND l.owner_code=?)))
                     OR (COALESCE(NULLIF(l.owner_type,''),l.license_type)='supplier' AND
                       (l.owner_id=? OR (l.owner_id IS NULL AND l.owner_code=(SELECT supplier_code FROM supplier WHERE supplier_id=?))))
                     OR (COALESCE(NULLIF(l.owner_type,''),l.license_type)='manufacturer' AND
                       (l.owner_id=? OR (l.owner_id IS NULL AND l.owner_code=(SELECT manufacturer_code FROM manufacturer WHERE manufacturer_id=?))))
                   )
                 ORDER BY l.license_id
                """, contractCode, productCode, productCode, supplierId, supplierId, manufacturerId, manufacturerId);
        if (!blocked.isEmpty()) {
            String names = blocked.stream().map(row -> String.valueOf(row.get("licenseName"))).collect(Collectors.joining("、"));
            throw new IllegalArgumentException("关联证照已过期、失效或尚未生效，不能提交新准入或采购：" + names + "。请在证照管理续证后重试");
        }
    }

    public void requirePurchaseOrder(String orderNo) {
        var products = jdbc.queryForList("""
                SELECT p.product_code AS productCode, po.supplier_id AS supplierId,
                       p.manufacturer_id AS manufacturerId, p.contract_code AS contractCode
                  FROM purchase_order po JOIN purchase_order_item i ON i.purchase_order_id=po.purchase_order_id
                  JOIN product p ON p.product_id=i.product_id WHERE po.order_no=?
                """, orderNo);
        for (var row : products) check(row);
    }

    public void requireCatalog(String type, String code, Long supplier, Long manufacturer,
                               String contract, String registration, String expiry) {
        if (!java.util.Set.of("新品准入", "信息变更", "资质更新").contains(type)) return;
        if (registration == null || registration.isBlank() || "-".equals(registration.trim())) {
            throw new IllegalArgumentException("请填写商品注册证号");
        }
        if (expiry == null || expiry.isBlank() || "-".equals(expiry.trim())) {
            throw new IllegalArgumentException("请填写注册证有效期");
        }
        requireCandidateRegistration(expiry);
        if (!"资质更新".equals(type)) {
            if (manufacturer == null || supplier == null) {
                throw new IllegalArgumentException("请选择已启用的生产厂家和供应商档案");
            }
            if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM manufacturer m JOIN supplier s ON s.supplier_id=?
                                   WHERE m.manufacturer_id=? AND m.deleted=0 AND m.status=1
                                     AND s.deleted=0 AND s.status=1)
                    """, Boolean.class, supplier, manufacturer))) {
                throw new IllegalArgumentException("生产厂家或供应商不存在、已停用或已删除");
            }
        }
        requireEligible(code, supplier, manufacturer, contract);
    }

    public void requireAdmission(String applicationNo) {
        var applications = jdbc.queryForList("""
                SELECT application_type AS applicationType,product_code AS productCode,supplier_id AS supplierId,
                       manufacturer_id AS manufacturerId,contract_code AS contractCode,registration_no AS registrationNo,
                       registration_expire_date AS registrationExpiry
                  FROM pending_product_application WHERE application_no=?
                """, applicationNo);
        if (applications.size() != 1) throw new IllegalArgumentException("未找到唯一的目录申请");
        var row = applications.get(0);
        String type = (String) row.get("applicationType");
        if ("价格调整".equals(type)) return;
        new com.hospital.spd.integration.McpLicenseLifecycleService(jdbc).requireAdmission(applicationNo);
        requireCatalog(type, (String) row.get("productCode"), number(row.get("supplierId")),
                number(row.get("manufacturerId")), (String) row.get("contractCode"),
                (String) row.get("registrationNo"), java.util.Objects.toString(row.get("registrationExpiry"), ""));
    }

    public void requireReactivation(String code) {
        var row = jdbc.queryForMap("""
                SELECT supplier_id,manufacturer_id,contract_code,registration_no,registration_expire_date
                  FROM product WHERE product_code=? AND deleted=0 AND status=0 FOR UPDATE
                """, code);
        requireCatalog("信息变更", code, number(row.get("supplier_id")), number(row.get("manufacturer_id")),
                (String) row.get("contract_code"), (String) row.get("registration_no"),
                java.util.Objects.toString(row.get("registration_expire_date"), ""));
    }

    private void check(Map<String, Object> row) {
        requireEligible((String) row.get("productCode"), number(row.get("supplierId")), number(row.get("manufacturerId")), (String) row.get("contractCode"));
    }
    private static Long number(Object value) { return value instanceof Number number ? number.longValue() : null; }
}
