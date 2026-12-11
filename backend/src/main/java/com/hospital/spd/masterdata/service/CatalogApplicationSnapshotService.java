package com.hospital.spd.masterdata.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.hospital.spd.masterdata.PendingProductApplicationDetail;
import com.hospital.spd.masterdata.PendingProductApplicationRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Writes immutable server-side catalog snapshots and field-level changes at submission time. */
@Service
public class CatalogApplicationSnapshotService {
    static final String STATUS_CHANGE_REASON = "医院目录启停提交审批";
    private static final Map<String, String> FIELDS = new LinkedHashMap<>();
    static {
        FIELDS.put("product_name", "商品名称");
        FIELDS.put("generic_name", "商品通用名"); FIELDS.put("alias_name", "商品别名"); FIELDS.put("spec_model", "规格型号");
        FIELDS.put("brand", "品牌"); FIELDS.put("manufacturer_id", "生产厂家");
        FIELDS.put("supplier_id", "供应商"); FIELDS.put("category_id", "商品分类");
        FIELDS.put("unit", "单位"); FIELDS.put("purchase_price", "采购价");
        FIELDS.put("retail_price", "零售价"); FIELDS.put("min_purchase_qty", "最小采购量");
        FIELDS.put("purchase_unit", "采购单位"); FIELDS.put("conversion_rate", "中包装数量");
        FIELDS.put("purchase_package_qty", "采购包装数量"); FIELDS.put("udi_code", "UDI编码");
        FIELDS.put("registration_no", "注册证号"); FIELDS.put("registration_expire_date", "注册证有效期");
        FIELDS.put("production_license_no", "生产许可证号"); FIELDS.put("business_license_no", "经营许可证号");
        FIELDS.put("is_volume_based", "是否带量"); FIELDS.put("is_centralized_procurement", "是否集采");
        FIELDS.put("is_domestic", "是否国产"); FIELDS.put("contract_code", "合同编码");
        FIELDS.put("first_category", "一级分类"); FIELDS.put("second_category", "二级分类");
        FIELDS.put("third_category", "三级分类"); FIELDS.put("is_chargeable", "是否收费");
        FIELDS.put("tender_sub_code", "招采子编码"); FIELDS.put("is_high_value", "是否高值耗材");
        FIELDS.put("is_cold_chain", "是否冷链"); FIELDS.put("is_quota_managed", "是否定数管理");
        FIELDS.put("is_key_monitored", "重点监控"); FIELDS.put("storage_condition", "储存条件");
    }

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public CatalogApplicationSnapshotService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public void write(Long applicationId, String applicationType, String reason, Integer explicitTargetStatus) {
        write(applicationId, applicationType, reason, explicitTargetStatus, false);
    }

    void write(Long applicationId, String applicationType, String reason, Integer explicitTargetStatus, boolean statusOnly) {
        write(applicationId, applicationType, reason, explicitTargetStatus, statusOnly, false);
    }

    void updateAfterEdit(Long applicationId, String applicationType, String reason, Integer targetStatus) {
        write(applicationId, applicationType, reason, targetStatus, false, true);
    }

