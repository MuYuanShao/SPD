package com.hospital.spd.masterdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.spd.masterdata.PendingProductChangeItem;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static com.hospital.spd.common.SqlHelper.isBlank;
import static com.hospital.spd.masterdata.service.ProductApprovalValues.addChange;
import static com.hospital.spd.masterdata.service.ProductApprovalValues.boolLabel;

final class ProductApprovalChangeItems {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    ProductApprovalChangeItems(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    String summary(ResultSet application) throws SQLException {
        List<PendingProductChangeItem> items = load(application, false);
        if (items.isEmpty()) return "";
        return String.join("、", items.stream().limit(3).map(PendingProductChangeItem::fieldName).toList())
                + "，共 " + items.size() + " 项变更";
    }

    List<PendingProductChangeItem> load(ResultSet application) throws SQLException {
        return load(application, true);
    }

    private List<PendingProductChangeItem> load(ResultSet application, boolean resolveNames) throws SQLException {
        String type = application.getString("application_type");
        if ("新品准入".equals(type)) return List.of();
        String immutableDiff = application.getString("change_diff");
        if (!isBlank(immutableDiff)) {
            try {
                JsonNode root = objectMapper.readTree(immutableDiff);
                JsonNode items = root.path("items");
                if (items.isArray()) {
                    List<PendingProductChangeItem> result = new ArrayList<>();
                    for (JsonNode item : items) {
                        String key = item.path("fieldKey").asText();
                        if (!CatalogApplicationSnapshotService.includesField(type, key)) continue;
                        String before = item.path("beforeValue").asText("");
                        String after = item.path("afterValue").asText("");
                        if (root.path("displayVersion").asInt() < 2) {
                            if (before.equals(after)) continue;
                            before = legacyDisplay(key, before, resolveNames);
                            after = legacyDisplay(key, after, resolveNames);
                            if (!key.endsWith("_id") && before.equals(after)) continue;
                        }
                        result.add(new PendingProductChangeItem(item.path("fieldName").asText("-"), before, after));
                    }
                    return result;
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                // Legacy rows may contain partial JSON; use the compatibility comparison below.
            }
        }

        List<PendingProductChangeItem> changes = new ArrayList<>();
        if (application.getObject("original_product_id") == null) return changes;
        if ("停用申请".equals(type)) {
            addChange(changes, "启停状态", application.getInt("original_status") == 1 ? "启用" : "停用", "停用");
            return changes;
        }
        for (var field : CatalogApplicationSnapshotService.fieldLabels().entrySet()) {
            String key = field.getKey();
            if (!CatalogApplicationSnapshotService.includesField(type, key)) continue;
            Object before = application.getObject("original_" + key);
            Object after = application.getObject(key);
            if (ProductApprovalValues.displayValue(before).equals(ProductApprovalValues.displayValue(after))) continue;
            if (key.startsWith("is_")) {
                before = boolLabel(before);
                after = boolLabel(after);
            } else if (key.endsWith("_id")) {
                String name = key.replace("_id", "_name");
                before = application.getString("original_" + name);
                after = application.getString(name);
            }
            changes.add(new PendingProductChangeItem(field.getValue(), ProductApprovalValues.displayValue(before),
                    ProductApprovalValues.displayValue(after)));
        }
        return changes;
    }

    // product_code is unique. Joining the baseline keeps legacy pages to a single data query.
    static final String ORIGINAL_COLUMNS = CatalogApplicationSnapshotService.fieldLabels().keySet().stream()
            .map(key -> "original." + key + " AS original_" + key)
            .collect(java.util.stream.Collectors.joining(", ")) + """
                , original.product_id AS original_product_id, original.status AS original_status,
                om.manufacturer_name AS original_manufacturer_name, os.supplier_name AS original_supplier_name,
                oc.category_name AS original_category_name, ac.category_name, a.category_id, a.manufacturer_id, a.supplier_id
                """;
    static final String ORIGINAL_JOINS = """
            LEFT JOIN product original ON original.product_code = a.product_code AND original.deleted = 0
            LEFT JOIN manufacturer om ON om.manufacturer_id = original.manufacturer_id
            LEFT JOIN supplier os ON os.supplier_id = original.supplier_id
            LEFT JOIN product_category oc ON oc.category_id = original.category_id
            LEFT JOIN product_category ac ON ac.category_id = a.category_id
            """;

    private String legacyDisplay(String key, String value, boolean resolveNames) {
        if (value.isBlank()) return "（空）";
        if (key.startsWith("is_")) return "1".equals(value) || "true".equalsIgnoreCase(value) ? "是" : "否";
        String lookup = switch (key) {
            case "supplier_id" -> "SELECT supplier_name FROM supplier WHERE supplier_id = ?";
            case "manufacturer_id" -> "SELECT manufacturer_name FROM manufacturer WHERE manufacturer_id = ?";
            case "category_id" -> "SELECT category_name FROM product_category WHERE category_id = ?";
            default -> null;
        };
        if (resolveNames && lookup != null) {
            List<String> names = jdbcTemplate.queryForList(lookup, String.class, value);
            return names.isEmpty() ? value : names.get(0);
        }
        if (List.of("purchase_price", "retail_price", "min_purchase_qty", "conversion_rate", "purchase_package_qty").contains(key)) {
            try {
                return new java.math.BigDecimal(value).stripTrailingZeros().toPlainString();
            } catch (NumberFormatException ignored) {
                return value;
            }
        }
        return value;
    }
}
