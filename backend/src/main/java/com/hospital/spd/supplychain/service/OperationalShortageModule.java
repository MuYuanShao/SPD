package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.hospital.spd.common.SqlHelper.isBlank;
import static com.hospital.spd.common.service.DocumentKind.SHORTAGE_REPLENISHMENT_TASK;

/**
 * Owns shortage replenishment task generation inside Operational Closure.
 */
@Service
public class OperationalShortageModule {

    private static final List<Integer> SMART_PERIOD_DAYS = List.of(5, 7, 15, 30);

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final DepartmentRequisitionAccessService access;

    public OperationalShortageModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support, new DepartmentRequisitionAccessService(jdbcTemplate, com.hospital.spd.common.OperatorContext::system));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public OperationalShortageModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support, DepartmentRequisitionAccessService access) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.access = access;
    }

    @Transactional
    public Map<String, Object> generateShortage(Map<String, Object> body) {
        String deptName = text(body, "deptName");
        if (deptName.isBlank()) {
            throw new IllegalArgumentException("deptName is required");
        }
        if (!access.isUnrestricted()) access.resolveDepartment(null, deptName);
        String productCode = text(body, "productCode");
        if (productCode.isBlank()) {
            throw new IllegalArgumentException("productCode is required");
        }
        BigDecimal minQty = decimal(body, "minQty", null);
        if (minQty == null || minQty.signum() <= 0) {
            throw new IllegalArgumentException("minQty must be greater than zero");
        }
        int periodDays = positiveInt(body, "replenishmentDays", 7);
        Map<String, Object> product = findProduct(productCode);
        String warehouseName = resolveLinkedWarehouse(deptName, text(body, "warehouseName"));
        BigDecimal currentQty = jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(b.available_qty), 0)
                  FROM inventory_balance b
                  JOIN warehouse w ON w.warehouse_id = b.warehouse_id
                  JOIN sys_dept sd ON sd.dept_id = w.dept_id OR EXISTS (
                          SELECT 1 FROM department_warehouse_catalog binding WHERE binding.dept_id=sd.dept_id
                           AND binding.warehouse_id=w.warehouse_id AND binding.status=1 AND binding.deleted=0)
                 WHERE sd.dept_name = ? AND w.warehouse_name = ? AND b.product_id = ?
                   AND w.deleted = 0 AND w.status = 1 AND sd.deleted = 0 AND sd.status = 1
                 FOR UPDATE OF b
                """, BigDecimal.class, deptName, warehouseName, product.get("productId"));
        BigDecimal periodIssueQty = periodIssueQty(deptName, warehouseName, productCode, periodDays);
        BigDecimal avgDailyIssueQty = periodIssueQty
                .divide(BigDecimal.valueOf(periodDays), 4, RoundingMode.HALF_UP);
        BigDecimal formulaReplenishQty = periodIssueQty.subtract(currentQty).max(BigDecimal.ZERO);
        boolean manualAdjusted = hasValue(body, "replenishQty");
        var targets=jdbcTemplate.queryForList("""
                SELECT d.dept_id,w.warehouse_id,r.method,r.confirmation,r.fixed_qty,
                       (r.last_generated IS NULL OR DATEDIFF(CURRENT_DATE,r.last_generated)>=r.interval_days) due,
                       (w.dept_id=d.dept_id OR EXISTS (SELECT 1 FROM department_warehouse_catalog c
                          WHERE c.dept_id=d.dept_id AND c.warehouse_id=w.warehouse_id AND c.product_id=?
                            AND c.deleted=0 AND c.status=1)) linked
                  FROM warehouse w JOIN sys_dept d ON d.dept_name=?
                  LEFT JOIN replenish_rule r ON r.dept_id=d.dept_id AND r.warehouse_id=w.warehouse_id AND r.product_id=?
                 WHERE w.warehouse_name=? AND w.deleted=0 AND w.status=1 AND d.deleted=0 AND d.status=1 FOR UPDATE
                """,product.get("productId"),deptName,product.get("productId"),warehouseName);
        if(targets.size()!=1 || !"1".equals(String.valueOf(targets.get(0).get("linked"))))
            throw new IllegalArgumentException("请核对科室与共享库耗材关联");
        var target=targets.get(0);
        String mode=java.util.Objects.toString(target.get("method"),"inherit");
        boolean fixed="fixed".equals(mode);
        if("manual".equals(mode) && !manualAdjusted) throw new IllegalArgumentException("该耗材仅允许人工补货");
        if(fixed && !"1".equals(String.valueOf(target.get("due")))) throw new IllegalArgumentException("定期补货尚未到期");
        if(!fixed && (!manualAdjusted || "smart".equals(mode)))
            DepartmentPolicyService.requireSmart(jdbcTemplate,((Number)target.get("dept_id")).longValue(),
                    ((Number)target.get("warehouse_id")).longValue());
        BigDecimal outstanding = BigDecimal.ZERO;
        boolean smart = "smart".equals(mode) || ("inherit".equals(mode) && !manualAdjusted);
        if (smart) {
            outstanding = jdbcTemplate.queryForList("""
                    SELECT replenish_qty-fulfilled_qty FROM shortage_replenishment_task
                     WHERE (target_dept_id=? OR (target_dept_id IS NULL AND dept_name=?
                            AND (SELECT COUNT(*) FROM sys_dept d WHERE d.dept_name=shortage_replenishment_task.dept_name)=1))
                       AND target_warehouse_id=? AND product_id=?
                       AND status IN ('pending_confirm','pending_replenish') AND replenish_qty>fulfilled_qty
                     ORDER BY task_id FOR UPDATE
                    """, BigDecimal.class, target.get("dept_id"), deptName, target.get("warehouse_id"), product.get("productId"))
                    .stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            formulaReplenishQty = formulaReplenishQty.subtract(outstanding).max(BigDecimal.ZERO);
            if (formulaReplenishQty.signum()==0 && (outstanding.signum()>0 || "smart".equals(mode)))
                throw new IllegalArgumentException("当前库存与未完成补货已覆盖需求");
            manualAdjusted = false;
        }
        BigDecimal replenishQty = fixed ? new BigDecimal(target.get("fixed_qty").toString()) : manualAdjusted
                ? decimal(body, "replenishQty", formulaReplenishQty)
                : formulaReplenishQty;
        if(fixed && manualAdjusted && replenishQty.compareTo(decimal(body,"replenishQty",null))!=0)
            throw new IllegalArgumentException("定期补货数量应与规则一致");
        String taskStatus=replenishQty.signum()==0?"closed":"manual".equals(target.get("confirmation"))?"pending_confirm":"pending_replenish";
        String method=fixed?"fixed":manualAdjusted && !"smart".equals(mode)?"manual":"smart";
        if(fixed) jdbcTemplate.update("UPDATE replenish_rule SET last_generated=CURRENT_DATE WHERE dept_id=? AND warehouse_id=? AND product_id=?",
                target.get("dept_id"),target.get("warehouse_id"),product.get("productId"));
        if (replenishQty.signum() < 0) {
            throw new IllegalArgumentException("replenishQty must not be negative");
        }
        com.hospital.spd.common.QuantityRules.positive(minQty, "安全下限");
        com.hospital.spd.common.QuantityRules.nonNegative(currentQty, "当前库存");
        com.hospital.spd.common.QuantityRules.nonNegative(replenishQty, "补货数量");
        String formulaText = "近" + periodDays + "天出库量(" + periodIssueQty.stripTrailingZeros().toPlainString()
                + ") - 当前库存(" + currentQty.stripTrailingZeros().toPlainString() + ")";
        if (smart) formulaText += " - 未完成补货(" + outstanding.toPlainString() + ")";
        if(fixed) formulaText="定期定量补货，按配置数量生成";
        String taskNo = support.nextNo(SHORTAGE_REPLENISHMENT_TASK);
        jdbcTemplate.update("""
                INSERT INTO shortage_replenishment_task (
                  task_no, dept_name, product_code, product_name, min_qty, current_qty, replenish_qty,
                  period_days, period_issue_qty, avg_daily_issue_qty, formula_replenish_qty,
                  manual_adjusted, formula_text, status, source_type
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'pending_replenish', 'period_issue')
                """, taskNo, deptName, productCode, product.get("productName"), minQty, currentQty, replenishQty,
                periodDays, periodIssueQty, avgDailyIssueQty, formulaReplenishQty, manualAdjusted ? 1 : 0, formulaText);
        jdbcTemplate.update("""
                UPDATE shortage_replenishment_task SET target_warehouse_id=?,target_dept_id=?,product_id=?,status=?,
                    rule_method=?,source_type=?,binding_required=1 WHERE task_no=?
                """,target.get("warehouse_id"),target.get("dept_id"),product.get("productId"),taskStatus,method,
                fixed?"fixed":"period_issue",taskNo);
        return Map.of(
                "taskNo", taskNo,
                "status", taskStatus,
                "periodDays", periodDays,
                "periodIssueQty", periodIssueQty,
                "avgDailyIssueQty", avgDailyIssueQty,
                "formulaReplenishQty", formulaReplenishQty,
                "replenishQty", replenishQty,
                "manualAdjusted", manualAdjusted
        );
    }

    @Transactional
    public Map<String, Object> smartAnalyze(Map<String, Object> body) {
        String deptName = text(body, "deptName");
        String warehouseName = text(body, "warehouseName");
        if (!access.isUnrestricted()) {
            if (deptName.isBlank()) throw new org.springframework.security.access.AccessDeniedException("请选择有权访问的科室，不能分析全院库存");
            access.resolveDepartment(null, deptName);
        }
        if (!deptName.isBlank()) {
            warehouseName = resolveLinkedWarehouse(deptName, warehouseName);
        }
        int selectedPeriodDays = positiveInt(body, "selectedPeriodDays", 7);
        if (!SMART_PERIOD_DAYS.contains(selectedPeriodDays)) {
            selectedPeriodDays = 7;
        }
        final int periodDaysForAnalysis = selectedPeriodDays;

        // 以点击当天为基准前移核算天数，统计科室库房出库记录（库存出库事件，事务内聚合），支持全院数据
        List<Map<String, Object>> rows = computeDeptWarehouseOutbound(deptName, warehouseName);

        List<Map<String, Object>> suggestions = rows.stream()
                .map(row -> buildSuggestion(row, periodDaysForAnalysis))
                .toList();
        String scopeDept = deptName.isBlank() ? "全院" : deptName;
        Long analysisId = storeAnalysis(scopeDept, warehouseName, selectedPeriodDays, suggestions);
        return Map.of(
                "analysisId", analysisId,
                "deptName", scopeDept,
                "warehouseName", warehouseName,
                "selectedPeriodDays", selectedPeriodDays,
                "periodDays", SMART_PERIOD_DAYS,
                "rows", suggestions
        );
    }

    /**
     * 事务化核算科室库房出库记录：以点击当天（CURRENT_TIMESTAMP）为基准，前移 5/7/15/30 天窗口，
     * 只汇总已确认且未发生三级移库的消耗明细，排除退货、调拨和已反消耗记录；科室为空时覆盖全院数据。
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> computeDeptWarehouseOutbound(String deptName, String warehouseName) {
        if (!access.isUnrestricted()) {
            if (isBlank(deptName)) throw new org.springframework.security.access.AccessDeniedException("不能分析全院库存");
            access.resolveDepartment(null, deptName);
        }
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("""
                 WHERE dc.status = 'confirmed' AND dci.tertiary_warehouse_id IS NULL
                   AND NOT EXISTS (SELECT 1 FROM (SELECT 1) seed
                     LEFT JOIN spd_warehouse_rule wr ON wr.warehouse_id=dc.warehouse_id
                     LEFT JOIN spd_dept_rule dr ON dr.dept_id=dc.dept_id
                     LEFT JOIN spd_dept_kind k ON k.kind_name=dr.kind_name
                     WHERE wr.consume_mode='receipt' OR (COALESCE(wr.consume_mode,'inherit')='inherit' AND k.receipt_consume=1))
                   AND dc.consume_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 30 DAY)
                   AND dc.consume_time <= CURRENT_TIMESTAMP
                   AND w.status = 1 AND d.status = 1
                   AND w.deleted = 0
                   AND NOT EXISTS(SELECT 1 FROM replenish_rule r WHERE r.dept_id=dc.dept_id AND r.warehouse_id=dc.warehouse_id
                       AND r.product_id=dci.product_id AND r.method IN ('manual','fixed'))
                """);
        if (!isBlank(deptName)) {
            where.append(" AND d.dept_name = ?");
            args.add(deptName.trim());
        }
        if (!isBlank(warehouseName)) {
            where.append(" AND w.warehouse_name = ?");
            args.add(warehouseName.trim());
        }
        return jdbcTemplate.queryForList("""
                SELECT d.dept_name AS deptName, w.warehouse_name AS warehouseName,
                       p.product_code AS productCode,
                       p.product_name AS productName,
                       COALESCE(SUM(CASE WHEN dc.consume_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 5 DAY) THEN dci.quantity ELSE 0 END), 0) AS issue5,
                       COALESCE(SUM(CASE WHEN dc.consume_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 7 DAY) THEN dci.quantity ELSE 0 END), 0) AS issue7,
                       COALESCE(SUM(CASE WHEN dc.consume_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 15 DAY) THEN dci.quantity ELSE 0 END), 0) AS issue15,
                       COALESCE(SUM(CASE WHEN dc.consume_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 30 DAY) THEN dci.quantity ELSE 0 END), 0) AS issue30,
                       COALESCE((
                         SELECT SUM(bal.available_qty)
                           FROM inventory_balance bal
                          WHERE bal.warehouse_id = w.warehouse_id AND bal.product_id = dci.product_id
                       ), 0) AS currentQty
                  FROM department_consumption dc
                  JOIN department_consumption_item_net dci ON dci.consumption_id = dc.consumption_id
                  JOIN warehouse w ON w.warehouse_id = dc.warehouse_id
                  JOIN sys_dept d ON d.dept_id = dc.dept_id AND d.deleted = 0
                  JOIN product p ON p.product_id = dci.product_id
                """ + where + """
                 GROUP BY d.dept_name, w.warehouse_id, w.warehouse_name, p.product_id, p.product_code, p.product_name
                 ORDER BY issue30 DESC, p.product_name
                """, args.toArray());
    }

    private Map<String, Object> buildSuggestion(Map<String, Object> row, int selectedPeriodDays) {
        BigDecimal currentQty = decimalValue(row.get("currentQty"));
        BigDecimal issue5 = decimalValue(row.get("issue5"));
        BigDecimal issue7 = decimalValue(row.get("issue7"));
        BigDecimal issue15 = decimalValue(row.get("issue15"));
        BigDecimal issue30 = decimalValue(row.get("issue30"));
        ReplenishmentSuggestionCalculator.Result calculation = ReplenishmentSuggestionCalculator.calculate(
                Map.of(5, issue5, 7, issue7, 15, issue15, 30, issue30),
                selectedPeriodDays,
                currentQty,
                BigDecimal.ZERO,
                false);
        Map<String, Object> suggestion = new LinkedHashMap<>();
        suggestion.put("deptName", String.valueOf(row.get("deptName")));
        suggestion.put("warehouseName", String.valueOf(row.get("warehouseName")));
        suggestion.put("productCode", String.valueOf(row.get("productCode")));
        suggestion.put("productName", String.valueOf(row.get("productName")));
        suggestion.put("issue5", issue5);
        suggestion.put("issue7", issue7);
        suggestion.put("issue15", issue15);
        suggestion.put("issue30", issue30);
        suggestion.put("currentQty", currentQty);
        suggestion.put("selectedIssueQty", calculation.selectedIssueQty());
        suggestion.put("recommendedQty", calculation.recommendedQty());
        suggestion.put("formulaText", "近" + selectedPeriodDays + "天出库量 - 当前库存");
        return suggestion;
    }

    private Long storeAnalysis(String deptName, String warehouseName, int selectedPeriodDays, List<Map<String, Object>> rows) {
        jdbcTemplate.update("""
                INSERT INTO replenishment_smart_analysis (
                  dept_name, warehouse_name, selected_period_days, item_count, total_recommended_qty
                ) VALUES (?, ?, ?, ?, ?)
                """,
                deptName,
                warehouseName,
                selectedPeriodDays,
                rows.size(),
                rows.stream()
                        .map(row -> decimalValue(row.get("recommendedQty")))
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
        Long analysisId = jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        Long id = analysisId == null ? 0L : analysisId;
        for (Map<String, Object> row : rows) {
            jdbcTemplate.update("""
                    INSERT INTO replenishment_smart_analysis_item (
                      analysis_id, product_code, product_name, issue_5_qty, issue_7_qty, issue_15_qty,
                      issue_30_qty, current_qty, recommended_qty, formula_text
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    id,
                    row.get("productCode"),
                    row.get("productName"),
                    row.get("issue5"),
                    row.get("issue7"),
                    row.get("issue15"),
                    row.get("issue30"),
                    row.get("currentQty"),
                    row.get("recommendedQty"),
                    row.get("formulaText"));
        }
        return id;
    }

    private String resolveLinkedWarehouse(String deptName, String requestedWarehouseName) {
        List<String> linkedWarehouses;
        if (requestedWarehouseName.isBlank()) {
            linkedWarehouses = jdbcTemplate.queryForList("""
                    SELECT w.warehouse_name
                      FROM warehouse w
                      JOIN sys_dept sd ON sd.dept_id = w.dept_id OR EXISTS (
                          SELECT 1 FROM department_warehouse_catalog binding WHERE binding.dept_id=sd.dept_id
                           AND binding.warehouse_id=w.warehouse_id AND binding.status=1 AND binding.deleted=0)
                     WHERE sd.dept_name = ?
                       AND sd.deleted = 0 AND sd.status = 1
                       AND w.deleted = 0 AND w.status = 1
                     ORDER BY w.warehouse_id
                     LIMIT 2
                    """, String.class, deptName);
        } else {
            linkedWarehouses = jdbcTemplate.queryForList("""
                    SELECT w.warehouse_name
                      FROM warehouse w
                      JOIN sys_dept sd ON sd.dept_id = w.dept_id OR EXISTS (
                          SELECT 1 FROM department_warehouse_catalog binding WHERE binding.dept_id=sd.dept_id
                           AND binding.warehouse_id=w.warehouse_id AND binding.status=1 AND binding.deleted=0)
                     WHERE sd.dept_name = ?
                       AND w.warehouse_name = ?
                       AND sd.deleted = 0 AND sd.status = 1
                       AND w.deleted = 0 AND w.status = 1
                     ORDER BY w.warehouse_id
                     LIMIT 2
                    """, String.class, deptName, requestedWarehouseName);
        }
        if (linkedWarehouses.size() > 1) throw new IllegalArgumentException("科室存在多个匹配库房，请明确选择唯一库房");
        if (!linkedWarehouses.isEmpty()) {
            return linkedWarehouses.get(0);
        }
        if (!requestedWarehouseName.isBlank()) {
            throw new IllegalArgumentException("所选库房未关联当前科室");
        }
        throw new IllegalArgumentException("当前科室未关联启用库房");
    }

    private BigDecimal periodIssueQty(String deptName, String warehouseName, String productCode, int periodDays) {
        BigDecimal value = jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(dci.quantity), 0)
                  FROM department_consumption dc
                  JOIN sys_dept sd ON sd.dept_id = dc.dept_id
                  JOIN department_consumption_item_net dci ON dci.consumption_id = dc.consumption_id
                  JOIN product p ON p.product_id = dci.product_id
                 WHERE sd.dept_name = ?
                   AND p.product_code = ?
                   AND dc.status = 'confirmed' AND dci.tertiary_warehouse_id IS NULL
                   AND EXISTS (SELECT 1 FROM warehouse w WHERE w.warehouse_id = dc.warehouse_id
                               AND w.warehouse_name = ? AND w.status = 1 AND w.deleted = 0)
                   AND dc.consume_time <= CURRENT_TIMESTAMP AND dc.consume_time >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL ? DAY)
                """, BigDecimal.class, deptName, productCode, warehouseName, periodDays);
        return value == null ? BigDecimal.ZERO : value;
    }

    private Map<String, Object> findProduct(String productCode) {
        return jdbcTemplate.queryForMap("""
                SELECT product_id AS productId, product_code AS productCode, product_name AS productName,
                       unit, purchase_price AS purchasePrice
                  FROM product WHERE product_code = ? AND deleted = 0 AND status = 1
                """, productCode);
    }

    private static String text(Map<String, Object> body, String key) {
        Object value = body.get(key);
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static BigDecimal decimal(Map<String, Object> body, String key, BigDecimal fallback) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) return fallback;
        return new BigDecimal(String.valueOf(value));
    }

    private static BigDecimal decimalValue(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return BigDecimal.ZERO;
        }
        return new BigDecimal(String.valueOf(value));
    }

    private static int positiveInt(Map<String, Object> body, String key, int fallback) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) return fallback;
        int parsed = Integer.parseInt(String.valueOf(value));
        if (parsed <= 0 || parsed > 365) {
            throw new IllegalArgumentException("补货周期天数需在 1-365 天之间");
        }
        return parsed;
    }

    private static boolean hasValue(Map<String, Object> body, String key) {
        Object value = body.get(key);
        return value != null && !String.valueOf(value).isBlank();
    }
}