    private void write(Long applicationId, String applicationType, String reason, Integer explicitTargetStatus,
                       boolean statusOnly, boolean preserveBaseline) {
        Map<String, Object> application = jdbcTemplate.queryForMap(
                "SELECT * FROM pending_product_application WHERE application_id = ?", applicationId);
        Map<String, Object> saved = snapshot(application.get("product_snapshot"));
        Map<String, Object> old;
        if (preserveBaseline && saved.get("before") instanceof Map<?, ?> before
                && Objects.equals(saved.get("productCode"), application.get("product_code"))) {
            old = new LinkedHashMap<>();
            before.forEach((key, value) -> old.put(key.toString(), value));
            if (old.get("registration_expire_date") instanceof Number epoch) {
                old.put("registration_expire_date", new java.sql.Date(epoch.longValue()).toString());
            }
        } else {
            List<Map<String, Object>> products = jdbcTemplate.queryForList("""
                    SELECT p.*, m.manufacturer_name, s.supplier_name, c.category_name
                      FROM product p
                      LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                      LEFT JOIN supplier s ON s.supplier_id = p.supplier_id
                      LEFT JOIN product_category c ON c.category_id = p.category_id
                     WHERE p.product_code = ? AND p.deleted = 0 ORDER BY p.product_id DESC LIMIT 1
                    """, application.get("product_code"));
            old = products.isEmpty() ? Map.of() : new LinkedHashMap<>(products.get(0));
            if (old.get("registration_expire_date") != null) {
                old.put("registration_expire_date", old.get("registration_expire_date").toString());
            }
        }
        Integer originalStatus = number(old.get("status"));
        Integer previousTarget = preserveBaseline ? number(saved.get("targetStatus")) : null;
        int targetStatus = explicitTargetStatus != null ? explicitTargetStatus
                : "停用申请".equals(applicationType) ? 0 : previousTarget != null ? previousTarget
                : originalStatus == null ? 1 : originalStatus;
        List<Map<String, Object>> items = new ArrayList<>();
        if (!old.isEmpty()) {
            if (!statusOnly) FIELDS.forEach((key, label) -> {
                if (!includesField(applicationType, key)) return;
                Object before = old.get(key);
                Object after = application.get(key);
                if (after == null && ("generic_name".equals(key) || "alias_name".equals(key))) return;
                if (!equalValue(before, after)) {
                    items.add(Map.of("fieldKey", key, "fieldName", label,
                            "beforeValue", fieldDisplay(key, old), "afterValue", fieldDisplay(key, application)));
                }
            });
            if (!statusOnly && "信息变更".equals(applicationType)) {
                CatalogAdditionalFields.addChanges(items, old.get("additional_fields"), application.get("additional_fields"));
            }
            if (includesField(applicationType, "status") && !Objects.equals(originalStatus, targetStatus)) {
                items.add(Map.of("fieldKey", "status", "fieldName", "启停状态",
                        "beforeValue", originalStatus != null && originalStatus == 1 ? "启用" : "停用",
                        "afterValue", targetStatus == 1 ? "启用" : "停用"));
            }
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("source", old.isEmpty() ? "new" : "hospital");
        snapshot.put("productId", old.get("product_id"));
        snapshot.put("productCode", application.get("product_code"));
        snapshot.put("productName", old.get("product_name"));
        if (old.containsKey("generic_name")) snapshot.put("genericName", old.get("generic_name"));
        if (old.containsKey("alias_name")) snapshot.put("aliasName", old.get("alias_name"));
        snapshot.put("specModel", old.get("spec_model"));
        snapshot.put("unit", old.get("unit"));
        snapshot.put("purchasePrice", old.get("purchase_price"));
        snapshot.put("categoryId", old.get("category_id"));
        snapshot.put("status", originalStatus);
        snapshot.put("targetStatus", targetStatus);
        if (statusOnly) snapshot.put("statusOnly", true);
        snapshot.put("before", old);
        Map<String, Object> diff = new LinkedHashMap<>();
        Map<String, Object> previousDiff = preserveBaseline ? snapshot(application.get("change_diff")) : Map.of();
        if (preserveBaseline && (!saved.containsKey("before") || Boolean.TRUE.equals(previousDiff.get("legacyBaseline")))) {
            diff.put("legacyBaseline", true);
        }
        diff.put("displayVersion", 2);
        diff.put("changeReason", reason == null ? previousDiff.get("changeReason") : reason);
        diff.put("items", items);
        jdbcTemplate.update("""
                UPDATE pending_product_application
                   SET product_snapshot = CAST(? AS JSON), change_diff = CAST(? AS JSON)
                 WHERE application_id = ?
                """, json(snapshot), json(diff), applicationId);
    }

    boolean isEnableOnly(String applicationNo) {
        return !jdbcTemplate.queryForList("""
                SELECT application_id FROM pending_product_application
                 WHERE application_no = ? AND application_type = '信息变更'
                   AND JSON_UNQUOTE(JSON_EXTRACT(product_snapshot, '$.targetStatus')) = '1'
                   AND (JSON_UNQUOTE(JSON_EXTRACT(product_snapshot, '$.statusOnly')) = 'true'
                        OR JSON_UNQUOTE(JSON_EXTRACT(change_diff, '$.changeReason')) = ?)
                """, Long.class, applicationNo, STATUS_CHANGE_REASON).isEmpty();
    }

    private String json(Object value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (JsonProcessingException exception) { throw new IllegalStateException("目录快照序列化失败", exception); }
    }
    private Map<String, Object> snapshot(Object json) {
        if (json == null) return Map.of();
        try {
            return objectMapper.readerFor(new TypeReference<Map<String, Object>>() {})
                    .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(json.toString());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法读取目录原始快照", exception);
        }
    }

    static final List<String> PRICE_FIELDS = List.of("purchase_price", "retail_price");
    static final List<String> LICENSE_FIELDS = List.of("registration_no", "registration_expire_date",
            "production_license_no", "business_license_no");

    static List<String> restrictedFields(String type) {
        return switch (type) {
            case "价格调整" -> PRICE_FIELDS;
            case "资质更新" -> LICENSE_FIELDS;
            default -> List.of();
        };
    }

    static Map<String, String> fieldLabels() {
        return java.util.Collections.unmodifiableMap(FIELDS);
    }

    static boolean includesField(String type, String key) {
        if ("信息变更".equals(type)) return true;
        if ("停用申请".equals(type)) return "status".equals(key);
        return restrictedFields(type).contains(key);
    }

    void validateEdit(PendingProductApplicationDetail original,
                      PendingProductApplicationRequest request, String type) {
        if (!original.applicationType().equals(type)) throw new IllegalArgumentException("审批期间不能更改申请类型");
        if (restrictedFields(type).isEmpty() && !"停用申请".equals(type)) return;
        Map<String, Object> before = objectMapper.convertValue(original, new TypeReference<>() {});
        Map<String, Object> submitted = objectMapper.convertValue(request, new TypeReference<>() {});
        for (var field : submitted.entrySet()) {
            String name = field.getKey();
            if (List.of("changeReason", "qualificationAttachmentCount", "applicationType").contains(name)) continue;
            if ("additionalFields".equals(name)) {
                if (CatalogAdditionalFields.hasDifference(original.additionalFields(), request.additionalFields())) {
                    throw new IllegalArgumentException(type + "不能修改商品扩展字段");
                }
                continue;
            }
            if (field.getValue() == null && List.of("genericName", "aliasName").contains(name)) continue;
            String column = PropertyNamingStrategies.SnakeCaseStrategy.INSTANCE.translate(name);
            if (restrictedFields(type).contains(column)) continue;
            Object previous = before.get(name);
            if ("registrationExpireDate".equals(name) && "-".equals(previous)) previous = null;
            if (!equalValue(previous, field.getValue())) {
                throw new IllegalArgumentException(type + "不能修改本申请类型以外的商品字段");
            }
        }
    }

    private String fieldDisplay(String key, Map<String, Object> row) {
        Object value = row.get(key);
        if (value == null || value.toString().isBlank()) return "（空）";
        if (key.startsWith("is_")) return ProductApprovalValues.boolLabel(value);
        String nameKey = switch (key) {
            case "manufacturer_id" -> "manufacturer_name";
            case "supplier_id" -> "supplier_name";
            case "category_id" -> "category_name";
            default -> null;
        };
        if (nameKey != null) {
            if (row.get(nameKey) != null && !row.get(nameKey).toString().isBlank()) return row.get(nameKey).toString();
            String table = "category_id".equals(key) ? "product_category" : key.substring(0, key.length() - 3);
            List<String> names = jdbcTemplate.queryForList("SELECT " + nameKey + " FROM " + table + " WHERE " + key + " = ?", String.class, value);
            if (!names.isEmpty()) return names.get(0);
        }
        if (value instanceof BigDecimal decimal) return decimal.toPlainString();
        return ProductApprovalValues.displayValue(value);
    }

    private static boolean equalValue(Object left, Object right) {
        if (left instanceof Number a && right instanceof Number b) {
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
        }
        return Objects.toString(left, "").trim().equals(Objects.toString(right, "").trim());
    }
    private static Integer number(Object value) {
        if (value instanceof Boolean flag) return flag ? 1 : 0;
        return value instanceof Number number ? number.intValue() : null;
    }
}
