package com.hospital.spd.supplychain.service;
import com.hospital.spd.specialty.service.HighValueTraceFlowService;

import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.supplychain.RequisitionItemMode;
import com.hospital.spd.supplychain.OperationalCommandRequests.RequisitionQuantityEdit;
import com.hospital.spd.common.QuantityRules;
import com.hospital.spd.common.DataScopeService;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.system.service.ApprovalFlowGuard;
import com.hospital.spd.system.service.FieldOptionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.hospital.spd.common.service.DocumentKind.DEPARTMENT_REQUISITION;

/**
 * Owns department requisition creation inside Operational Closure.
 */
@Service
public class OperationalRequisitionModule {
    // Requests that omit the optional dictionary value retain the legacy regular type.
    private static final String DEFAULT_REQUISITION_TYPE = "regular_requisition";

    private final JdbcTemplate jdbcTemplate;
    private final FieldOptionService fieldOptions;
    private final SupplyChainSupport support;
    private final ApprovalFlowGuard approvalFlowGuard;
    private final OperatorContextProvider operatorContextProvider;
    private final HighValueTraceFlowService traceFlowService;
    private final DepartmentRequisitionAccessService accessService;

    public OperationalRequisitionModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support, new ApprovalFlowGuard(jdbcTemplate), OperatorContext::system,
                new HighValueTraceFlowService(jdbcTemplate, support, OperatorContext::system));
    }

    public OperationalRequisitionModule(JdbcTemplate jdbcTemplate,
                                         SupplyChainSupport support,
                                         ApprovalFlowGuard approvalFlowGuard,
                                         OperatorContextProvider operatorContextProvider,
                                         HighValueTraceFlowService traceFlowService) {
        this(jdbcTemplate, support, approvalFlowGuard, operatorContextProvider, traceFlowService,
                new DepartmentRequisitionAccessService(jdbcTemplate, operatorContextProvider,
                        new DataScopeService(operatorContextProvider)));
    }

    public OperationalRequisitionModule(JdbcTemplate jdbcTemplate,
                                         SupplyChainSupport support,
                                         ApprovalFlowGuard approvalFlowGuard,
                                         OperatorContextProvider operatorContextProvider,
                                         HighValueTraceFlowService traceFlowService,
                                         DepartmentRequisitionAccessService accessService) {
        this(jdbcTemplate, support, approvalFlowGuard, operatorContextProvider, traceFlowService, accessService,
                new FieldOptionService(jdbcTemplate));
    }

    @Autowired
    public OperationalRequisitionModule(JdbcTemplate jdbcTemplate,
                                         SupplyChainSupport support,
                                         ApprovalFlowGuard approvalFlowGuard,
                                         OperatorContextProvider operatorContextProvider,
                                         HighValueTraceFlowService traceFlowService,
                                         DepartmentRequisitionAccessService accessService,
                                         FieldOptionService fieldOptions) {
        this.jdbcTemplate = jdbcTemplate;
        this.fieldOptions = fieldOptions;
        this.support = support;
        this.approvalFlowGuard = approvalFlowGuard;
        this.operatorContextProvider = operatorContextProvider;
        this.traceFlowService = traceFlowService;
        this.accessService = accessService;
    }

    @Transactional
    public Map<String, Object> createRequisition(Map<String, Object> body) {
        accessService.requirePermission("department-requisition:create");
        String selectedType = text(body.get("requisitionType"));
        if (selectedType != null && fieldOptions.activeOptions(FieldOptionService.REQUISITION_TYPE)
                .stream().noneMatch(option -> selectedType.equals(option.get("optionValue")))) {
            throw new IllegalArgumentException("申领类型不存在或已停用，请重新选择");
        }
        String requisitionType = selectedType == null ? DEFAULT_REQUISITION_TYPE : selectedType;
        Map<String, Object> department = accessService.resolveDepartment(text(body.get("deptCode")), text(body.get("deptName")));
        String deptName = String.valueOf(department.get("deptName"));
        Long deptId = ((Number) department.get("deptId")).longValue();
        Long warehouseId = resolveDestinationWarehouse(body);
        accessService.requireDestinationWarehouse(deptId, warehouseId);
        Long sourceWarehouseId = RequisitionRoute.lockSource(jdbcTemplate, warehouseId, deptId,
                optionalLong(body.get("sourceWarehouseId"), "sourceWarehouseId"));
        List<PreparedRequisitionItem> items = new ArrayList<>();
        for (Map<String, Object> itemBody : requisitionItems(body)) {
            String productCode = requireText(itemBody, "productCode");
            Map<String, Object> product = findProduct(productCode);
            requireDepartmentWarehouseCatalog(deptId, warehouseId,
                    ((Number) product.get("productId")).longValue());
            BigDecimal unitPrice = (BigDecimal) product.get("purchasePrice");
            if (unitPrice == null || unitPrice.compareTo(BigDecimal.ZERO) < 0) {
                throw new IllegalArgumentException("product purchase price is required");
            }
            RequisitionItemMode mode = resolveItemMode(itemBody, product);
            TemplateSnapshot snapshot = mode == RequisitionItemMode.QUOTA_PACKAGE
                    ? resolveTemplateSnapshot(itemBody, product, deptId) : null;
            BigDecimal packageCount = optionalPositive(itemBody.get("packageCount"), "packageCount");
            if (mode == RequisitionItemMode.QUOTA_PACKAGE && packageCount != null
                    && packageCount.stripTrailingZeros().scale() > 0) {
                throw new IllegalArgumentException("定数包申领包数必须为正整数");
            }
            BigDecimal quantity = requirePositive(itemBody, "quantity");
            if (mode == RequisitionItemMode.QUOTA_PACKAGE && packageCount != null) {
                quantity = packageCount.multiply(snapshot.packageQuantity());
            }
            validateModePayload(itemBody, product, mode, snapshot, quantity);
            Long version = optionalLong(itemBody.get("factoryVersionId"), "factoryVersionId");
            String barcode = text(itemBody.get("factoryBarcode"));
            Long levelId = null;
            if (version != null || barcode != null) {
                if (mode != RequisitionItemMode.LOOSE || version == null || barcode == null) {
                    throw new IllegalArgumentException("原厂包装仅适用于散货，请同时选择版本和条码");
                }
                levelId = com.hospital.spd.masterdata.service.ProductPackagingService.validateLine(
                        jdbcTemplate, product, deptId, barcode, version, quantity);
            }
            items.add(new PreparedRequisitionItem(itemBody, product, quantity, packageCount, unitPrice,
                    quantity.multiply(unitPrice).setScale(2,java.math.RoundingMode.HALF_UP), mode.code(), snapshot, levelId, barcode));
        }
        OperatorContext operator = operatorContextProvider.current();
        String requisitionNo = support.nextNo(DEPARTMENT_REQUISITION);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO department_requisition (
                      requisition_no, dept_id, warehouse_id, source_warehouse_id,
                      requisition_type, status, applicant_id
                    ) VALUES (?, ?, ?, ?, ?, 'pending_approval', ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, requisitionNo);
            ps.setLong(2, deptId);
            if (warehouseId == null) {
                ps.setObject(3, null);
            } else {
                ps.setLong(3, warehouseId);
            }
            ps.setLong(4, sourceWarehouseId);
            ps.setString(5, requisitionType);
            ps.setLong(6, operator.userId());
            return ps;
        }, keyHolder);
        Long requisitionId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        String warning=DepartmentPolicyService.checkLimit(jdbcTemplate,deptId,requisitionId,
                items.stream().map(PreparedRequisitionItem::quantity).reduce(BigDecimal.ZERO,BigDecimal::add),
                items.stream().map(PreparedRequisitionItem::amount).reduce(BigDecimal.ZERO,BigDecimal::add));
        for (PreparedRequisitionItem item : items) {
            jdbcTemplate.update("""
                    INSERT INTO department_requisition_item (
                      requisition_id, product_id, quantity, item_type,
                      quota_template_id, quota_template_version, quota_package_quantity, quota_package_unit,
                      requested_package_count, unit, unit_price, amount, remark, factory_level_id, factory_barcode
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, requisitionId, item.product().get("productId"), item.quantity(), item.itemType(),
                    item.snapshot() == null ? null : item.snapshot().templateId(),
                    item.snapshot() == null ? null : item.snapshot().versionNo(),
                    item.snapshot() == null ? null : item.snapshot().packageQuantity(),
                    item.snapshot() == null ? null : item.snapshot().packageUnit(),
                    item.packageCount(),
                    item.product().get("unit"), item.unitPrice(), item.amount(), "department requisition", item.levelId(), item.barcode());
        }
        approvalFlowGuard.snapshotOnSubmit("department-requisition", "requisition-approval", requisitionNo,
                deptId, operator.userId());
        support.writeAudit("department_requisition", "create", requisitionId, requisitionNo,
                "创建科室申领，明细数：" + items.size());
        if (warning!=null) return Map.of("requisitionNo",requisitionNo,"status","pending_approval","itemCount",items.size(),"warning",warning);
        return Map.of("requisitionNo", requisitionNo, "status", "pending_approval", "itemCount", items.size());
    }

    private static List<Map<String, Object>> requisitionItems(Map<String, Object> body) {
        Object rawItems = body.get("items");
        if (rawItems == null) {
            return List.of(body);
        }
        if (!(rawItems instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException("items must contain at least one requisition item");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Object rawItem : list) {
            if (!(rawItem instanceof Map<?, ?> rawMap)) {
                throw new IllegalArgumentException("each requisition item must be an object");
            }
            Map<String, Object> item = new java.util.LinkedHashMap<>();
            rawMap.forEach((key, value) -> item.put(String.valueOf(key), value));
            items.add(item);
        }
        return items;
    }

    private record PreparedRequisitionItem(Map<String, Object> body, Map<String, Object> product,
                                           BigDecimal quantity, BigDecimal packageCount, BigDecimal unitPrice,
                                           BigDecimal amount, String itemType, TemplateSnapshot snapshot, Long levelId, String barcode) {
    }

    private record TemplateSnapshot(Long templateId, Integer versionNo,
                                    BigDecimal packageQuantity, String packageUnit) {}

    @Transactional
    public Map<String, Object> action(String requisitionNo, Map<String, Object> body) {
        accessService.requirePermission("department-requisition:approve");
        Map<String, Object> requisition = jdbcTemplate.queryForMap("""
                SELECT requisition_id AS requisitionId, dept_id AS deptId, applicant_id AS applicantId, status
                  FROM department_requisition
                 WHERE requisition_no = ?
                 FOR UPDATE
                """, requisitionNo);
        if (!"pending_approval".equals(String.valueOf(requisition.get("status")))) {
            throw new IllegalArgumentException("only pending requisition can be processed");
        }
        accessService.requireDepartment(((Number) requisition.get("deptId")).longValue());
        String action = requireText(body, "action");
        if (!"approve".equals(action) && !"reject".equals(action)) {
            throw new IllegalArgumentException("requisition action is invalid");
        }
        boolean approved = "approve".equals(action);
        if (approved) RequisitionRoute.lock(jdbcTemplate, requisitionNo);
        long requisitionId = ((Number) requisition.get("requisitionId")).longValue();
        if (body.get("edits") instanceof List<?> edits && !edits.isEmpty()) {
            if (!approved) throw new IllegalArgumentException("仅审批通过时可以调整申领数量");
            applyApprovalEdits(requisitionId, requisitionNo, edits);
            var totals=jdbcTemplate.queryForList("SELECT SUM(quantity) qty,SUM(amount) amount FROM department_requisition_item WHERE requisition_id=?",requisitionId);
            if (!totals.isEmpty() && jdbcTemplate.queryForList("SELECT 1 FROM spd_req_limit WHERE requisition_id=?",requisitionId).isEmpty())
                DepartmentPolicyService.checkLimit(jdbcTemplate,((Number)requisition.get("deptId")).longValue(),requisitionId,
                        (BigDecimal)totals.get(0).get("qty"),(BigDecimal)totals.get(0).get("amount"));
        }
        if (approved) {
            var extra=jdbcTemplate.queryForList("SELECT first_reviewer FROM spd_req_limit WHERE requisition_id=? AND limit_mode='review' FOR UPDATE",requisitionId);
            if (!extra.isEmpty()) {
                Long actor=operatorContextProvider.current().userId();
                if (extra.get(0).get("first_reviewer") instanceof Number first) {
                    if (actor==first.longValue()) throw new IllegalArgumentException("超限申领须由另一名审批人复核");
                } else {
                    if (requisition.get("applicantId") instanceof Number applicant && actor==applicant.longValue())
                        throw new IllegalArgumentException("超限申领人不能审批本单");
                    jdbcTemplate.update("UPDATE spd_req_limit SET first_reviewer=?,reviewed_at=NOW() WHERE requisition_id=?",actor,requisitionId);
                    support.writeAudit("department_requisition","limit_review",requisitionId,requisitionNo,"超限追加审批");
                    return Map.of("requisitionNo",requisitionNo,"status","pending_approval","approvalRecorded",true);
                }
            }
        }
        boolean completed = approvalFlowGuard.recordDecision("department-requisition", "requisition-approval", requisitionNo,
                ((Number) requisition.get("deptId")).longValue(), requisition.get("applicantId") instanceof Number owner ? owner.longValue() : null,
                approved);
        if (!completed) return Map.of("requisitionNo", requisitionNo, "status", "pending_approval", "approvalRecorded", true);
        String nextStatus = approved ? "approved" : "rejected";
        OperatorContext operator = operatorContextProvider.current();
        int updated = jdbcTemplate.update("""
                UPDATE department_requisition
                   SET status = ?, approve_by = ?, approve_time = NOW()
                 WHERE requisition_no = ? AND status = 'pending_approval'
                """, nextStatus, operator.userId(), requisitionNo);
        if (updated != 1) throw new IllegalArgumentException("requisition has already been processed");
        if ("reject".equals(action)) {
            traceFlowService.releaseRejectedRequisition(
                    ((Number) requisition.get("requisitionId")).longValue(), requisitionNo);
        }
        return Map.of("requisitionNo", requisitionNo, "status", nextStatus);
    }

    private void applyApprovalEdits(long requisitionId, String requisitionNo, List<?> edits) {
        var seen = new HashSet<Long>();
        for (Object entry : edits) {
            if (!(entry instanceof RequisitionQuantityEdit edit) || edit.itemId() == null || !seen.add(edit.itemId())) {
                throw new IllegalArgumentException("审批明细无效或重复");
            }
            List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                    SELECT i.quantity, i.item_type, i.quota_package_quantity, i.picked_quantity,
                           IF(i.factory_level_id IS NULL, COALESCE(NULLIF(i.unit_price, 0), p.purchase_price, 0), i.unit_price) AS price,
                           IF(fv.allow_partial=0,fl.base_qty,1) AS factoryStep
                      FROM department_requisition_item i JOIN product p ON p.product_id = i.product_id
                      LEFT JOIN factory_pack_level fl ON fl.level_id=i.factory_level_id
                      LEFT JOIN factory_pack_version fv ON fv.version_id=fl.version_id
                     WHERE i.requisition_id = ? AND i.item_id = ? FOR UPDATE
                    """, requisitionId, edit.itemId());
            if (rows.isEmpty()) throw new IllegalArgumentException("审批明细不属于当前申领单");
            Map<String, Object> row = rows.get(0);
            BigDecimal original = (BigDecimal) row.get("quantity");
            if (edit.originalQuantity() == null || original.compareTo(edit.originalQuantity()) != 0) {
                throw new IllegalArgumentException("申领数量已被调整，请重新打开审批弹窗");
            }
            if (edit.quantity() == null) continue;
            BigDecimal quantity = QuantityRules.positive(edit.quantity(), "审批数量");
            BigDecimal packageCount = null;
            if ("quota_package".equals(row.get("item_type"))) {
                BigDecimal packageQuantity = QuantityRules.positive((BigDecimal) row.get("quota_package_quantity"), "定数包换算数量");
                packageCount = quantity;
                quantity = QuantityRules.positive(packageCount.multiply(packageQuantity), "折算数量");
            }
            if (row.get("factoryStep") instanceof Number step && step.longValue()>1
                    && quantity.remainder(BigDecimal.valueOf(step.longValue())).signum()!=0) {
                throw new IllegalArgumentException("请按原申领包装的整包倍数审批");
            }
            if (quantity.compareTo(original) == 0) continue;
            if (((BigDecimal) row.get("picked_quantity")).signum() > 0) {
                throw new IllegalArgumentException("已有拣配记录的明细无法调整数量");
            }
            BigDecimal price = (BigDecimal) row.get("price");
            int updated = jdbcTemplate.update("""
                    UPDATE department_requisition_item
                       SET quantity = ?, requested_package_count = ?, unit_price = ?, amount = ?
                     WHERE requisition_id = ? AND item_id = ?
                    """, quantity, packageCount, price, quantity.multiply(price).setScale(2,java.math.RoundingMode.HALF_UP), requisitionId, edit.itemId());
            if (updated != 1) throw new IllegalArgumentException("申领明细已变化，请重新打开审批弹窗");
            support.writeAudit("department_requisition", "approve_quantity", requisitionId, requisitionNo,
                    "明细 " + edit.itemId() + " 基础数量由 " + original.toPlainString() + " 调整为 " + quantity.toPlainString());
        }
    }

    private static RequisitionItemMode resolveItemMode(Map<String, Object> body, Map<String, Object> product) {
        RequisitionItemMode requested = RequisitionItemMode.parse(body.get("requisitionMode"));
        if (requested != null) return requested;
        if (number(product.get("highValue")) == 1) return RequisitionItemMode.HIGH_VALUE;
        return hasText(body.get("templateCode")) ? RequisitionItemMode.QUOTA_PACKAGE : RequisitionItemMode.LOOSE;
    }

    private static void validateModePayload(Map<String, Object> body, Map<String, Object> product,
                                            RequisitionItemMode mode, TemplateSnapshot snapshot,
                                            BigDecimal quantity) {
        boolean highValue = number(product.get("highValue")) == 1;
        boolean hasTemplate = hasText(body.get("templateCode"));
        boolean hasCodes = hasText(body.get("uniqueCode")) || body.get("uniqueCodes") != null;
        if (hasCodes) throw new IllegalArgumentException("高值耗材唯一码请在拣配阶段选择");
        if (mode == RequisitionItemMode.HIGH_VALUE) {
            if (!highValue) throw new IllegalArgumentException("普通耗材不能使用高值申领模式");
            if (hasTemplate) throw new IllegalArgumentException("高值申领不得携带定数包模板");
            try { quantity.intValueExact(); }
            catch (ArithmeticException ex) { throw new IllegalArgumentException("高值耗材申领数量必须为整数"); }
        } else if (highValue) {
            throw new IllegalArgumentException("高值耗材必须使用高值申领模式");
        } else if (mode == RequisitionItemMode.LOOSE && hasTemplate) {
            throw new IllegalArgumentException("散货申领不得携带定数包模板");
        } else if (mode == RequisitionItemMode.QUOTA_PACKAGE && snapshot == null) {
            throw new IllegalArgumentException("定数包申领必须选择有效模板");
        }
        if (mode == RequisitionItemMode.QUOTA_PACKAGE
                && (snapshot.packageQuantity().signum() <= 0
                    || quantity.remainder(snapshot.packageQuantity()).signum() != 0)) {
            throw new IllegalArgumentException("定数包申领数量必须为模板包内数量的整数倍");
        }
    }

    private TemplateSnapshot resolveTemplateSnapshot(Map<String, Object> body, Map<String, Object> product, Long deptId) {
        Object rawTemplateCode = body.get("templateCode");
        if (rawTemplateCode == null || String.valueOf(rawTemplateCode).isBlank()
                || "-".equals(String.valueOf(rawTemplateCode).trim())) {
            throw new IllegalArgumentException("定数包申领必须选择有效模板");
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT qpt.template_id AS templateId, qpt.version_no AS versionNo,
                       qpti.quantity AS packageQuantity, qpti.unit AS packageUnit
                  FROM quota_package_template qpt
                  JOIN quota_package_template_item qpti ON qpti.template_id = qpt.template_id AND qpti.deleted = 0
                 WHERE qpt.template_code = ? AND qpt.is_current = 1
                   AND qpt.status = 1 AND qpt.deleted = 0
                   AND qpti.product_id = ?
                   AND (qpt.dept_id IS NULL OR qpt.dept_id = ?)
                 ORDER BY qpt.dept_id IS NULL
                """, String.valueOf(rawTemplateCode).trim(), product.get("productId"), deptId);
        if (rows.size() != 1) {
            throw new IllegalArgumentException("所选定数包模板不存在、已停用或与商品不匹配");
        }
        Map<String, Object> row = rows.get(0);
        return new TemplateSnapshot(((Number) row.get("templateId")).longValue(),
                ((Number) row.get("versionNo")).intValue(), (BigDecimal) row.get("packageQuantity"),
                String.valueOf(row.get("packageUnit")));
    }

    private Map<String, Object> findProduct(String productCode) {
        return jdbcTemplate.queryForMap("""
                SELECT product_id AS productId, product_code AS productCode, product_name AS productName,
                       unit, purchase_price AS purchasePrice, is_high_value AS highValue
                       , is_quota_managed AS quotaManaged
                  FROM product WHERE product_code = ? AND deleted = 0 AND status = 1
                """, productCode);
    }

    private Long findWarehouseId(String warehouseName) {
        List<Long> ids = jdbcTemplate.queryForList("""
                SELECT warehouse_id FROM warehouse
                 WHERE warehouse_name = ? AND deleted = 0 AND status = 1 LIMIT 1
                """, Long.class, warehouseName.trim());
        if (ids.isEmpty()) throw new IllegalArgumentException("warehouse does not exist or is disabled");
        return ids.get(0);
    }

    private Long resolveDestinationWarehouse(Map<String, Object> body) {
        Long explicitId = optionalLong(body.get("destinationWarehouseId"), "destinationWarehouseId");
        if (explicitId == null) {
            return findWarehouseId(requireText(body, "warehouseName"));
        }
        List<Long> ids = jdbcTemplate.queryForList("""
                SELECT warehouse_id FROM warehouse
                 WHERE warehouse_id = ? AND deleted = 0 AND status = 1
                """, Long.class, explicitId);
        if (ids.size() != 1) throw new IllegalArgumentException("destination warehouse does not exist or is disabled");
        return ids.get(0);
    }

    private static Long optionalLong(Object value, String field) {
        if (value == null || String.valueOf(value).isBlank()) return null;
        if (value instanceof Number number) return number.longValue();
        try {
            return Long.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(field + " must be a number");
        }
    }

    private void requireDepartmentWarehouseCatalog(Long deptId, Long warehouseId, Long productId) {
        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                  FROM department_warehouse_catalog c
                  JOIN product p ON p.product_id=c.product_id AND p.deleted=0 AND p.status=1
                  JOIN warehouse w ON w.warehouse_id=c.warehouse_id AND w.dept_id=c.dept_id AND w.deleted=0 AND w.status=1
                  JOIN sys_dept d ON d.dept_id=c.dept_id AND d.deleted=0 AND d.status=1
                  JOIN campus a ON a.campus_name=w.campus_name AND a.deleted=0 AND a.status=1
                 WHERE c.dept_id = ? AND c.warehouse_id = ? AND c.product_id = ?
                   AND c.status=1 AND c.deleted=0
                   AND d.campus_name=w.campus_name
                """, Long.class, deptId, warehouseId, productId);
        if (count == null || count == 0) {
            throw new IllegalArgumentException("所选商品不在当前科室库房目录中");
        }
    }

    private static String requireText(Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) throw new IllegalArgumentException(key + " is required");
        return String.valueOf(value).trim();
    }

    private static BigDecimal requirePositive(Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) throw new IllegalArgumentException(key + " is required");
        BigDecimal result = new BigDecimal(String.valueOf(value));
        if (result.compareTo(BigDecimal.ZERO) <= 0) throw new IllegalArgumentException("申领数量必须大于 0");
        return com.hospital.spd.common.QuantityRules.positive(result, "申领数量");
    }

    private static BigDecimal optionalPositive(Object value, String key) {
        if (value == null || String.valueOf(value).isBlank()) return null;
        BigDecimal result = new BigDecimal(String.valueOf(value));
        if (result.signum() <= 0) throw new IllegalArgumentException(key + " must be greater than zero");
        return result;
    }

    private static int number(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static boolean hasText(Object value) {
        if (value instanceof Iterable<?> iterable) return iterable.iterator().hasNext();
        return value != null && !String.valueOf(value).isBlank();
    }

    private static String text(Object value) {
        return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value).trim();
    }
}
