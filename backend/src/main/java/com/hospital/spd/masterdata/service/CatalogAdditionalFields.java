package com.hospital.spd.masterdata.service;

import com.hospital.spd.system.service.InsuranceDictionaryService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class CatalogAdditionalFields {
    record Field(String key, String label, String type) {}

    private static final ObjectMapper JSON = new ObjectMapper();
    static final List<Field> FIELDS = List.of(
            new Field("materialCategory", "物资类别", "text"),
            new Field("financeCategory1", "财务一级分类", "text"),
            new Field("financeCategory2", "财务二级分类", "text"),
            new Field("financeCategory3", "财务三级分类", "text"),
            new Field("consumableRatioIncluded", "是否耗占比", "b"),
            new Field("expenseMajorCategory", "费用大类", "text"),
            new Field("medicalRecordCategory", "病案首页分类", "text"),
            new Field("hisProductCode", "HIS商品编码", "text"),
            new Field("productRemark", "备注", "text"),
            new Field("chargeType", "收费类型", "text"),
            new Field("featureParameters", "特征参数", "text"),
            new Field("material", "材质", "text"),
            new Field("manufacturerItemCode", "厂家货号", "text"),
            new Field("udiValidationRequired", "是否校验UDI码", "b"),
            new Field("mcpProductCode", "MCP商品编码", "text"),
            new Field("medicalInsuranceCode", "商品医保编码", "text"),
            new Field("insuranceBatch", "医保分类批次", "text"),
            new Field("insuranceClassCode", "15位医用耗材分类代码", "text"),
            new Field("insuranceCategoryCode", "三级分类代码", "text"),
            new Field("insuranceGenericCode", "医保通用名代码", "text"),
            new Field("insuranceGenericName", "医保通用名", "text"),
            new Field("insuranceMaterialCode", "材质代码", "text"),
            new Field("insuranceSpecCode", "规格代码", "text"),
            new Field("insuranceSpec", "规格特征参数", "text"),
            new Field("insuranceMaterial", "材质（医保）", "text"),
            new Field("insuranceCategory1", "一级医保分类", "text"),
            new Field("insuranceCategory2", "二级医保分类", "text"),
            new Field("insuranceCategory3", "三级医保分类", "text"),
            new Field("paymentLimit", "限额支付标准（元）", "n"),
            new Field("selfPayRatio", "自付比例（%）", "p"),
            new Field("insuranceRemark", "医保备注", "text"),
            new Field("insuranceExpenseType", "医保费用类型", "text"),
            new Field("insuranceFundSettlement", "医保基金结算", "text"),
            new Field("spotPurchase", "是否临采", "b"),
            new Field("centralizedProjectName", "集采项目名称", "text"),
            new Field("settlementTerm", "结算账期", "text"),
            new Field("serviceFeeRate", "服务费率（%）", "p")
    );

    private CatalogAdditionalFields() {}

    static Map<String, Object> mapResponse(Map<String, Object> row) {
        Map<String, Object> response = new LinkedHashMap<>(row);
        Object json = response.remove("additional_fields");
        response.put("additionalFields", read(json == null ? null : json.toString()));
        return response;
    }

    static Map<String, String> read(String json) {
        if (json == null) return Map.of();
        try {
            return JSON.readValue(json, new TypeReference<Map<String, String>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("商品扩展字段读取失败", e);
        }
    }

    static void saveApplication(JdbcTemplate jdbc, String applicationNo, Map<String, String> fields, String type) {
        if (fields == null || fields.isEmpty()) return;
        if (!List.of("新品准入", "信息变更").contains(type)) return;
        var normalized = normalize(fields);
        InsuranceDictionaryService.fillFromMedicalCode(jdbc, normalized);
        var keys = InsuranceDictionaryService.KEYS;
        boolean classified = keys.stream().anyMatch(normalized::containsKey) || normalized.containsKey(InsuranceDictionaryService.BATCH);
        if (classified && normalized.getOrDefault(InsuranceDictionaryService.BATCH, "").isEmpty()) {
            boolean clear = keys.stream().allMatch(k -> "".equals(normalized.get(k)))
                    && "".equals(normalized.get(InsuranceDictionaryService.BATCH));
            if (!clear) {
                // Preserve an unverified legacy value only when it came from this application or its source product.
                var prior = jdbc.queryForList("""
                        SELECT COALESCE(JSON_MERGE_PATCH(COALESCE(p.additional_fields,JSON_OBJECT()),
                               COALESCE(a.additional_fields,JSON_OBJECT())),JSON_OBJECT()) AS snapshot
                          FROM pending_product_application a
                          LEFT JOIN product p ON a.application_type='信息变更' AND p.product_code=a.product_code AND p.deleted=0
                         WHERE a.application_no=?
                        """, String.class, applicationNo);
                var old = read(prior.isEmpty() ? null : prior.get(0));
                if (!old.getOrDefault(InsuranceDictionaryService.BATCH,"").isEmpty() || keys.stream().anyMatch(k ->
                        normalized.containsKey(k) && !normalized.get(k).equals(old.getOrDefault(k,""))))
                    throw new IllegalArgumentException("医保分类必须从字典选择完整记录");
            }
        }
        InsuranceDictionaryService.validate(jdbc, normalized);
        jdbc.update("""
                UPDATE pending_product_application
                   SET additional_fields = JSON_MERGE_PATCH(COALESCE(additional_fields, JSON_OBJECT()), CAST(? AS JSON))
                 WHERE application_no = ?
                """, encode(normalized), applicationNo);
    }

    static boolean hasDifference(Map<String, String> current, Map<String, String> requested) {
        if (requested == null) return false;
        Map<String, String> original = current == null ? Map.of() : current;
        return normalize(requested).entrySet().stream()
                .anyMatch(field -> !Objects.equals(original.getOrDefault(field.getKey(), ""), field.getValue()));
    }

    static void addChanges(List<Map<String, Object>> items, Object oldJson, Object patchJson) {
        if (patchJson == null) return;
        Map<String, String> old = read(oldJson == null ? null : oldJson.toString());
        Map<String, String> patch = read(patchJson.toString());
        for (Field field : FIELDS) {
            if (!patch.containsKey(field.key())) continue;
            String before = old.getOrDefault(field.key(), "");
            String after = patch.getOrDefault(field.key(), "");
            if (!before.equals(after)) {
                items.add(Map.of("fieldKey", field.key(), "fieldName", field.label(),
                        "beforeValue", display(field, before), "afterValue", display(field, after)));
            }
        }
    }

    private static String display(Field field, String value) {
        if (value.isEmpty()) return "—";
        return "b".equals(field.type()) ? ("true".equals(value) ? "是" : "否") : value;
    }

    private static Map<String, String> normalize(Map<String, String> fields) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Field field : FIELDS) {
            if (!fields.containsKey(field.key())) continue;
            String input = fields.get(field.key());
            String value = input == null ? "" : input.trim();
            if (!value.isEmpty()) {
                if (value.length() > 500) throw new IllegalArgumentException(field.label() + "不能超过500字");
                if ("b".equals(field.type()) && !List.of("true", "false").contains(value)) {
                    throw new IllegalArgumentException(field.label() + "只能选择是或否");
                }
                if (List.of("n", "p").contains(field.type())) value = normalizeNumber(field, value);
            }
            result.put(field.key(), value);
        }
        if (result.size() != fields.size()) throw new IllegalArgumentException("存在未知商品扩展字段");
        return result;
    }

    private static String normalizeNumber(Field field, String value) {
        if (!value.matches("[0-9]{1,14}(\\.[0-9]{1,4})?")) {
            throw new IllegalArgumentException(field.label() + "须为非负数字，最多4位小数");
        }
        BigDecimal number = new BigDecimal(value);
        if ("p".equals(field.type()) && number.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException(field.label() + "不能超过100%");
        }
        return number.stripTrailingZeros().toPlainString();
    }

    private static String encode(Map<String, String> fields) {
        try {
            return JSON.writeValueAsString(fields);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("商品扩展字段保存失败", e);
        }
    }
}
