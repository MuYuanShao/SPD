package com.hospital.spd.supplychain.service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Whitelisted ordering for the settlement detail read model. */
final class SettlementDetailSort {
    private static final String TIEBREAKER = "detail.settlementId DESC, detail.settlementItemId DESC";
    private static final Map<String, List<String>> FIELDS = Map.ofEntries(
            Map.entry("settlementNo", text("settlementNo")),
            Map.entry("settlementOwner", text("settlementDept", "settlementWarehouse")),
            Map.entry("requisitionType", text("requisitionTypeLabel")),
            Map.entry("productInfo", text("productName", "productCode")),
            Map.entry("specUnit", text("specModel", "unit")),
            Map.entry("manufacturer", text("manufacturerName", "registrationNo")),
            Map.entry("supplierName", text("settlementSupplier")),
            Map.entry("goodsType", List.of("NULLIF(FIELD(detail.goodsType, 'unknown', 'loose', 'quota_package', 'high_value'), 0)")),
            Map.entry("basePrice", List.of("detail.unitPrice")),
            Map.entry("baseQty", List.of("detail.settlementQuantity")),
            Map.entry("packageCount", List.of("detail.packageCount")),
            Map.entry("looseQty", List.of("detail.looseQuantity")),
            Map.entry("highValueQty", List.of("detail.highValueQuantity")),
            Map.entry("amount", List.of("detail.settlementAmount")),
            Map.entry("medicalInsurance", List.of("(detail.volumeBased = '是')", "(detail.medicalInsurancePayment = '是')")),
            Map.entry("traceCode", List.of("COALESCE(" + nullableText("uid") + ", " + nullableText("uniqueCode") + ", " + nullableText("quotaPackageCode") + ")",
                    nullableText("uniqueCode"), nullableText("quotaPackageCode"))),
            Map.entry("patientDept", text("patientName", "financeDepartment")),
            Map.entry("settlementInfo", List.of(nullableText("settlementOperator"), "detail.requisitionAppliedAt", "detail.settlementTime", "detail.generatedAt")),
            Map.entry("status", text("status"))
    );

    private SettlementDetailSort() {
    }

    static String orderBy(Map<String, String> params, String defaultOrder) {
        List<String> fields = FIELDS.get(params.getOrDefault("sortBy", ""));
        String direction = switch (params.getOrDefault("sortDirection", "")) {
            case "asc" -> " ASC";
            case "desc" -> " DESC";
            default -> "";
        };
        if (fields == null || direction.isEmpty()) return defaultOrder + TIEBREAKER;
        return fields.stream()
                .map(field -> "(" + field + ") IS NULL, " + field + direction)
                .collect(Collectors.joining(", ")) + ", " + TIEBREAKER;
    }

    private static List<String> text(String... fields) {
        return java.util.Arrays.stream(fields).map(SettlementDetailSort::nullableText).toList();
    }

    private static String nullableText(String field) {
        return "NULLIF(NULLIF(TRIM(detail." + field + "), ''), '-')";
    }
}
