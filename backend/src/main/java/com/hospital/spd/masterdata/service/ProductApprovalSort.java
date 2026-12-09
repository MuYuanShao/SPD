package com.hospital.spd.masterdata.service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** SQL ordering for the approval directory and its export. */
final class ProductApprovalSort {
    static final String APPLICANT = "COALESCE(NULLIF(submitter.real_name, ''), NULLIF(submitter.username, ''), CONCAT('申请人', a.submit_by))";

    private static final String PENDING = "(a.approval_status LIKE 'pending_step_%' OR a.approval_status IN ('pending_initial', 'pending_final'))";
    private static final String STEP_ORDER = """
            CASE WHEN %s THEN COALESCE(
              (SELECT MIN(r.route_order) FROM pending_product_approval_route_step r
                WHERE r.application_id = a.application_id AND r.approval_round = a.approval_round
                  AND r.route_status = 'pending'),
              CASE a.approval_status WHEN 'pending_initial' THEN 1 WHEN 'pending_final' THEN 2
                ELSE CAST(SUBSTRING_INDEX(a.approval_status, '_', -1) AS UNSIGNED) END)
            END
            """.formatted(PENDING).strip();
    private static final Map<String, List<String>> FIELDS = Map.ofEntries(
            Map.entry("no", text("a.application_no")),
            Map.entry("product", List.of(nullableText("a.product_name"), nullableText("a.spec_model"))),
            Map.entry("genericName", text("a.generic_name")),
            Map.entry("aliasName", text("a.alias_name")),
            Map.entry("type", List.of("NULLIF(FIELD(a.application_type, '新品准入', '信息变更', '资质更新', '价格调整', '停用申请'), 0)")),
            Map.entry("applicant", List.of(APPLICANT)),
            Map.entry("time", List.of("a.submit_time")),
            Map.entry("createTime", List.of("a.create_time")),
            Map.entry("updateTime", List.of("a.update_time")),
            Map.entry("productCode", text("a.product_code")),
            Map.entry("supplier", text("COALESCE(s.supplier_name, a.supplier_name)")),
            Map.entry("manufacturer", text("a.manufacturer_name")),
            Map.entry("registrationNo", text("a.registration_no")),
            Map.entry("contractCode", text("a.contract_code")),
            Map.entry("firstCategory", text("a.first_category")),
            Map.entry("secondCategory", text("a.second_category")),
            Map.entry("thirdCategory", text("a.third_category")),
            Map.entry("volumeBased", List.of("a.is_volume_based")),
            Map.entry("centralized", List.of("a.is_centralized_procurement")),
            Map.entry("domestic", List.of("a.is_domestic")),
            Map.entry("chargeable", List.of("a.is_chargeable")),
            Map.entry("keyMonitored", List.of("a.is_key_monitored")),
            Map.entry("purchasePrice", List.of("a.purchase_price")),
            Map.entry("udiCode", text("a.udi_code")),
            Map.entry("risk", List.of("CASE WHEN a.approval_status = 'pending_initial' THEN 3 "
                    + "WHEN a.is_key_monitored = 1 THEN 2 ELSE 1 END",
                    "CASE WHEN a.approval_status = 'pending_initial' THEN 2 ELSE 1 END")),
            Map.entry("wait", List.of(STEP_ORDER, "CASE WHEN " + PENDING + " THEN TIMESTAMPDIFF(SECOND, a.submit_time, NOW()) END")),
            Map.entry("changeSummary", List.of("NULLIF((" + changeCount() + "), 0)"))
    );

    private ProductApprovalSort() {
    }

    static String orderBy(String field, String direction) {
        List<String> expressions = field == null ? null : FIELDS.get(field);
        if (expressions == null || !List.of("asc", "desc").contains(direction == null ? "" : direction)) {
            return "a.submit_time DESC, a.application_id DESC";
        }
        String sqlDirection = "asc".equals(direction) ? " ASC" : " DESC";
        return expressions.stream()
                .map(expression -> "(" + expression + ") IS NULL ASC, " + expression + sqlDirection)
                .collect(Collectors.joining(", ")) + ", a.application_id DESC";
    }

    private static List<String> text(String expression) {
        return List.of(nullableText(expression));
    }

    private static String nullableText(String expression) {
        return "NULLIF(NULLIF(TRIM(" + expression + "), ''), '-')";
    }

    private static String fieldApplies(String keyExpression) {
        return "(a.application_type = '信息变更'"
                + " OR (a.application_type = '资质更新' AND " + keyExpression + " IN ("
                + quotedFields(CatalogApplicationSnapshotService.LICENSE_FIELDS) + "))"
                + " OR (a.application_type = '价格调整' AND " + keyExpression + " IN ("
                + quotedFields(CatalogApplicationSnapshotService.PRICE_FIELDS) + "))"
                + " OR (a.application_type = '停用申请' AND " + keyExpression + " = 'status'))";
    }

    private static String quotedFields(List<String> fields) {
        return fields.stream().map(field -> "'" + field + "'").collect(Collectors.joining(", "));
    }

    private static String changeCount() {
        String validDiff = "IF(JSON_VALID(a.change_diff), a.change_diff, '{}')";
        String legacyCount = CatalogApplicationSnapshotService.fieldLabels().keySet().stream()
                .filter(key -> !"status".equals(key))
                .map(key -> "CASE WHEN " + fieldApplies("'" + key + "'")
                        + " AND NOT (BINARY COALESCE(" + nullableText("original." + key) + ", '-')"
                        + " <=> BINARY COALESCE(" + nullableText("a." + key) + ", '-')) THEN 1 ELSE 0 END")
                .collect(Collectors.joining(" + "));
        return """
                CASE WHEN a.application_type = '新品准入' THEN 0
                     WHEN JSON_TYPE(JSON_EXTRACT(%1$s, '$.items')) = 'ARRAY' THEN (
                       SELECT COUNT(*) FROM JSON_TABLE(%1$s, '$.items[*]' COLUMNS (
                          field_key VARCHAR(64) PATH '$.fieldKey',
                          before_value TEXT PATH '$.beforeValue',
                          after_value TEXT PATH '$.afterValue'
                       )) diff_item
                       WHERE %2$s AND (
                         JSON_EXTRACT(%1$s, '$.displayVersion') >= 2
                         OR BINARY COALESCE(diff_item.before_value, '') <> BINARY COALESCE(diff_item.after_value, '')
                       ))
                     WHEN original.product_id IS NULL THEN 0
                     WHEN a.application_type = '停用申请' THEN IF(original.status = 1, 1, 0)
                     ELSE %3$s END
                """.formatted(validDiff, fieldApplies("diff_item.field_key"), legacyCount).strip();
    }
}
