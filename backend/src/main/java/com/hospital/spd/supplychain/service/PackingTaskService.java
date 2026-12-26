package com.hospital.spd.supplychain.service;
import com.hospital.spd.specialty.service.QuotaPackageTraceFlowService;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.supplychain.PackageActionRequest;
import com.hospital.spd.supplychain.PackingTaskRequest;
import com.hospital.spd.supplychain.SupplyChainSupport;
import static com.hospital.spd.common.service.DocumentKind.*;
import static com.hospital.spd.common.SqlHelper.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Coordinates quota package creation, loose-stock reservation, label generation, unpacking, and package events.
 */
@Service
public class PackingTaskService {
    // 待上架区仅供特批拣货。历史无货位散货与正常上架散货均按余额行预占。
    private static final String PACKING_LOCATION = """
            LEFT JOIN warehouse_location slot ON slot.location_id=bal.location_id
             AND slot.warehouse_id=bal.warehouse_id AND slot.status=1 AND slot.deleted=0
             AND (slot.product_id IS NULL OR slot.product_id=bal.product_id)
             AND slot.location_type NOT REGEXP '待验|待检|隔离|不合格|quarantine|pending|reject|待上架|staging'
            """;
    private static final String VALID_LOCATION = " AND (bal.location_id IS NULL OR slot.location_id IS NOT NULL)\n";

    private final JdbcTemplate jdbcTemplate;
    private final SupplyChainSupport support;
    private final QuotaPackageTraceFlowService traceFlowService;
    private final QuotaPermissionGuard permissionGuard;
    private final QuotaPackagePricingService quotaPricing;

    public PackingTaskService(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
        this(jdbcTemplate, support,
                new QuotaPackageTraceFlowService(jdbcTemplate, support, OperatorContext::system),
                new QuotaPermissionGuard(jdbcTemplate, OperatorContext::system));
    }

    @Autowired
    public PackingTaskService(JdbcTemplate jdbcTemplate, SupplyChainSupport support,
                              QuotaPackageTraceFlowService traceFlowService,
                              QuotaPermissionGuard permissionGuard) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.traceFlowService = traceFlowService;
        this.permissionGuard = permissionGuard;
        this.quotaPricing = new QuotaPackagePricingService(jdbcTemplate);
    }

    public Map<String, Object> packingOptions() {

        List<Map<String, Object>> warehouses = jdbcTemplate.queryForList("""
                SELECT warehouse_name AS warehouseName, warehouse_type AS warehouseType
                 FROM warehouse
                 WHERE deleted = 0 AND status = 1
                   AND (warehouse_type = 'central' OR warehouse_type LIKE '%一级%' OR warehouse_type LIKE '%中心%')
                 ORDER BY warehouse_id
                """);
        Object candidates = packableLooseStock(Map.of("page", "1", "size", "200")).get("rows");
        return Map.of("warehouses", warehouses, "candidates", candidates);
    }

    /** Paged stock projection; quantities remain owned by inventory movement and reservations. */
    public Map<String, Object> packableLooseStock(Map<String, String> params) {
        PageRequest page = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder filters = new StringBuilder();
        appendLike(filters, args, "p.product_code", params.get("productCode"));
        appendLike(filters, args, "p.product_name", params.get("productName"));
        appendLike(filters, args, "w.warehouse_name", params.get("warehouseName"));
        boolean summary = "summary".equals(params.get("view"));
        if (!isBlank(params.get("warehouseId"))) {
            filters.append(" AND w.warehouse_id = ?");
            args.add(Long.valueOf(params.get("warehouseId").trim()));
        }
        if (!isBlank(params.get("productId"))) {
            filters.append(" AND p.product_id = ?");
            args.add(Long.valueOf(params.get("productId").trim()));
        }
        String projection = summary ? """
                       COUNT(DISTINCT ib.batch_id) AS batchCount,
                       MAX(spec.quantity) AS packageQuantity,
                       FLOOR(SUM(bal.available_qty) / NULLIF(MAX(spec.quantity),0)) AS packableCount
                """ : """
                       ib.system_batch_no AS systemBatchNo, ib.production_batch_no AS productionBatchNo,
                       DATE_FORMAT(ib.expire_date, '%Y-%m-%d') AS expireDate, ib.batch_unit_price AS batchUnitPrice
                """;
        String query = """
                SELECT w.warehouse_id AS warehouseId, w.warehouse_name AS warehouseName,
                       p.product_id AS productId, p.product_code AS productCode, p.product_name AS productName,
                       SUM(bal.available_qty) AS availableQty, SUM(COALESCE(r.qty,0)) AS reservedQty,
                """ + projection + """
                  FROM inventory_balance bal
                """ + PACKING_LOCATION + """
                  JOIN warehouse w ON w.warehouse_id = bal.warehouse_id
                  JOIN product p ON p.product_id = bal.product_id
                  JOIN inventory_batch ib ON ib.batch_id = bal.batch_id AND ib.product_id=bal.product_id
                  LEFT JOIN (SELECT balance_id,SUM(reserved_qty) qty FROM quota_packing_task_reservation
                              WHERE status='reserved' GROUP BY balance_id) r ON r.balance_id=bal.balance_id
                  LEFT JOIN (SELECT i.product_id, MAX(i.quantity) quantity
                               FROM quota_package_template t JOIN quota_package_template_item i ON i.template_id=t.template_id
                              WHERE t.status=1 AND t.deleted=0 AND t.is_current=1 AND t.dept_id IS NULL AND i.deleted=0
                              GROUP BY i.product_id HAVING COUNT(*)=1) spec ON spec.product_id=p.product_id
                 WHERE p.is_quota_managed = 1 AND p.is_high_value = 0 AND p.is_cold_chain = 0
                   AND w.deleted = 0 AND w.status = 1
                   AND (w.warehouse_type = 'central' OR w.warehouse_type LIKE '%一级%' OR w.warehouse_type LIKE '%中心%')
                   AND p.deleted = 0 AND p.status = 1
                   AND (ib.expire_date IS NULL OR ib.expire_date >= CURRENT_DATE)
                   AND (bal.available_qty > 0 OR r.qty > 0)
                """ + VALID_LOCATION + filters + " GROUP BY w.warehouse_id, p.product_id" + (summary ? """
                       , CAST(TRIM(ib.production_batch_no) AS BINARY), ib.supplier_id,
                         ib.ownership_type, ib.settlement_mode,
                         CASE WHEN NULLIF(TRIM(ib.production_batch_no),'') IS NULL OR ib.supplier_id IS NULL
                                   OR ib.ownership_type IS NULL OR ib.settlement_mode IS NULL THEN ib.batch_id END
                """ : ", ib.batch_id");
        String order = "p.product_name, w.warehouse_name, w.warehouse_id, p.product_id, ib.expire_date IS NULL, ib.expire_date, ib.batch_id";
        if (summary) {
            query = """
                    SELECT warehouseId, warehouseName, productId, productCode, productName,
                           SUM(availableQty) AS availableQty, SUM(reservedQty) AS reservedQty,
                           SUM(batchCount) AS batchCount, MAX(packageQuantity) AS packageQuantity,
                           SUM(packableCount) AS packableCount
                      FROM (
                    """ + query + ") lots GROUP BY warehouseId, warehouseName, productId, productCode, productName";
            order = "productName, warehouseName, warehouseId, productId";
        }
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM (" + query + ") stock", Long.class, args.toArray());
        args.add(page.size());
        args.add(page.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(query
                + " ORDER BY " + order
                + " LIMIT ? OFFSET ?", args.toArray());
        return PageResponse.of(rows, total == null ? 0L : total, page);
    }

    public Map<String, Object> tasks(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        appendLike(where, args, "qpt.task_no", params.get("taskNo"));
        appendLike(where, args, "t.template_code", params.get("templateCode"));
        appendLike(where, args, "p.product_code", params.get("productCode"));
        appendLike(where, args, "p.product_name", params.get("productName"));
        appendLike(where, args, "w.warehouse_name", params.get("warehouseName"));
        if (!isBlank(params.get("status"))) {
            where.append(" AND qpt.status = ?");
            args.add(params.get("status").trim());
        }
        String fromClause = """
                  FROM quota_packing_task qpt
                  JOIN quota_package_template t ON t.template_id = qpt.template_id
                  JOIN warehouse w ON w.warehouse_id = qpt.warehouse_id
                  JOIN product p ON p.product_id = qpt.product_id
                  LEFT JOIN quota_packing_task_reservation qptr ON qptr.task_id = qpt.task_id
                  LEFT JOIN inventory_batch ib ON ib.batch_id = qptr.batch_id
                """;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT qpt.task_id) " + fromClause + where,
                Long.class, args.toArray());

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT qpt.task_no AS taskNo, qpt.status, qpt.planning_source AS planningSource, t.template_code AS templateCode,
                       t.template_name AS templateName, w.warehouse_name AS warehouseName,
                       p.product_code AS productCode, p.product_name AS productName,
                       qpt.package_count AS packageCount, qpt.package_quantity AS packageQuantity,
                       qpt.planned_loose_qty AS plannedLooseQty, qpt.reserved_loose_qty AS reservedLooseQty,
                       qpt.remark, DATE_FORMAT(qpt.create_time, '%Y-%m-%d %H:%i') AS createTime,
                       DATE_FORMAT(qpt.confirm_time, '%Y-%m-%d %H:%i') AS confirmTime,
                       DATE_FORMAT(qpt.cancel_time, '%Y-%m-%d %H:%i') AS cancelTime,
                       GROUP_CONCAT(CONCAT(ib.system_batch_no, ':',
                            TRIM(TRAILING '.' FROM TRIM(TRAILING '0' FROM qptr.reserved_qty + 0)))
                            ORDER BY ib.expire_date SEPARATOR '; ') AS reservationSummary
                  FROM quota_packing_task qpt
                  JOIN quota_package_template t ON t.template_id = qpt.template_id
                  JOIN warehouse w ON w.warehouse_id = qpt.warehouse_id
                  JOIN product p ON p.product_id = qpt.product_id
                  LEFT JOIN quota_packing_task_reservation qptr ON qptr.task_id = qpt.task_id
                  LEFT JOIN inventory_batch ib ON ib.batch_id = qptr.batch_id
                """ + where + " GROUP BY qpt.task_id ORDER BY qpt.create_time DESC, qpt.task_id DESC LIMIT ? OFFSET ?",
                queryArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    public Map<String,Object> currentSafety(String warehouseName,String templateCode) {
        permissionGuard.require("quota-safety-stock:write");
        var template=findTemplate(templateCode,false);
        var result=jdbcTemplate.queryForList("""
                SELECT minimum_packages AS minimum,target_packages AS target FROM quota_finished_safety
                 WHERE warehouse_id=? AND template_id=?
                """,findWarehouseId(warehouseName),template.get("templateId"));
        return result.isEmpty()?Map.of("minimum",0,"target",0):result.get(0);
    }

    public record Safety(String warehouseName,String templateCode,int minimum,int target) {}

    @Transactional
    public Map<String,Object> finishedSafety(Safety input) {
        permissionGuard.require("quota-safety-stock:write");
        if (isBlank(input.warehouseName()) || isBlank(input.templateCode()) || input.minimum()<0
                || input.target()<input.minimum() || (input.minimum()==0 && input.target()!=0))
            throw new IllegalArgumentException("请选择一级库、模板并核对成品上下限");
        var template=findTemplate(input.templateCode(),true);
        long warehouse=findWarehouseId(input.warehouseName());
        long id=((Number)template.get("templateId")).longValue();
        jdbcTemplate.update("""
            INSERT INTO quota_finished_safety(warehouse_id,template_id,minimum_packages,target_packages)
            VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE minimum_packages=?,target_packages=?
            """,warehouse,id,input.minimum(),input.target(),input.minimum(),input.target());
        support.writeAudit("quota_package","finished_safety",id,input.templateCode(),input.toString());
        return Map.of("saved",true);
    }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void planDemand(long warehouse,long template,long product,boolean safety) {
        quotaPricing.lockProduct(product);
        var sizes=jdbcTemplate.queryForList("""
            SELECT i.quantity FROM quota_package_template t JOIN quota_package_template_item i USING(template_id)
              JOIN product p USING(product_id) JOIN warehouse w ON w.warehouse_id=?
             WHERE t.template_id=? AND i.product_id=? AND t.deleted=0 AND i.deleted=0 AND t.status=1
               AND t.is_current=1 AND w.deleted=0 AND w.status=1 AND p.status=1 AND p.deleted=0
               AND (w.warehouse_type='central' OR w.warehouse_type LIKE '%一级%' OR w.warehouse_type LIKE '%中心%')
             FOR SHARE
            """,BigDecimal.class,warehouse,template,product);
        if(sizes.size()!=1 || sizes.get(0).signum()<=0)return;
        var size=sizes.get(0);
        long required=jdbcTemplate.queryForObject("""
            SELECT COALESCE(SUM(CEIL((i.quantity-i.picked_quantity)/i.quota_package_quantity)),0)
              FROM department_requisition_item i JOIN department_requisition r USING(requisition_id)
             WHERE r.source_warehouse_id=? AND i.quota_template_id=? AND i.product_id=?
               AND i.item_type='quota_package' AND r.status IN ('approved','partial_picked')
               AND i.quantity>i.picked_quantity AND i.quota_package_quantity=?
            """,Long.class,warehouse,template,product,size);
        long supply=jdbcTemplate.queryForObject("""
            SELECT (SELECT COUNT(*) FROM quota_package_label qpl WHERE warehouse_id=? AND template_id=?
                     AND status IN ('pending_print','available') AND %s)
                 + (SELECT COALESCE(SUM(package_count),0) FROM quota_packing_task
                     WHERE warehouse_id=? AND template_id=? AND status IN ('pending_confirm','need_recalculate'))
            """.formatted(QuotaPackageSources.SINGLE_LOT_FOR_QPL),Long.class,warehouse,template,warehouse,template);
        if(safety) {
            var rules=jdbcTemplate.queryForList("""
                SELECT minimum_packages,target_packages FROM quota_finished_safety
                 WHERE warehouse_id=? AND template_id=? AND minimum_packages>0 FOR SHARE
                """,warehouse,template);
            if(rules.isEmpty() || supply-required>=((Number)rules.get(0).get("minimum_packages")).longValue()) return;
            required+=((Number)rules.get(0).get("target_packages")).longValue();
        }
        if(required<=supply)return;
        new com.hospital.spd.masterdata.service.ProductTraceabilityPolicy(jdbcTemplate).requirePackageProduct(product,true);
        var plan=packingPlan(looseStock(warehouse,product),size);
        long count=required-supply;
        String no=support.nextNo(QUOTA_PACKING_TASK);
        String note=(safety?"一级库成品预警":"科室申领缺口")+"，建单时可制包数 "+plan.packableQty().divideToIntegralValue(size).toPlainString()+"，待分配";
        jdbcTemplate.update("""
            INSERT INTO quota_packing_task(task_no,template_id,warehouse_id,product_id,package_count,package_quantity,
                    planned_loose_qty,reserved_loose_qty,status,remark,planning_source)
            VALUES(?,?,?,?,?,?,?,0,'need_recalculate',?,?)
            """,no,template,warehouse,product,count,size,size.multiply(BigDecimal.valueOf(count)),note,safety?"safety":"requisition");
        support.writeAudit("quota_package","plan_demand",template,no,note);
    }

    @Transactional
    public Map<String, Object> createTask(PackingTaskRequest request) {
        permissionGuard.require("quota-packing-task:create");

        BigDecimal packageCount = positiveWholeNumber(request.packageCount(), "packing package count must be a whole number greater than zero");
        Map<String, Object> discoveredTemplate = findTemplate(request.templateCode(), false);
        Long productId = ((Number) discoveredTemplate.get("productId")).longValue();
        quotaPricing.lockProduct(productId);
        Map<String, Object> template = findTemplate(request.templateCode(), true);
        long templateId = ((Number) template.get("templateId")).longValue();
        if (request.expectedTemplateId() != null && request.expectedTemplateId() != templateId) {
            return Map.of("created", false, "requiresConfirmation", true,
                    "requestedPackageCount", packageCount, "latestTemplate", template);
        }
        if (productId != ((Number) template.get("productId")).longValue()) {
            throw new IllegalArgumentException("打包模板关联商品已变化，请重新提交");
        }
        Long warehouseId = findWarehouseId(request.warehouseName());
        BigDecimal packageQuantity = com.hospital.spd.common.QuantityRules.positive((BigDecimal) template.get("quantity"), "包内数量");
        new com.hospital.spd.masterdata.service.ProductTraceabilityPolicy(jdbcTemplate).requirePackageProduct(productId, true);
        PackingPlan plan = packingPlan(looseStock(warehouseId, productId), packageQuantity);
        BigDecimal packableCount = plan.packableQty().divideToIntegralValue(packageQuantity).min(packageCount);
        if (packableCount.compareTo(BigDecimal.ONE) < 0) {
            throw new IllegalArgumentException("同生产批号散货库存不足 1 包，无法创建打包任务");
        }
        boolean requiresConfirmation = request.allowPartial()
                ? request.expectedPackableCount() == null || request.expectedPackableCount().compareTo(packableCount) != 0
                : packableCount.compareTo(packageCount) < 0;
        if (requiresConfirmation) {
            Map<String, Object> preview = new LinkedHashMap<>();
            preview.put("created", false);
            preview.put("requiresConfirmation", true);
            preview.put("requestedPackageCount", packageCount);
            preview.put("packablePackageCount", packableCount);
            preview.put("availableLooseQty", plan.availableQty());
            preview.put("shortagePackageCount", packageCount.subtract(packableCount));
            return preview;
        }
        return reserveTask(request, packageCount, packableCount, templateId, warehouseId, productId, packageQuantity, plan);
    }

    private Map<String,Object> reserveTask(PackingTaskRequest request, BigDecimal packageCount,
            BigDecimal packableCount, long templateId, long warehouseId, long productId,
            BigDecimal packageQuantity, PackingPlan plan) {
        BigDecimal plannedLooseQty = packageQuantity.multiply(packableCount);
        String taskNo = support.nextNo(QUOTA_PACKING_TASK);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO quota_packing_task (
                      task_no, template_id, warehouse_id, product_id, package_count, package_quantity,
                      planned_loose_qty, reserved_loose_qty, status, remark
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending_confirm', ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, taskNo);
            ps.setLong(2, templateId);
            ps.setLong(3, warehouseId);
            ps.setLong(4, productId);
            ps.setBigDecimal(5, packableCount);
            ps.setBigDecimal(6, packageQuantity);
            ps.setBigDecimal(7, plannedLooseQty);
            ps.setBigDecimal(8, plannedLooseQty);
            ps.setString(9, nullIfBlank(request.remark()));
            return ps;
        }, keyHolder);
        Long taskId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        reservePlan(taskId, plan, plannedLooseQty, null);
        support.writeAudit("quota_package", "create_quota_pack_task", taskId, taskNo, "create packing task and reserve loose stock");
        return Map.of(
                "created", true,
                "requiresConfirmation", false,
                "taskNo", taskNo,
                "requestedPackageCount", packageCount,
                "packageCount", packableCount,
                "plannedLooseQty", plannedLooseQty,
                "reservedLooseQty", plannedLooseQty);
    }

    @Transactional
    public Map<String, Object> confirmTask(String taskNo) {
        permissionGuard.require("quota-packing-task:confirm");
        quotaPricing.lockPackingProduct(taskNo);

        Map<String, Object> task = findPackingTaskForUpdate(taskNo);
        if (!"pending_confirm".equals(String.valueOf(task.get("status")))) {
            throw new IllegalArgumentException("只有待确认的打包任务可以确认");
        }
        requirePackingEligibility(task);
        Long warehouseId = ((Number) task.get("warehouseId")).longValue();
        BigDecimal planned = (BigDecimal) task.get("plannedLooseQty");
        BigDecimal expected = ((BigDecimal)task.get("packageCount")).multiply((BigDecimal)task.get("packageQuantity"));
        if (expected.signum() <= 0 || expected.compareTo(planned) != 0) {
            throw new IllegalStateException("计划散货数量与包数、包规不一致，请核对任务");
        }
        long taskId = ((Number) task.get("taskId")).longValue();
        List<Map<String, Object>> consumed = validateLockedReservations(taskId, planned, (BigDecimal) task.get("packageQuantity"));
        consumeReservedLoose(taskId, consumed, warehouseId, ((Number) task.get("productId")).longValue());
        int packageCount = ((BigDecimal) task.get("packageCount")).intValueExact();
        List<BigDecimal> sourceRemaining = new ArrayList<>();
        for (Map<String, Object> row : consumed) {
            sourceRemaining.add((BigDecimal) row.get("reservedQty"));
        }
        int sourceIndex = 0;
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < packageCount; i++) {
            String labelNo = support.nextNo(QUOTA_PACKAGE_LABEL);
            Long labelId = insertLabel(labelNo, task);
            sourceIndex = insertLabelSources(labelId, consumed, sourceRemaining, sourceIndex,
                    (BigDecimal) task.get("packageQuantity"), warehouseId);
            quotaPricing.initializePackage(labelId, ((Number) task.get("productId")).longValue());
            support.writePackageEvent(jdbcTemplate, labelId, "pack_confirm", null, "pending_print", (BigDecimal) task.get("packageQuantity"), "pack confirmed and label waits for print");
            labels.add(labelNo);
        }
        int updated = jdbcTemplate.update("""
                UPDATE quota_packing_task
                   SET status = 'confirmed', confirm_time = NOW()
                 WHERE task_no = ? AND status = 'pending_confirm'
                """, taskNo);
        if (updated != 1) {
            throw new IllegalArgumentException("打包任务状态已变更，请刷新后重试");
        }
        support.writeAudit("quota_package", "confirm_quota_pack_task", ((Number) task.get("taskId")).longValue(), taskNo, "confirm packing task and generate labels");
        return Map.of("taskNo", taskNo, "labels", labels);
    }

    @Transactional
    public Map<String, Object> cancelTask(String taskNo, PackageActionRequest request) {
        permissionGuard.require("quota-packing-task:cancel");

        Map<String, Object> task = findPackingTaskForUpdate(taskNo);
        if (!List.of("pending_confirm","need_recalculate").contains(String.valueOf(task.get("status")))) {
            throw new IllegalArgumentException("只有待确认或待重算的打包任务可以取消");
        }
        Long taskId = ((Number) task.get("taskId")).longValue();
        releaseReservations(taskId);
        int updated = jdbcTemplate.update("""
                UPDATE quota_packing_task
                   SET status = 'cancelled', reserved_loose_qty = 0, cancel_time = NOW(), remark = COALESCE(?, remark)
                 WHERE task_id = ? AND status IN ('pending_confirm','need_recalculate')
                """, nullIfBlank(request == null ? null : request.reason()), taskId);
        if (updated != 1) throw new IllegalArgumentException("打包任务状态已变更，请刷新后重试");
        support.writeAudit("quota_package", "cancel_quota_pack_task", taskId, taskNo, "cancel packing task and release reservation");
        return Map.of("taskNo", taskNo, "status", "cancelled");
    }

    @Transactional
    public Map<String, Object> terminateTask(String taskNo, PackageActionRequest request) {
        permissionGuard.require("quota-packing-task:terminate");

        Map<String, Object> task = findPackingTaskForUpdate(taskNo);
        String status = String.valueOf(task.get("status"));
        if (!"pending_confirm".equals(status) && !"need_recalculate".equals(status) && !"confirmed".equals(status)) {
            throw new IllegalArgumentException("只有待确认、需重算或已确认的打包任务可以终止");
        }

        Long taskId = ((Number) task.get("taskId")).longValue();
        String reason = isBlank(request == null ? null : request.reason())
                ? "terminate packing task and rollback stock to loose inventory"
                : request.reason().trim();
        BigDecimal restoredLooseQty = BigDecimal.ZERO;
        if ("confirmed".equals(status)) {
            Integer irreversible = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM quota_package_label
                     WHERE task_id = ? AND status NOT IN ('pending_print', 'available', 'void')
                     FOR UPDATE
                    """, Integer.class, taskId);
            if (irreversible != null && irreversible > 0) {
                throw new IllegalArgumentException("已有定数包进入配送、签收、消耗或结算流程，不能终止");
            }
            restoredLooseQty = restoreConfirmedTaskLabels(task, reason);
            jdbcTemplate.update("""
                    UPDATE quota_packing_task_reservation
                       SET status = 'terminated'
                     WHERE task_id = ? AND status = 'consumed'
                    """, taskId);
        } else {
            releaseReservations(taskId, "terminated");
            restoredLooseQty = (BigDecimal) task.get("reservedLooseQty");
        }

        jdbcTemplate.update("""
                UPDATE quota_packing_task
                   SET status = 'terminated', reserved_loose_qty = 0, cancel_time = NOW(), remark = COALESCE(?, remark)
                 WHERE task_id = ? AND status = ?
                """, reason, taskId, status);
        support.writeAudit("quota_package", "terminate_quota_pack_task", taskId, taskNo,
                "terminate packing task and rollback stock to loose inventory");
        return Map.of("taskNo", taskNo, "status", "terminated", "restoredLooseQty", restoredLooseQty);
    }

    @Transactional
    public Map<String, Object> recalculateTask(String taskNo) {
        permissionGuard.require("quota-packing-task:recalculate");

        Map<String, Object> task = findPackingTaskForUpdate(taskNo);
        String status = String.valueOf(task.get("status"));
        if (!"pending_confirm".equals(status) && !"need_recalculate".equals(status)) {
            throw new IllegalArgumentException("只有待确认或需重算的打包任务可以重算");
        }
        Long taskId = ((Number) task.get("taskId")).longValue();
        requirePackingEligibility(task);
        Long warehouseId = ((Number) task.get("warehouseId")).longValue();
        Long productId = ((Number) task.get("productId")).longValue();
        BigDecimal plannedLooseQty = (BigDecimal) task.get("plannedLooseQty");
        releaseReservations(taskId);
        Long original = reworkLabel(taskId);
        var quantity = (BigDecimal) task.get("packageQuantity");
        PackingPlan plan = original == null ? packingPlan(looseStock(warehouseId, productId), quantity)
                : reworkPlan(original, warehouseId, productId, quantity);
        if (plan.packableQty().compareTo(plannedLooseQty) < 0) {
            jdbcTemplate.update("UPDATE quota_packing_task SET status = 'need_recalculate', reserved_loose_qty = 0 WHERE task_id = ?", taskId);
            return Map.of("taskNo", taskNo, "status", "need_recalculate", "reservedLooseQty", BigDecimal.ZERO);
        }
        reservePlan(taskId, plan, plannedLooseQty, null);
        jdbcTemplate.update("UPDATE quota_packing_task SET status = 'pending_confirm', reserved_loose_qty = ? WHERE task_id = ?",
                plannedLooseQty, taskId);
        support.writeAudit("quota_package", "recalculate_quota_pack_task", taskId, taskNo, "recalculate packing reservation");
        return Map.of("taskNo", taskNo, "reservedLooseQty", plannedLooseQty);
    }

    public List<Map<String, Object>> taskReservations(String taskNo) {

        List<Long> taskIds = jdbcTemplate.queryForList("SELECT task_id FROM quota_packing_task WHERE task_no = ?",
                Long.class, taskNo.trim());
        if (taskIds.isEmpty()) {
            throw new IllegalArgumentException("打包任务 " + taskNo + " 不存在");
        }
        Long taskId = taskIds.get(0);
        return jdbcTemplate.queryForList("""
                SELECT qptr.reservation_id AS reservationId, ib.system_batch_no AS systemBatchNo,
                       ib.production_batch_no AS productionBatchNo, DATE_FORMAT(ib.expire_date, '%Y-%m-%d') AS expireDate,
                       qptr.reserved_qty AS reservedQty, qptr.unit_price AS unitPrice,
                       DATE_FORMAT(qptr.create_time, '%Y-%m-%d %H:%i') AS createTime
                  FROM quota_packing_task_reservation qptr
                  JOIN inventory_batch ib ON ib.batch_id = qptr.batch_id
                 WHERE qptr.task_id = ?
                 ORDER BY ib.expire_date IS NULL, ib.expire_date, ib.batch_id
                """, taskId);
    }

    public List<Map<String, Object>> labelWarehouses() {
        return jdbcTemplate.queryForList("""
                SELECT w.warehouse_id AS warehouseId, w.warehouse_name AS warehouseName, w.warehouse_code AS warehouseCode
                  FROM warehouse w WHERE EXISTS (SELECT 1 FROM quota_package_label l WHERE l.warehouse_id=w.warehouse_id)
                 ORDER BY w.warehouse_name, w.warehouse_id
                """);
    }

    public Map<String, Object> labels(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder("""
                 WHERE 1 = 1
                """);
        if (!isBlank(params.get("warehouseId"))) {
            where.append(" AND qpl.warehouse_id = ?");
            args.add(Long.valueOf(params.get("warehouseId").trim()));
        }
        appendLike(where, args, "w.warehouse_name", params.get("warehouseName"));
        if ("1".equals(params.get("mixedLot"))) {
            where.append(" AND NOT (").append(QuotaPackageSources.SINGLE_LOT_FOR_QPL).append(")");
        }
        appendLike(where, args, "qpl.label_no", params.get("labelNo"));
        appendLike(where, args, "t.template_code", params.get("templateCode"));
        appendLike(where, args, "p.product_code", params.get("productCode"));
        appendLike(where, args, "p.product_name", params.get("productName"));
        appendLike(where, args, "d.dept_name", params.get("deptName"));
        if (!isBlank(params.get("status"))) {
            where.append(" AND qpl.status = ?");
            args.add(params.get("status").trim());
        }

        String fromClause = """
                  FROM quota_package_label qpl
                  JOIN quota_package_template t ON t.template_id = qpl.template_id
                  JOIN warehouse w ON w.warehouse_id = qpl.warehouse_id
                  LEFT JOIN sys_dept d ON d.dept_id = w.dept_id
                  JOIN product p ON p.product_id = qpl.product_id
                  LEFT JOIN quota_package_label_source qpls ON qpls.label_id = qpl.label_id
                  LEFT JOIN inventory_batch ib ON ib.batch_id = qpls.batch_id
                """;
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT qpl.label_id) " + fromClause + where,
                Long.class, args.toArray());

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT qpl.label_no AS labelNo, qpl.status, qpl.warehouse_id AS warehouseId, t.template_code AS templateCode,
                       t.template_name AS templateName, w.warehouse_name AS warehouseName,
                       p.product_code AS productCode, p.product_name AS productName,
                       qpl.package_quantity AS packageQuantity, qpl.print_count AS printCount,
                       IF((__SINGLE_LOT__),0,1) AS mixedLot,
                       GROUP_CONCAT(CONCAT(COALESCE(ib.production_batch_no,'—'), ':', qpls.source_qty + 0)
                                    ORDER BY qpls.source_id SEPARATOR '; ') AS sourceLots,
                       MAX(rt.task_no) AS reworkTaskNo, MAX(rt.status) AS reworkTaskStatus,
                       MAX(nl.label_no) AS repackedLabelNo,
                       CASE WHEN MAX(rw.label_id) IS NULL THEN NULL
                            WHEN MAX(rt.status)='confirmed' THEN 'completed'
                            WHEN MAX(rt.status) IN ('pending_confirm','need_recalculate') THEN 'reserved'
                            ELSE 'awaiting_repack' END AS reworkState,
                       qpl.settlement_unit_price AS settlementUnitPrice,
                       ROUND(qpl.package_quantity * qpl.settlement_unit_price, 2) AS settlementPackagePrice,
                       qpl.catalog_price_version AS catalogPriceVersion,
                       DATE_FORMAT(qpl.update_time, '%Y-%m-%d %H:%i:%s') AS updateTime,
                       DATE_FORMAT(qpl.create_time, '%Y-%m-%d %H:%i') AS createTime,
                       GROUP_CONCAT(CONCAT(ib.system_batch_no, ':',
                            TRIM(TRAILING '.' FROM TRIM(TRAILING '0' FROM qpls.source_qty + 0)))
                            ORDER BY ib.expire_date SEPARATOR '; ') AS sourceBatches
                  FROM quota_package_label qpl
                  JOIN quota_package_template t ON t.template_id = qpl.template_id
                  JOIN warehouse w ON w.warehouse_id = qpl.warehouse_id
                  LEFT JOIN sys_dept d ON d.dept_id = w.dept_id
                  JOIN product p ON p.product_id = qpl.product_id
                  LEFT JOIN quota_package_rework rw ON rw.label_id=qpl.label_id
                  LEFT JOIN quota_packing_task rt ON rt.task_id=rw.task_id
                  LEFT JOIN quota_package_label nl ON nl.task_id=rt.task_id
                  LEFT JOIN quota_package_label_source qpls ON qpls.label_id = qpl.label_id
                  LEFT JOIN inventory_batch ib ON ib.batch_id = qpls.batch_id
                """.replace("__SINGLE_LOT__", QuotaPackageSources.SINGLE_LOT_FOR_QPL) + where
                        + " GROUP BY qpl.label_id ORDER BY qpl.create_time DESC, qpl.label_id DESC LIMIT ? OFFSET ?",
                queryArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    @Transactional
    public Map<String, Object> printLabel(String labelNo) {
        return printLabel(labelNo, null);
    }

    @Transactional
    public Map<String, Object> printLabel(String labelNo, Integer expectedPrintCount) {
        permissionGuard.require("quota-package-label:print");
        Map<String, Object> label;
        try {
            label = jdbcTemplate.queryForMap("""
                    SELECT label_id AS labelId, label_no AS labelNo, status, package_quantity AS packageQuantity,
                           print_count AS printCount
                      FROM quota_package_label
                     WHERE label_no = ?
                       FOR UPDATE
                    """, labelNo);
        } catch (org.springframework.dao.EmptyResultDataAccessException ex) {
            throw new IllegalArgumentException("定数包标签不存在");
        }
        int recorded = ((Number) label.get("printCount")).intValue();
        if (expectedPrintCount != null && recorded != expectedPrintCount) {
            throw new IllegalArgumentException("打印次数已变化，请刷新标签后再操作");
        }
        String statusBefore = String.valueOf(label.get("status"));
        if (!"pending_print".equals(statusBefore) && !"available".equals(statusBefore)) {
            throw new IllegalArgumentException("只有待打印或可用的定数包标签可以打印");
        }
        Long labelId = ((Number) label.get("labelId")).longValue();
        QuotaPackageSources.requireSingleLot(jdbcTemplate, labelId);
        jdbcTemplate.update("""
                UPDATE quota_package_label
                   SET status = 'available', print_count = print_count + 1, version = version + 1
                 WHERE label_id = ? AND status IN ('pending_print', 'available')
                """, labelId);
        support.writePackageEvent(jdbcTemplate, labelId, "label_print", statusBefore, "available",
                (BigDecimal) label.get("packageQuantity"), "print quota package label");
        traceFlowService.transitionLabel(labelId, "in_stock", "quota_pack_print", "定数包标签打印",
                labelNo, null, null, "打印定数包唯一码标签", 20);
        support.writeAudit("quota_package", "print_quota_label", labelId, labelNo, "print quota package label");
        Integer printCount = label.get("printCount") instanceof Number number ? number.intValue() + 1 : 1;
        return Map.of("labelNo", labelNo, "status", "available", "printCount", printCount);
    }

    @Transactional
    public Map<String, Object> unpack(String labelNo, PackageActionRequest request) {
        return restoreLabel(labelNo, request, false);
    }

    @Transactional
    public Map<String,Object> rework(String labelNo, PackageActionRequest request) {
        return restoreLabel(labelNo, request, true);
    }

    @Transactional
    public Map<String,Object> repack(String labelNo) {
        permissionGuard.require("quota-packing-task:create");
        var rows = jdbcTemplate.queryForList("""
                SELECT q.label_id, q.product_id, q.package_quantity, q.warehouse_id,
                       t.template_code, w.warehouse_name, prior.status AS prior_status
                  FROM quota_package_label q JOIN quota_package_rework r USING(label_id)
                  JOIN quota_package_template t ON t.template_id=q.template_id
                  JOIN warehouse w ON w.warehouse_id=q.warehouse_id
                  LEFT JOIN quota_packing_task prior ON prior.task_id=r.task_id
                 WHERE q.label_no=? AND q.status='void' FOR UPDATE
                """, labelNo);
        if (rows.isEmpty()) throw new IllegalArgumentException("请先核验混批包并完成拆包");
        var row = rows.get(0);
        if (row.get("prior_status") != null && !List.of("cancelled","terminated").contains(row.get("prior_status"))) {
            throw new IllegalArgumentException("该包已有重组任务，请勿重复创建");
        }
        long labelId = ((Number) row.get("label_id")).longValue();
        long productId = ((Number) row.get("product_id")).longValue();
        long warehouseId = ((Number) row.get("warehouse_id")).longValue();
        BigDecimal quantity = (BigDecimal) row.get("package_quantity");
        quotaPricing.lockProduct(productId);
        var template = findTemplate((String) row.get("template_code"), true);
        if (((Number)template.get("productId")).longValue() != productId
                || quantity.compareTo((BigDecimal)template.get("quantity")) != 0) {
            throw new IllegalArgumentException("当前模板商品或包规已变化，不能按原包规重组");
        }
        requirePackingEligibility(Map.of("warehouseId", warehouseId, "productId", productId));
        var plan = reworkPlan(labelId, warehouseId, productId, quantity);
        if (plan.packableQty().compareTo(quantity) < 0) {
            throw new IllegalArgumentException("原批次及同生产批号可用散货不足一包，已拆散货保留，补足后可重试");
        }
        var request = new PackingTaskRequest((String)row.get("template_code"), (String)row.get("warehouse_name"),
                BigDecimal.ONE, "混批拆包重组 " + labelNo);
        var result = reserveTask(request, BigDecimal.ONE, BigDecimal.ONE, ((Number)template.get("templateId")).longValue(),
                warehouseId, productId, quantity, plan);
        jdbcTemplate.update("""
                UPDATE quota_package_rework SET task_id=(SELECT task_id FROM quota_packing_task WHERE task_no=?)
                 WHERE label_id=?
                """, result.get("taskNo"), labelId);
        support.writeAudit("quota_package", "repack_quota_label", labelId, labelNo, "重组任务 " + result.get("taskNo"));
        return result;
    }

    private Long reworkLabel(long taskId) {
        return jdbcTemplate.queryForObject("SELECT MAX(label_id) FROM quota_package_rework WHERE task_id=?", Long.class, taskId);
    }

    private PackingPlan reworkPlan(long labelId, long warehouseId, long productId, BigDecimal quantity) {
        var original = jdbcTemplate.queryForList(
                "SELECT batch_id FROM quota_package_label_source WHERE label_id=? FOR UPDATE", Long.class, labelId);
        var stock = looseStock(warehouseId, productId);
        var lots = new java.util.HashSet<Lot>();
        var eligible = new ArrayList<Map<String,Object>>();
        for (var row : stock) {
            if (original.contains(((Number)row.get("batchId")).longValue())) {
                lots.add(Lot.of(row));
                eligible.add(row);
            }
        }
        for (var row : stock) {
            if (!original.contains(((Number)row.get("batchId")).longValue()) && lots.contains(Lot.of(row))) {
                eligible.add(row);
            }
        }
        return packingPlan(eligible, quantity);
    }

    private Map<String,Object> restoreLabel(String labelNo, PackageActionRequest request, boolean mixed) {
        permissionGuard.require("quota-label-unpack:write");
        String reason = nullIfBlank(request == null ? null : request.reason());
        if (reason != null && reason.codePointCount(0, reason.length()) > 500) {
            throw new IllegalArgumentException("备注不能超过 500 字");
        }

        Map<String, Object> label;
        try {
            label = jdbcTemplate.queryForMap("""
                    SELECT label_id AS labelId, label_no AS labelNo, status, warehouse_id AS warehouseId,
                           product_id AS productId, package_quantity AS packageQuantity
                      FROM quota_package_label
                     WHERE label_no = ?
                       FOR UPDATE
                    """, labelNo);
        } catch (org.springframework.dao.EmptyResultDataAccessException ex) {
            throw new IllegalArgumentException("定数包标签不存在");
        }
        if (mixed && (reason == null || reason.isBlank())) throw new IllegalArgumentException("请填写实物核验说明");
        String before = String.valueOf(label.get("status"));
        if (!"available".equals(before) && !(mixed && "pending_print".equals(before))) {
            throw new IllegalArgumentException("只有可用的定数包标签可以解包");
        }
        Long labelId = ((Number) label.get("labelId")).longValue();
        List<Map<String, Object>> sources = QuotaPackageSources.lockedSources(jdbcTemplate, label);
        if (mixed) {
            var eligible = jdbcTemplate.queryForList("""
                    SELECT qpl.label_id FROM quota_package_label qpl
                    JOIN warehouse w ON w.warehouse_id=qpl.warehouse_id
                    WHERE qpl.label_id=? AND w.deleted=0 AND w.status=1
                      AND (w.warehouse_type='central' OR w.warehouse_type LIKE '%一级%' OR w.warehouse_type LIKE '%中心%')
                      AND NOT (__SINGLE_LOT__) FOR UPDATE
                    """.replace("__SINGLE_LOT__", QuotaPackageSources.SINGLE_LOT_FOR_QPL), labelId);
            if (eligible.isEmpty()) throw new IllegalArgumentException("仅一级库混批定数包允许核验拆包");
            jdbcTemplate.update("INSERT INTO quota_package_rework(label_id,reason) VALUES (?,?)", labelId, reason);
        } else {
            QuotaPackageSources.requireSingleLot(jdbcTemplate, labelId);
        }
        BigDecimal restoredLooseQty = BigDecimal.ZERO;
        for (Map<String, Object> source : sources) {
            Long warehouseId = ((Number) source.get("warehouseId")).longValue();
            Long batchId = ((Number) source.get("batchId")).longValue();
            BigDecimal sourceQty = (BigDecimal) source.get("sourceQty");
            Long inventoryEventId = support.receiveAvailable(warehouseId, ((Number) label.get("productId")).longValue(), batchId, sourceQty,
                    "quota_unpack_in", "quota_package_label", labelId, reason);
            support.linkInventoryEventTraceCodes(inventoryEventId, List.of(
                    new com.hospital.spd.common.service.InventoryEventCommand.TraceLink(
                            traceFlowService.ensureTrace(labelId), "quota_package", sourceQty)));
            restoredLooseQty = restoredLooseQty.add(sourceQty);
        }
        if (jdbcTemplate.update("""
                UPDATE quota_package_label
                   SET status = 'void', version = version + 1
                 WHERE label_id = ? AND status = ?
                """, labelId, before) != 1) throw new IllegalStateException("定数包状态已变更");
        if (mixed) {
            jdbcTemplate.update("""
                    UPDATE data_quality_issue SET resolution_status='resolved',
                      resolution_note='已核验拆包，原包码作废，按原批次恢复散货。重组进度见标签记录。'
                    WHERE source_table='quota_package_label' AND source_key=?
                      AND issue_type='mixed_production_lots' AND resolution_status='review_required'
                    """, labelId.toString());
        }
        support.writePackageEvent(jdbcTemplate, labelId, "unpack_to_loose", before, "void", (BigDecimal) label.get("packageQuantity"),
                reason);
        traceFlowService.transitionLabel(labelId, "unpacked", "quota_unpack", "定数包解包",
                labelNo, null, null, reason, 30);
        support.writeAudit("quota_package", "unpack_quota_label", labelId, labelNo, reason);
        return Map.of("labelNo", labelNo, "status", "void", "restoredLooseQty", restoredLooseQty);
    }

    public Map<String, Object> packageEvents(Map<String, String> params) {
        PageRequest pageReq = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        appendLike(where, args, "qpe.event_no", params.get("eventNo"));
        appendLike(where, args, "qpl.label_no", params.get("labelNo"));
        if (!isBlank(params.get("eventType"))) {
            where.append(" AND qpe.event_type = ?");
            args.add(params.get("eventType").trim());
        }
        Long total = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM quota_package_event qpe
                LEFT JOIN quota_package_label qpl ON qpl.label_id = qpe.label_id
                """ + where, Long.class, args.toArray());

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageReq.size());
        queryArgs.add(pageReq.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT qpe.event_no AS eventNo, qpl.label_no AS labelNo, qpe.event_type AS eventType,
                       qpe.status_before AS statusBefore, qpe.status_after AS statusAfter,
                       qpe.qty_change AS qtyChange, qpe.remark, qpe.operator_id AS operatorId, qpe.operator_name AS operatorName,
                       DATE_FORMAT(qpe.event_time, '%Y-%m-%d %H:%i') AS eventTime
                  FROM quota_package_event qpe
                  LEFT JOIN quota_package_label qpl ON qpl.label_id = qpe.label_id
                """ + where + """
                 ORDER BY qpe.event_time DESC, qpe.event_id DESC
                 LIMIT ? OFFSET ?
                """, queryArgs.toArray());
        return PageResponse.of(rows, total == null ? 0 : total, pageReq);
    }

    // ---- Private helpers ----

    /**
     * 按验收单号查询可分配的散货库存（该验收单合格收货后尚未打包的可用余额）。
     */
    public List<Map<String, Object>> receivingLooseStock(String receivingNo) {
        return receivingLooseStock(receivingNo, false);
    }

    public List<Map<String, Object>> receivingLooseStock(String receivingNo, String taskNo) {
        if (isBlank(taskNo)) return receivingLooseStock(receivingNo);
        var task = findPackingTask(taskNo);
        var rows = matchingReceivingStock(receivingNo, task, false).stream()
                .<Map<String, Object>>map(LinkedHashMap::new).toList();
        rows.forEach(row -> row.put("packableQty", BigDecimal.ZERO));
        PackingPlan plan = packingPlan(rows, (BigDecimal) task.get("packageQuantity"));
        for (var portion : plan.portions()) {
            portion.source().put("packableQty", portion.quantity());
        }
        return rows;
    }

    private List<Map<String, Object>> matchingReceivingStock(String receivingNo, Map<String, Object> task, boolean lock) {
        long productId = ((Number) task.get("productId")).longValue();
        long warehouseId = ((Number) task.get("warehouseId")).longValue();
        return receivingLooseStock(receivingNo, lock).stream()
                .filter(row -> productId == ((Number) row.get("productId")).longValue())
                .filter(row -> warehouseId == ((Number) row.get("warehouseId")).longValue())
                .toList();
    }

    private List<Map<String, Object>> receivingLooseStock(String receivingNo, boolean lock) {
        if (isBlank(receivingNo)) {
            throw new IllegalArgumentException("验收单号为必填项");
        }
        return jdbcTemplate.queryForList("""
                SELECT ro.receiving_no AS receivingNo, roi.item_id AS receivingItemId,
                       bal.location_id AS locationId, slot.location_code AS locationCode,
                       ib.supplier_id AS supplierId, ib.ownership_type AS ownershipType, ib.settlement_mode AS settlementMode,
                       roi.product_id AS productId, ro.warehouse_id AS warehouseId,
                       p.product_code AS productCode, p.product_name AS productName,
                       ib.batch_id AS batchId, ib.system_batch_no AS systemBatchNo,
                       ib.production_batch_no AS productionBatchNo,
                       bal.balance_id AS balanceId, bal.available_qty AS availableQty,
                       ib.batch_unit_price AS unitPrice, p.unit
                  FROM receiving_order ro
                  JOIN receiving_order_item roi ON roi.receiving_order_id = ro.receiving_order_id
                  JOIN inventory_batch ib ON ib.receiving_item_id = roi.item_id
                  JOIN inventory_balance bal ON bal.batch_id = ib.batch_id
                   AND bal.warehouse_id = ro.warehouse_id
                   AND bal.product_id = roi.product_id
                """ + PACKING_LOCATION + """
                  JOIN product p ON p.product_id = roi.product_id
                  JOIN warehouse w ON w.warehouse_id=ro.warehouse_id AND w.status=1 AND w.deleted=0
                   AND (w.warehouse_type='central' OR w.warehouse_type LIKE '%一级%' OR w.warehouse_type LIKE '%中心%')
                 WHERE ro.receiving_no = ? AND bal.available_qty > 0 AND p.status=1 AND p.deleted=0
                   AND p.is_quota_managed=1 AND p.is_high_value=0 AND p.is_cold_chain=0
                   AND ib.product_id=p.product_id AND (ib.expire_date IS NULL OR ib.expire_date >= CURRENT_DATE)
                """ + VALID_LOCATION + """
                 ORDER BY ib.expire_date IS NULL, ib.expire_date, ib.batch_id, bal.balance_id
                """ + (lock ? " FOR UPDATE" : ""), receivingNo.trim());
    }

    /**
     * 打包任务确认界面按验收单号分配散货库存：
     * quantity 为空时按生产批号分配所有可成整包的数量，余量保持散货库存。
     */
    @Transactional
    public Map<String, Object> allocateFromReceiving(String taskNo, String receivingNo, BigDecimal quantity) {
        permissionGuard.require("quota-packing-task:create");
        com.hospital.spd.common.QuantityRules.optionalPositive(quantity, "分配数量");
        Map<String, Object> task = findPackingTaskForUpdate(taskNo);
        String status = String.valueOf(task.get("status"));
        if (!"pending_confirm".equals(status) && !"need_recalculate".equals(status)) {
            throw new IllegalArgumentException("仅待确认或待重算的打包任务支持按验收单分配");
        }
        requirePackingEligibility(task);
        Long taskId = ((Number) task.get("taskId")).longValue();
        if (reworkLabel(taskId) != null) throw new IllegalArgumentException("重组任务只能按原批次重算，不能改配验收单");
        List<Map<String, Object>> rows = matchingReceivingStock(receivingNo, task, true);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("该验收单没有匹配当前打包任务商品与库房的散货库存");
        }
        if (quantity != null && quantity.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("分配数量必须大于零；留空表示分配全部可用数量");
        }
        boolean fullAllocation = quantity == null;
        BigDecimal packageQuantity = (BigDecimal) task.get("packageQuantity");
        PackingPlan plan = packingPlan(rows, packageQuantity);
        BigDecimal allocatedTotal = fullAllocation ? plan.packableQty() : quantity;
        boolean automatic = List.of("safety","requisition").contains(String.valueOf(task.get("planningSource")));
        BigDecimal planned = (BigDecimal)task.get("plannedLooseQty");
        if (automatic) {
            BigDecimal left = planned.subtract((BigDecimal)task.get("reservedLooseQty"));
            if (fullAllocation) allocatedTotal = allocatedTotal.min(left);
            if (left.signum()<=0 || allocatedTotal.compareTo(left)>0)
                throw new IllegalArgumentException("分配数量超过自动任务的剩余计划量");
        }
        if (allocatedTotal.signum() == 0 || allocatedTotal.compareTo(plan.packableQty()) > 0) {
            throw new IllegalArgumentException("验收单按生产批号分组后仅可分配 " + plan.packableQty() + "，不能跨批凑包");
        }
        if (allocatedTotal.remainder(packageQuantity).signum() != 0) {
            throw new IllegalArgumentException("分配数量必须是每包数量的整数倍（每包 " + packageQuantity + "）");
        }
        reservePlan(taskId, plan, allocatedTotal, receivingNo.trim());
        BigDecimal currentReserved = (BigDecimal) task.get("reservedLooseQty");
        BigDecimal newReserved = currentReserved.add(allocatedTotal);
        BigDecimal newPlan = automatic ? planned : newReserved;
        jdbcTemplate.update("""
                UPDATE quota_packing_task
                   SET reserved_loose_qty = ?, planned_loose_qty = ?, package_count = ?,
                       status = ?
                 WHERE task_id = ?
                """, newReserved, newPlan, newPlan.divide(packageQuantity),
                newReserved.compareTo(newPlan)<0 ? "need_recalculate" : "pending_confirm",taskId);
        BigDecimal taskReserved = jdbcTemplate.queryForObject(
                "SELECT reserved_loose_qty FROM quota_packing_task WHERE task_id = ?", BigDecimal.class, taskId);
        return Map.of(
                "taskNo", taskNo,
                "receivingNo", receivingNo.trim(),
                "allocatedQty", allocatedTotal,
                "reservedLooseQty", taskReserved,
                "fullAllocation", fullAllocation
        );
    }

    /** 打包任务的验收单分配明细（含来源验收单号） */
    public List<Map<String, Object>> allocations(String taskNo) {
        Map<String, Object> task = findPackingTask(taskNo);
        return jdbcTemplate.queryForList("""
                SELECT qptr.reservation_id AS reservationId, qptr.receiving_no AS receivingNo,
                       qptr.receiving_item_id AS receivingItemId,
                       ib.system_batch_no AS systemBatchNo, ib.production_batch_no AS productionBatchNo,
                       p.product_code AS productCode, p.product_name AS productName,
                       qptr.reserved_qty AS reservedQty, qptr.unit_price AS unitPrice, qptr.status
                  FROM quota_packing_task_reservation qptr
                  JOIN inventory_batch ib ON ib.batch_id = qptr.batch_id
                  JOIN product p ON p.product_id = ib.product_id
                 WHERE qptr.task_id = ? AND qptr.status IN ('reserved', 'consumed')
                 ORDER BY qptr.reservation_id
                """, task.get("taskId"));
    }

    private Map<String, Object> findTemplate(String templateCode, boolean lock) {
        List<Map<String, Object>> templates = jdbcTemplate.queryForList("""
                SELECT t.template_id AS templateId, t.template_code AS templateCode, p.product_name AS templateName,
                       t.version_no AS versionNo, ti.product_id AS productId, ti.quantity, ti.unit,
                       p.product_code AS productCode, p.product_name AS productName,
                       p.spec_model AS specModel, COALESCE(m.manufacturer_name, '-') AS manufacturerName
                  FROM quota_package_template t
                  JOIN quota_package_template_item ti ON ti.template_id = t.template_id
                  JOIN product p ON p.product_id = ti.product_id AND p.deleted = 0 AND p.status = 1
                    AND p.is_high_value = 0 AND p.is_cold_chain = 0 AND p.is_quota_managed = 1
                  LEFT JOIN manufacturer m ON m.manufacturer_id = p.manufacturer_id
                 WHERE t.template_code = ? AND t.status = 1 AND t.deleted = 0
                   AND t.is_current = 1 AND ti.deleted = 0
                 ORDER BY ti.item_id DESC LIMIT 1
                """ + (lock ? " FOR SHARE OF t, ti" : ""), templateCode.trim());
        if (templates.isEmpty()) {
            throw new IllegalArgumentException("定数包模板 " + templateCode + " 不存在或已停用");
        }
        return templates.get(0);
    }

    private Long findWarehouseId(String warehouseName) {
        List<Long> ids = jdbcTemplate.queryForList("""
                SELECT warehouse_id
                 FROM warehouse
                 WHERE warehouse_name = ? AND deleted = 0 AND status = 1
                   AND (warehouse_type = 'central' OR warehouse_type LIKE '%一级%' OR warehouse_type LIKE '%中心%')
                 LIMIT 1 FOR SHARE
                """, Long.class, warehouseName.trim());
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("库房 " + warehouseName + " 不存在或已停用");
        }
        return ids.get(0);
    }

    private void requirePackingEligibility(Map<String, Object> task) {
        Long productId = ((Number) task.get("productId")).longValue();
        new com.hospital.spd.masterdata.service.ProductTraceabilityPolicy(jdbcTemplate).requirePackageProduct(productId, true);
        Long valid = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM warehouse WHERE warehouse_id=? AND deleted=0 AND status=1
                  AND (warehouse_type='central' OR warehouse_type LIKE '%一级%' OR warehouse_type LIKE '%中心%') FOR SHARE
                """, Long.class, task.get("warehouseId"));
        if (valid == null || valid != 1) throw new IllegalArgumentException("打包库房已停用或不属于中心库");
    }

    private List<Map<String, Object>> looseStock(Long warehouseId, Long productId) {
        return jdbcTemplate.queryForList("""
                SELECT bal.balance_id AS balanceId, ib.batch_id AS batchId, bal.available_qty AS availableQty,
                       ib.production_batch_no AS productionBatchNo, ib.supplier_id AS supplierId,
                       ib.ownership_type AS ownershipType, ib.settlement_mode AS settlementMode,
                       ib.batch_unit_price AS unitPrice
                  FROM inventory_balance bal JOIN inventory_batch ib ON ib.batch_id=bal.batch_id AND ib.product_id=bal.product_id
                """ + PACKING_LOCATION + """
                 WHERE bal.warehouse_id = ? AND bal.product_id = ? AND bal.available_qty > 0
                   AND (ib.expire_date IS NULL OR ib.expire_date >= CURRENT_DATE)
                """ + VALID_LOCATION + """
                 ORDER BY ib.expire_date IS NULL, ib.expire_date, ib.batch_id, bal.balance_id
                 FOR UPDATE
                """, warehouseId, productId);
    }

    // 与汇总查询的分组保持一致。旧数据缺少来源信息时只允许同一系统批次独立成包。
    private record Lot(String productionBatchNo, Object supplier, Object ownership, Object settlement, Object isolatedBatch) {
        static Lot of(Map<String, Object> row) {
            String number = Objects.toString(row.get("productionBatchNo"), "").trim();
            Object supplier = row.get("supplierId");
            Object ownership = row.get("ownershipType");
            Object settlement = row.get("settlementMode");
            boolean isolate = number.isEmpty() || supplier == null || ownership == null || settlement == null;
            return new Lot(number, supplier, ownership, settlement, isolate ? Objects.requireNonNull(row.get("batchId")) : null);
        }
    }

    private record Portion(Map<String, Object> source, BigDecimal quantity) {}
    private record PackingPlan(BigDecimal availableQty, BigDecimal packableQty, List<Portion> portions) {}

    private static PackingPlan packingPlan(List<Map<String, Object>> rows, BigDecimal packageQuantity) {
        Map<Lot, List<Map<String, Object>>> lots = new LinkedHashMap<>();
        for (var row : rows) {
            lots.computeIfAbsent(Lot.of(row), key -> new ArrayList<>()).add(row);
        }
        BigDecimal available = BigDecimal.ZERO;
        BigDecimal packable = BigDecimal.ZERO;
        List<Portion> portions = new ArrayList<>();
        for (var lot : lots.values()) {
            BigDecimal total = lot.stream().map(row -> (BigDecimal) row.get("availableQty"))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            available = available.add(total);
            BigDecimal remaining = total.subtract(total.remainder(packageQuantity));
            packable = packable.add(remaining);
            for (var row : lot) {
                if (remaining.signum() == 0) break;
                BigDecimal take = remaining.min((BigDecimal) row.get("availableQty"));
                portions.add(new Portion(row, take));
                remaining = remaining.subtract(take);
            }
        }
        return new PackingPlan(available, packable, portions);
    }

    private void reservePlan(long taskId, PackingPlan plan, BigDecimal remaining, String receivingNo) {
        for (Portion portion : plan.portions()) {
            if (remaining.signum() == 0) break;
            var row = portion.source();
            BigDecimal allocate = portion.quantity().min(remaining);
            int affected = jdbcTemplate.update("""
                    UPDATE inventory_balance
                       SET available_qty = available_qty - ?, locked_qty = locked_qty + ?
                     WHERE balance_id = ? AND batch_id = ? AND available_qty >= ?
                    """, allocate, allocate, row.get("balanceId"), row.get("batchId"), allocate);
            if (affected != 1) {
                throw new IllegalArgumentException("散货库存已变化，请重新分配");
            }
            jdbcTemplate.update("""
                    INSERT INTO quota_packing_task_reservation (
                      task_id, balance_id, batch_id, reserved_qty, unit_price, status,
                      receiving_no, receiving_item_id
                    ) VALUES (?, ?, ?, ?, ?, 'reserved', ?, ?)
                    """, taskId, row.get("balanceId"), row.get("batchId"), allocate,
                    row.get("unitPrice"), receivingNo, row.get("receivingItemId"));
            remaining = remaining.subtract(allocate);
        }
        if (remaining.signum() != 0) {
            throw new IllegalArgumentException("同生产批号散货不足，请重新分配");
        }
    }

    private Map<String, Object> findPackingTask(String taskNo) {
        return findPackingTask(taskNo, false);
    }

    private Map<String, Object> findPackingTaskForUpdate(String taskNo) {
        return findPackingTask(taskNo, true);
    }

    private Map<String, Object> findPackingTask(String taskNo, boolean forUpdate) {
        List<Map<String, Object>> tasks = jdbcTemplate.queryForList("""
                SELECT task_id AS taskId, task_no AS taskNo, status, template_id AS templateId,
                       warehouse_id AS warehouseId, product_id AS productId,
                       package_count AS packageCount, package_quantity AS packageQuantity,
                       planning_source AS planningSource, planned_loose_qty AS plannedLooseQty, reserved_loose_qty AS reservedLooseQty
                  FROM quota_packing_task
                 WHERE task_no = ?
                """ + (forUpdate ? " FOR UPDATE" : ""), taskNo.trim());
        if (tasks.isEmpty()) {
            throw new IllegalArgumentException("打包任务 " + taskNo + " 不存在");
        }
        return tasks.get(0);
    }

    private List<Map<String, Object>> validateLockedReservations(Long taskId, BigDecimal plannedLooseQty, BigDecimal packageQuantity) {
        List<Map<String, Object>> reservations = jdbcTemplate.queryForList("""
                SELECT qptr.reservation_id AS reservationId, qptr.reserved_qty AS reservedQty,
                       qptr.batch_id AS batchId, qptr.balance_id AS balanceId, qptr.unit_price AS unitPrice,
                       ib.production_batch_no AS productionBatchNo,
                       bal.locked_qty AS lockedQty, ib.supplier_id AS supplierId,
                       ib.ownership_type AS ownershipType, ib.settlement_mode AS settlementMode
                  FROM quota_packing_task_reservation qptr
                  JOIN inventory_balance bal ON bal.balance_id = qptr.balance_id AND bal.batch_id=qptr.batch_id
                  JOIN quota_packing_task task ON task.task_id=qptr.task_id AND task.product_id=bal.product_id
                       AND task.warehouse_id=bal.warehouse_id
                  JOIN inventory_batch ib ON ib.batch_id=bal.batch_id AND ib.product_id=bal.product_id
                       AND (ib.expire_date IS NULL OR ib.expire_date >= CURRENT_DATE)
                """ + PACKING_LOCATION + """
                 WHERE qptr.task_id = ? AND qptr.status = 'reserved'
                """ + VALID_LOCATION + """
                 ORDER BY qptr.reservation_id
                 FOR UPDATE
                """, taskId);
        BigDecimal reservedTotal = BigDecimal.ZERO;
        Map<Object, BigDecimal> requiredByBalance = new LinkedHashMap<>();
        for (Map<String, Object> reservation : reservations) {
            BigDecimal reservedQty = (BigDecimal) reservation.get("reservedQty");
            BigDecimal lockedQty = (BigDecimal) reservation.get("lockedQty");
            BigDecimal required = requiredByBalance.merge(reservation.get("balanceId"), reservedQty, BigDecimal::add);
            if (lockedQty.compareTo(required) < 0) {
                throw new IllegalArgumentException("预占散货未锁定，请先重算打包任务");
            }
            reservedTotal = reservedTotal.add(reservedQty);
        }
        if (reservedTotal.compareTo(plannedLooseQty) != 0) {
            throw new IllegalArgumentException("打包任务预占明细不完整，请先重算打包任务");
        }
        requireCompatiblePackageSources(reservations, packageQuantity);
        return reservations.stream().<Map<String, Object>>map(LinkedHashMap::new).toList();
    }

    static void requireCompatiblePackageSources(List<Map<String, Object>> sources, BigDecimal packageQuantity) {
        BigDecimal filled = BigDecimal.ZERO;
        Lot previous = null;
        for (var row : sources) {
            Lot current = Lot.of(row);
            if (filled.signum() != 0 && !current.equals(previous)) {
                throw new IllegalArgumentException("同一包的生产批号、配送商、货权和结算模式必须一致，请先重算打包任务");
            }
            filled = filled.add((BigDecimal) row.get("reservedQty")).remainder(packageQuantity);
            previous = current;
        }
    }

    private void consumeReservedLoose(Long taskId, List<Map<String, Object>> reservations, Long warehouseId, Long productId) {
        for (Map<String, Object> reservation : reservations) {
            BigDecimal deductQty = (BigDecimal) reservation.get("reservedQty");
            Long balanceId = ((Number) reservation.get("balanceId")).longValue();
            Long inventoryEventId = support.consumeLocked(balanceId, warehouseId, productId,
                    ((Number) reservation.get("batchId")).longValue(), deductQty,
                    "quota_pack_out", "quota_packing_task", taskId,
                    "confirm packing from reserved loose stock");
            reservation.put("inventoryEventId", inventoryEventId);
            jdbcTemplate.update("UPDATE quota_packing_task_reservation SET status = 'consumed' WHERE reservation_id = ?",
                    reservation.get("reservationId"));
        }
    }

    private int insertLabelSources(Long labelId, List<Map<String, Object>> consumed,
                                   List<BigDecimal> sourceRemaining, int sourceIndex,
                                   BigDecimal packageQuantity, Long warehouseId) {
        BigDecimal remainingPackageQty = packageQuantity;
        List<Map<String, Object>> eventLinks = new ArrayList<>();
        while (remainingPackageQty.compareTo(BigDecimal.ZERO) > 0 && sourceIndex < consumed.size()) {
            BigDecimal currentRemaining = sourceRemaining.get(sourceIndex);
            if (currentRemaining.compareTo(BigDecimal.ZERO) <= 0) {
                sourceIndex++;
                continue;
            }
            BigDecimal sourceQty = currentRemaining.min(remainingPackageQty);
            Map<String, Object> row = consumed.get(sourceIndex);
            jdbcTemplate.update("""
                    INSERT INTO quota_package_label_source (label_id, batch_id, source_qty, unit_price, warehouse_id)
                    VALUES (?, ?, ?, ?, ?)
                    """, labelId, row.get("batchId"), sourceQty, row.get("unitPrice"), warehouseId);
            eventLinks.add(Map.of("eventId", row.get("inventoryEventId"), "quantity", sourceQty));
            sourceRemaining.set(sourceIndex, currentRemaining.subtract(sourceQty));
            remainingPackageQty = remainingPackageQty.subtract(sourceQty);
            if (sourceRemaining.get(sourceIndex).compareTo(BigDecimal.ZERO) <= 0) {
                sourceIndex++;
            }
        }
        if (remainingPackageQty.compareTo(BigDecimal.ZERO) > 0) {
            throw new IllegalArgumentException("打包任务来源批次无法覆盖每包数量");
        }
        Long traceId = traceFlowService.ensureTrace(labelId);
        for (Map<String, Object> link : eventLinks) {
            support.linkInventoryEventTraceCodes(((Number) link.get("eventId")).longValue(), List.of(
                    new com.hospital.spd.common.service.InventoryEventCommand.TraceLink(traceId, "quota_package", (BigDecimal) link.get("quantity"))));
        }
        return sourceIndex;
    }

    private void releaseReservations(Long taskId) {
        releaseReservations(taskId, "released");
    }

    private void releaseReservations(Long taskId, String nextStatus) {
        List<Map<String, Object>> reservations = jdbcTemplate.queryForList("""
                SELECT reservation_id AS reservationId, balance_id AS balanceId, reserved_qty AS reservedQty
                  FROM quota_packing_task_reservation
                 WHERE task_id = ? AND status = 'reserved'
                """, taskId);
        for (Map<String, Object> reservation : reservations) {
            BigDecimal qty = (BigDecimal) reservation.get("reservedQty");
            support.releaseLockedToAvailable(((Number) reservation.get("balanceId")).longValue(), qty);
            jdbcTemplate.update("UPDATE quota_packing_task_reservation SET status = ? WHERE reservation_id = ?",
                    nextStatus, reservation.get("reservationId"));
        }
    }

    private BigDecimal restoreConfirmedTaskLabels(Map<String, Object> task, String reason) {
        Long taskId = ((Number) task.get("taskId")).longValue();
        Long productId = ((Number) task.get("productId")).longValue();
        List<Map<String, Object>> labels = jdbcTemplate.queryForList("""
                SELECT label_id AS labelId, label_no AS labelNo, status, package_quantity AS packageQuantity,
                       product_id AS productId, warehouse_id AS warehouseId
                  FROM quota_package_label
                 WHERE task_id = ? ORDER BY label_id FOR UPDATE
                """, taskId);
        if (((BigDecimal) task.get("packageCount")).compareTo(BigDecimal.valueOf(labels.size())) != 0) {
            throw new IllegalStateException("任务标签数量不完整，不能终止");
        }
        Map<Long, List<Map<String, Object>>> checked = new java.util.LinkedHashMap<>();
        for (var label : labels) {
            if ("void".equals(label.get("status"))) continue;
            if (!List.of("available","pending_print").contains(label.get("status"))
                    || !Objects.equals(task.get("warehouseId"),label.get("warehouseId"))
                    || !Objects.equals(task.get("productId"),label.get("productId"))
                    || ((BigDecimal) task.get("packageQuantity")).compareTo((BigDecimal) label.get("packageQuantity")) != 0) {
                throw new IllegalStateException("任务标签状态、商品、库房或包规异常，不能终止");
            }
            long labelId = ((Number) label.get("labelId")).longValue();
            checked.put(labelId, QuotaPackageSources.lockedSources(jdbcTemplate, label));
            QuotaPackageSources.requireSingleLot(jdbcTemplate, labelId);
        }
        BigDecimal restoredLooseQty = BigDecimal.ZERO;
        for (var label : labels) {
            if ("void".equals(label.get("status"))) continue;
            Long labelId = ((Number) label.get("labelId")).longValue();
            String statusBefore = String.valueOf(label.get("status"));
            var sources = checked.get(labelId);
            for (Map<String, Object> source : sources) {
                BigDecimal sourceQty = (BigDecimal) source.get("sourceQty");
                Long eventId = support.receiveAvailable(((Number) source.get("warehouseId")).longValue(), productId,
                        ((Number) source.get("batchId")).longValue(), sourceQty,
                        "quota_terminate_in", "quota_packing_task", taskId, reason);
                support.linkInventoryEventTraceCodes(eventId, List.of(
                        new com.hospital.spd.common.service.InventoryEventCommand.TraceLink(
                                traceFlowService.ensureTrace(labelId), "quota_package", sourceQty)));
                restoredLooseQty = restoredLooseQty.add(sourceQty);
            }
            jdbcTemplate.update("UPDATE quota_package_label SET status = 'void', version = version + 1 WHERE label_id = ?", labelId);
            support.writePackageEvent(jdbcTemplate, labelId, "terminate_to_loose", statusBefore, "void",
                    (BigDecimal) label.get("packageQuantity"), reason);
            traceFlowService.transitionLabel(labelId, "unpacked", "quota_unpack", "打包任务终止自动解包",
                    String.valueOf(task.get("taskNo")), null, null, reason, 30);
        }
        return restoredLooseQty;
    }

    private Long insertLabel(String labelNo, Map<String, Object> task) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO quota_package_label (
                      label_no, task_id, template_id, warehouse_id, product_id, package_quantity, status
                    ) VALUES (?, ?, ?, ?, ?, ?, 'pending_print')
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, labelNo);
            ps.setLong(2, ((Number) task.get("taskId")).longValue());
            ps.setLong(3, ((Number) task.get("templateId")).longValue());
            ps.setLong(4, ((Number) task.get("warehouseId")).longValue());
            ps.setLong(5, ((Number) task.get("productId")).longValue());
            ps.setBigDecimal(6, (BigDecimal) task.get("packageQuantity"));
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey()).longValue();
    }



    private static BigDecimal positiveWholeNumber(BigDecimal value, String message) {
        BigDecimal positiveValue = positive(value, message);
        if (positiveValue.remainder(BigDecimal.ONE).compareTo(BigDecimal.ZERO) != 0) {
            throw new IllegalArgumentException(message);
        }
        return positiveValue;
    }

    private static void appendLike(StringBuilder sql, List<Object> args, String column, String value) {
        if (!isBlank(value)) {
            sql.append(" AND ").append(column).append(" LIKE ?");
            args.add("%" + value.trim() + "%");
        }
    }
}
