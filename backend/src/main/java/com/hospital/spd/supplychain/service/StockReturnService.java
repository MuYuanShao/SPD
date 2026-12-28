package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.JdbcPageQuery;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.QuantityRules;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.common.service.InventoryEventCommand.TraceLink;
import com.hospital.spd.specialty.service.QuotaPackageTraceFlowService;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Owns physical inventory returns, stock reservations and confirmation. */
@Service
public class StockReturnService {
    private static final String SOURCE = "stock_return_order";
    private final JdbcTemplate jdbc;
    private final SupplyChainSupport stock;
    private final OperatorContextProvider operators;
    private final DepartmentRequisitionAccessService access;
    private final QuotaPackageTraceFlowService packages;
    private final QuotaPackagePricingService pricing;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.hospital.spd.integration.McpPhase3Outbox phase3Outbox;

    public StockReturnService(JdbcTemplate jdbc, SupplyChainSupport stock, OperatorContextProvider operators,
                              DepartmentRequisitionAccessService access, QuotaPackageTraceFlowService packages,
                              QuotaPackagePricingService pricing) {
        this.jdbc = jdbc;
        this.stock = stock;
        this.operators = operators;
        this.access = access;
        this.packages = packages;
        this.pricing = pricing;
    }

    public record Selection(long id, BigDecimal quantity) {}
    public record ReturnRequest(String kind, long sourceWarehouseId, Long destinationWarehouseId,
                                Long supplierId, String selectionType, String reason, List<Selection> items, String requestKey,
                                boolean nearExpiry) {
        public ReturnRequest(String kind, long sourceWarehouseId, Long destinationWarehouseId, Long supplierId,
                             String selectionType, String reason, List<Selection> items, String requestKey) {
            this(kind, sourceWarehouseId, destinationWarehouseId, supplierId, selectionType, reason, items, requestKey, false);
        }
    }

    public Map<String, Object> options() {
        StringBuilder filter = new StringBuilder(" WHERE w.deleted=0 AND w.status=1");
        List<Object> args = new ArrayList<>();
        if (!access.isUnrestricted()) access.appendScope(filter, args, "w.dept_id", null);
        var sources = jdbc.queryForList("""
                SELECT w.warehouse_id AS id, w.warehouse_name AS name, w.warehouse_type AS type,
                       w.campus_name AS campus
                  FROM warehouse w
                """ + filter + " ORDER BY w.warehouse_name,w.warehouse_id", args.toArray());
        var centers = jdbc.queryForList("""
                SELECT warehouse_id AS id, warehouse_name AS name, campus_name AS campus FROM warehouse
                 WHERE deleted=0 AND status=1 AND (warehouse_type LIKE '%一级%' OR warehouse_type LIKE '%中心%' OR warehouse_type='central')
                   AND warehouse_type NOT LIKE '%三级%' AND warehouse_type NOT LIKE '%二级%' AND warehouse_type NOT LIKE '%科室库%'
                 ORDER BY warehouse_name,warehouse_id
                """);
        var suppliers = jdbc.queryForList("""
                SELECT supplier_id AS id, supplier_name AS name FROM supplier WHERE deleted=0
                 ORDER BY supplier_name,supplier_id
                """);
        return Map.of("warehouses", sources, "centers", centers, "suppliers", suppliers);
    }

    public List<Map<String, Object>> records(boolean queue) {
        return queryReturns(queue, null, "pending_confirm").rows();
    }

    @Transactional(readOnly = true)
    public PageResponse<Map<String, Object>> pickingQueue(PageRequest page) {
        return pickingQueue(page, "pending_confirm");
    }

    @Transactional(readOnly = true)
    public PageResponse<Map<String, Object>> pickingQueue(PageRequest page, String status) {
        if (!List.of("all", "pending_confirm", "confirmed", "cancelled").contains(status)) {
            throw new IllegalArgumentException("无效的科室退货状态");
        }
        return queryReturns(true, page, status);
    }

    private PageResponse<Map<String, Object>> queryReturns(boolean queue, PageRequest page, String status) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        access.appendScope(where, args, "r.dept_id", "r.created_by");
        if (queue) {
            where.append(" AND r.return_kind='department'");
            if (!"all".equals(status)) {
                where.append(" AND r.status=?");
                args.add(status);
            }
        }
        String from = """
                  FROM stock_return_order r JOIN warehouse w ON w.warehouse_id=r.source_warehouse_id
                  LEFT JOIN warehouse target ON target.warehouse_id=r.destination_warehouse_id
                  LEFT JOIN supplier ON supplier.supplier_id=r.supplier_id
                  LEFT JOIN mcp_supplier_return_flow f ON f.return_id=r.return_id
                """ + where;
        String stage = linked() ? """
                CASE WHEN r.return_kind='supplier' AND r.status IN ('pending_handoff','pending_finance')
                    THEN COALESCE(f.stage,'pending_approval') ELSE f.stage END
                """ : "f.stage";
        return JdbcPageQuery.fetch(jdbc, page, """
                SELECT r.return_no AS returnNo, r.return_kind AS kind, r.status, r.reason,
                       STAGE_EXPR AS stage,
                       EXISTS(SELECT 1 FROM supplier_return_credit c WHERE c.return_id=r.return_id) AS credited,
                       w.warehouse_name AS sourceWarehouse, target.warehouse_name AS destinationWarehouse,
                       supplier.supplier_name AS supplierName, DATE_FORMAT(r.create_time,'%Y-%m-%d %H:%i:%s') AS createTime,
                       DATE_FORMAT(r.confirm_time,'%Y-%m-%d %H:%i:%s') AS confirmTime,
                       (SELECT SUM(i.quantity) FROM stock_return_item i WHERE i.return_id=r.return_id) AS quantity
                """.replace("STAGE_EXPR",stage), from, queue ? " ORDER BY r.create_time DESC, r.return_id DESC" : " ORDER BY r.return_id DESC", args);
    }

    private static String returnableLocation(boolean department) {
        // Only primary warehouses have located loose stock. Signed packages remain on the unlocated balance.
        return department ? "bal.location_id IS NULL" : """
                (bal.location_id IS NULL OR (loc.warehouse_id=bal.warehouse_id
                    AND loc.deleted=0 AND loc.status=1 AND (loc.product_id IS NULL OR loc.product_id=bal.product_id)
                    AND loc.location_type NOT REGEXP '待验|待检|隔离|不合格|quarantine|pending|reject'))
                """;
    }

    public List<Map<String, Object>> candidates(long warehouseId, String type, Long supplierId, String batchNo, String keyword) {
        boolean department=isDepartmentWarehouse(String.valueOf(sourceWarehouse(warehouseId).get("type")));
        String batch = batchNo == null ? "" : batchNo.trim();
        String code = "%" + (keyword == null ? "" : keyword.trim()) + "%";
        return switch (type) {
            case "batch" -> jdbc.queryForList("""
                    SELECT bal.balance_id AS id, loc.location_code AS locationCode, b.system_batch_no AS batchNo, p.product_code AS productCode,
                           p.product_name AS productName, b.system_batch_no AS code,
                           p.spec_model AS specModel, p.registration_no AS registrationNo, p.unit,
                           m.manufacturer_name AS manufacturerName, b.batch_unit_price AS unitPrice,
                           GREATEST(bal.available_qty - (
                               SELECT COALESCE(SUM(s.source_qty),0) FROM quota_package_label_source s
                               JOIN quota_package_label q ON q.label_id=s.label_id
                               WHERE bal.location_id IS NULL AND s.batch_id=bal.batch_id AND q.warehouse_id=bal.warehouse_id AND q.status='signed'
                           ),0) AS availableQuantity
                      FROM inventory_balance bal JOIN inventory_batch b ON b.batch_id=bal.batch_id
                      JOIN product p ON p.product_id=bal.product_id
                      LEFT JOIN manufacturer m ON m.manufacturer_id=p.manufacturer_id
                      LEFT JOIN warehouse_location loc ON loc.location_id=bal.location_id
                     WHERE bal.warehouse_id=? AND %s AND bal.available_qty>0
                       AND COALESCE(p.is_high_value,0)=0
                       AND NOT EXISTS (SELECT 1 FROM inventory_batch_trace_code tc WHERE tc.batch_id=b.batch_id)
                       AND (? IS NULL OR b.supplier_id=?)
                       AND (?='' OR b.system_batch_no=? OR b.production_batch_no=?)
                       AND (p.product_code LIKE ? OR p.product_name LIKE ? OR b.system_batch_no LIKE ?)
                    HAVING availableQuantity>0 ORDER BY b.batch_id,bal.balance_id
                    """.formatted(returnableLocation(department)), warehouseId, supplierId, supplierId, batch, batch, batch, code, code, code);
            case "trace" -> jdbc.queryForList("""
                    SELECT t.trace_code_id AS id, b.system_batch_no AS batchNo, p.product_code AS productCode,
                           p.product_name AS productName, u.unique_code AS code, 1 AS availableQuantity,
                           p.spec_model AS specModel, p.registration_no AS registrationNo, p.unit,
                           m.manufacturer_name AS manufacturerName, b.batch_unit_price AS unitPrice
                      FROM inventory_batch_trace_code t JOIN inventory_batch b ON b.batch_id=t.batch_id
                      JOIN udi_trace_code u ON u.trace_code_id=t.trace_code_id AND u.trace_scope='high_value'
                      JOIN product p ON p.product_id=b.product_id
                      LEFT JOIN manufacturer m ON m.manufacturer_id=p.manufacturer_id
                     WHERE t.current_warehouse_id=? AND (t.lifecycle_status='signed' OR (? IS NOT NULL AND t.lifecycle_status='in_stock'))
                       AND (? IS NULL OR b.supplier_id=?)
                       AND (?='' OR b.system_batch_no=? OR b.production_batch_no=?)
                       AND NOT EXISTS (SELECT 1 FROM settlement_bill_item si WHERE si.trace_code_id=t.trace_code_id)
                       AND (u.unique_code LIKE ? OR u.udi_code LIKE ? OR p.product_name LIKE ?)
                     ORDER BY t.trace_code_id
                    """, warehouseId, supplierId, supplierId, supplierId, batch, batch, batch, code, code, code);
            case "package" -> jdbc.queryForList("""
                    SELECT q.label_id AS id, q.label_no AS code, p.product_code AS productCode, p.product_name AS productName,
                           1 AS availableQuantity, q.package_quantity AS packageQuantity,
                           p.spec_model AS specModel, p.registration_no AS registrationNo, p.unit,
                           m.manufacturer_name AS manufacturerName,
                           (SELECT SUM(s.source_qty * b.batch_unit_price)
                              FROM quota_package_label_source s JOIN inventory_batch b ON b.batch_id=s.batch_id
                             WHERE s.label_id=q.label_id) AS unitPrice,
                           (SELECT GROUP_CONCAT(DISTINCT b.system_batch_no ORDER BY b.system_batch_no)
                              FROM quota_package_label_source s JOIN inventory_batch b ON b.batch_id=s.batch_id
                             WHERE s.label_id=q.label_id) AS batchNo
                      FROM quota_package_label q JOIN product p ON p.product_id=q.product_id
                      LEFT JOIN manufacturer m ON m.manufacturer_id=p.manufacturer_id
                     WHERE q.warehouse_id=? AND NOT EXISTS (SELECT 1 FROM settlement_bill_item si WHERE si.trace_code_id=q.trace_code_id)
                       AND (q.status='signed' OR (? IS NOT NULL AND q.status='available'))
                       AND (q.label_no LIKE ? OR p.product_name LIKE ?)
                       AND EXISTS (SELECT 1 FROM quota_package_label_source s JOIN inventory_batch b ON b.batch_id=s.batch_id
                                    WHERE s.label_id=q.label_id AND (?='' OR b.system_batch_no=? OR b.production_batch_no=?))
                       AND (? IS NULL OR NOT EXISTS (
                           SELECT 1 FROM quota_package_label_source s JOIN inventory_batch b ON b.batch_id=s.batch_id
                            WHERE s.label_id=q.label_id AND NOT (b.supplier_id <=> ?)
                       ))
                     ORDER BY q.label_id
                    """, warehouseId, supplierId, code, code, batch, batch, batch, supplierId, supplierId);
            default -> throw new IllegalArgumentException("请选择退货库存类型");
        };
    }

    @Transactional
    public Map<String, Object> submit(ReturnRequest request) {
        if (request.requestKey() == null || !request.requestKey().matches("[a-f0-9]{32}")) {
            throw new IllegalArgumentException("退货提交标识无效，请刷新后重试");
        }
        Long operatorId = operators.current().userId();
        if (operatorId == null) throw new AccessDeniedException("无法识别退货操作人");
        var prior = jdbc.queryForList("SELECT return_no,status,created_by FROM stock_return_order WHERE request_key=?", request.requestKey());
        if (!prior.isEmpty()) return submittedResult(prior.get(0), operatorId);
        boolean department = "department".equals(request.kind());
        if (!department && !"supplier".equals(request.kind())) throw new IllegalArgumentException("请选择退货类型");
        if (request.reason() == null || request.reason().isBlank() || request.reason().length() > 500) {
            throw new IllegalArgumentException("请输入退货原因，最多500字");
        }
        if (request.items() == null || request.items().isEmpty()) throw new IllegalArgumentException("请选择退货库存");
        if (request.selectionType() == null || !List.of("batch", "trace", "package").contains(request.selectionType())) {
            throw new IllegalArgumentException("请选择退货库存类型");
        }
        var source = sourceWarehouse(request.sourceWarehouseId());
        if (department) {
            if (!isDepartmentWarehouse(String.valueOf(source.get("type")))) throw new IllegalArgumentException("科室退库须从二级库发起");
            if (source.get("deptId") == null) throw new IllegalArgumentException("请选择已关联科室的二级库");
            requireCenter(request.destinationWarehouseId(), source.get("campus"));
        } else {
            if (request.supplierId() == null) throw new IllegalArgumentException("请选择退货供应商");
        }

        var seen = new HashSet<Long>();
        var products = new ArrayList<Long>();
        for (Selection selection : request.items()) {
            if (selection == null || !seen.add(selection.id())) throw new IllegalArgumentException("退货库存不能重复");
            QuantityRules.positive(selection.quantity(), "退货数量");
            if (!"batch".equals(request.selectionType()) && selection.quantity().compareTo(BigDecimal.ONE) != 0) {
                throw new IllegalArgumentException("定数包和唯一码按件选择");
            }
            products.add(selectedProduct(request.selectionType(), selection.id()));
        }
        pricing.lockProducts(products);

        String no = stock.nextNo(DocumentKind.STOCK_RETURN);
        jdbc.update("""
                INSERT INTO stock_return_order(return_no,return_kind,source_warehouse_id,destination_warehouse_id,
                                               supplier_id,dept_id,created_by,reason,request_key,status)
                VALUES (?,?,?,?,?,?,?,?,?,'pending_confirm')
                ON DUPLICATE KEY UPDATE return_id=LAST_INSERT_ID(return_id)
                """, no, request.kind(), request.sourceWarehouseId(), department ? request.destinationWarehouseId() : null,
                department ? null : request.supplierId(), source.get("deptId"), operatorId, request.reason().trim(), request.requestKey());
        long returnId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        var persisted = requireRow("SELECT return_no,status,created_by FROM stock_return_order WHERE return_id=? FOR UPDATE", returnId);
        if (!no.equals(persisted.get("return_no"))) return submittedResult(persisted, operatorId);
        for (Selection selection : request.items()) {
            switch (request.selectionType()) {
                case "batch" -> reserveLoose(request, returnId, selection, isDepartmentWarehouse(String.valueOf(source.get("type"))));
                case "trace" -> reserveTrace(request, returnId, selection, department);
                case "package" -> reservePackage(request, returnId, selection, no, department);
                default -> throw new IllegalStateException("Invalid selection type");
            }
        }
        if (!department && (request.nearExpiry() || request.reason().contains("近效期"))) {
            validateReturnDeadline(returnId);
        }
        if (!department && !jdbc.queryForList("""
                SELECT s.item_id FROM stock_return_item i
                  JOIN settlement_bill_item s ON s.batch_id=i.batch_id
                 WHERE i.return_id=? AND (s.source_biz_type='receiving_order_item' OR s.trace_code_id=i.trace_code_id)
                 FOR UPDATE
                """,Long.class,returnId).isEmpty()) {
            if (request.items().size()!=1) throw new IllegalArgumentException("涉及结算的退货请按单批次提交");
            if (!"batch".equals(request.selectionType())) {
                throw new IllegalArgumentException("已结算的追溯实例退货须先核对原始结算来源，不能按普通散货冲减");
            }
            jdbc.update("UPDATE stock_return_order SET status='pending_finance' WHERE return_id=?",returnId);
            stock.writeAudit(SOURCE,"request_credit",returnId,no,request.reason());
            return Map.of("returnNo",no,"status","pending_finance");
        }
        if (!department) jdbc.update("UPDATE stock_return_order SET status='pending_handoff' WHERE return_id=?",returnId);
        stock.writeAudit(SOURCE, department ? "reserve" : "supplier_return", returnId, no, request.reason().trim());
        return Map.of("returnNo", no, "status", department ? "pending_confirm" : "pending_handoff");
    }

    static BigDecimal creditAmount(BigDecimal qty,BigDecimal price,Map<String,Object> original,Map<String,Object> used) {
        BigDecimal total=(BigDecimal)original.get("amount");
        BigDecimal credited=(BigDecimal)used.get("amt");
        BigDecimal cumulative=qty.add((BigDecimal)used.get("qty"));
        int comparison=cumulative.compareTo((BigDecimal)original.get("quantity"));
        if (comparison>0 || credited.compareTo(total)>0) throw new IllegalArgumentException("冲销超过原结算");
        // Round the cumulative target once. The final return preserves legacy sub-cent balances.
        BigDecimal target=comparison==0 ? total : cumulative.multiply(price)
                .setScale(2,java.math.RoundingMode.HALF_UP).min(total);
        BigDecimal delta=target.subtract(credited).max(BigDecimal.ZERO).stripTrailingZeros();
        return delta.setScale(Math.max(2,delta.scale()));
    }

    public record Scan(String code,BigDecimal quantity) {}
    private Map<String,Object> supplierOrder(String no,boolean lock) {
        var order=requireRow("SELECT * FROM stock_return_order WHERE return_no=? AND return_kind='supplier'"+(lock?" FOR UPDATE":""),no);
        sourceWarehouse(number(order,"source_warehouse_id"));
        if(Integer.valueOf(com.hospital.spd.common.OperatorContext.DATA_SCOPE_SELF).equals(operators.current().dataScope())
                && !Long.valueOf(number(order,"created_by")).equals(operators.current().userId()))
            throw new AccessDeniedException("仅允许处理本人登记的退货");
        return order;
    }
    private boolean linked() {
        return phase3Outbox != null && phase3Outbox.returnWorkflowEnabled();
    }

    private void requireLinked() {
        if (!linked()) throw new IllegalArgumentException("退货协同未启用，请核对渠道配置");
    }

    public Map<String,Object> collaboration(String no) {
        var order = supplierOrder(no,false);
        long id = number(order,"return_id");
        var result = jdbc.queryForMap("""
                SELECT r.status AS status,f.stage,f.rejection_reason AS rejectionReason,f.carrier,f.tracking_no AS trackingNo,
                       f.handoff_proof AS handoffProof,
                       CASE WHEN f.stage='partially_signed' THEN (
                           SELECT a.payload->>'$.reason' FROM mcp_supplier_return_action a
                            WHERE a.return_id=r.return_id AND a.payload->>'$.action'='sign'
                              AND CHAR_LENGTH(TRIM(a.payload->>'$.reason'))>0
                            ORDER BY a.received_at DESC,a.message_id DESC LIMIT 1
                       ) END AS shortageReason
                  FROM stock_return_order r
                  LEFT JOIN mcp_supplier_return_flow f ON f.return_id=r.return_id WHERE r.return_id=?
                """,id);
        if (linked() && result.get("stage")==null && Set.of("pending_finance","pending_handoff").contains(order.get("status"))) {
            result.put("stage","pending_approval");
        }
        result.put("items",jdbc.queryForList("""
                SELECT CAST(i.item_id AS CHAR) AS sourceLineId,i.quantity,COALESCE(s.signed_qty,0) AS signedQuantity,
                       b.system_batch_no AS systemBatchNo,p.product_name AS productName
                  FROM stock_return_item i JOIN inventory_batch b ON b.batch_id=i.batch_id
                  JOIN product p ON p.product_id=i.product_id
                  LEFT JOIN mcp_supplier_return_signed s ON s.return_id=i.return_id AND s.item_id=i.item_id
                 WHERE i.return_id=? ORDER BY i.item_id
                """,id));
        return result;
    }

    @Transactional
    public Map<String,Object> approveForMcp(String no) {
        requireLinked();
        var order = supplierOrder(no,true);
        long id = number(order,"return_id");
        Long actor = operators.current().userId();
        if (actor==null || actor==number(order,"created_by"))
            throw new AccessDeniedException("退货申请须由其他有权限的人员审批");
        if (!Set.of("pending_finance","pending_handoff").contains(order.get("status")) ||
                !jdbc.queryForList("SELECT 1 FROM mcp_supplier_return_flow WHERE return_id=?",id).isEmpty())
            throw new IllegalArgumentException("退货暂不可审批，请检查财务处理和审批状态");
        jdbc.update("INSERT INTO mcp_supplier_return_flow(return_id,stage,approved_by) VALUES(?,'pending_decision',?)",id,actor);
        phase3Outbox.captureSupplierReturn(id);
        stock.writeAudit(SOURCE,"mcp_approve",id,no,"院方审批通过，等待供应商决定");
        return collaboration(no);
    }

    public record Shipment(String carrier,String trackingNo,String handoffProof) {}
    private static String shipmentField(String value,int limit) {
        String text=value==null?"":value.strip();
        if(text.length()>limit) throw new IllegalArgumentException("交运资料过长，请核对后重试");
        return text;
    }

    @Transactional
    public Map<String,Object> shipment(String no,Shipment shipment) {
        requireLinked();
        var order = supplierOrder(no,true);
        long id = number(order,"return_id");
        String carrier=shipmentField(shipment.carrier(),100);
        String tracking=shipmentField(shipment.trackingNo(),100);
        String proof=shipmentField(shipment.handoffProof(),500);
        if (proof.isBlank() && (carrier.isBlank() || tracking.isBlank()))
            throw new IllegalArgumentException("请登记承运商和运单号，或填写实际线下交接凭证");
        if (!"confirmed".equals(order.get("status")) || jdbc.update("""
                UPDATE mcp_supplier_return_flow SET stage='shipped',carrier=?,tracking_no=?,handoff_proof=?,
                       shipped_by=?,shipped_at=NOW(6) WHERE return_id=? AND stage='confirmed'
                """,carrier,tracking,proof,operators.current().userId(),id)!=1)
            throw new IllegalArgumentException("请先完成扫码交接，并检查是否已登记交运");
        phase3Outbox.captureSupplierReturn(id);
        stock.writeAudit(SOURCE,"shipment",id,no,"登记交运凭证，等待供应商签收");
        return collaboration(no);
    }

    private List<Map<String,Object>> expected(long id) {
        return jdbc.queryForList("""
                SELECT CASE WHEN i.label_id IS NOT NULL THEN 'package' WHEN i.trace_code_id IS NOT NULL THEN 'trace' ELSE 'batch' END type,
                       p.product_code productCode,p.product_name productName,
                       CASE WHEN i.label_id IS NOT NULL THEN q.label_no WHEN i.trace_code_id IS NOT NULL THEN u.unique_code ELSE b.system_batch_no END scanCode,
                       GROUP_CONCAT(CONCAT(loc.location_code,' × ',i.quantity) ORDER BY i.balance_id SEPARATOR '、') AS locations,
                       IF(i.label_id IS NOT NULL,1,SUM(i.quantity)) quantity
                  FROM stock_return_item i JOIN product p ON p.product_id=i.product_id
                  JOIN inventory_batch b ON b.batch_id=i.batch_id
                  LEFT JOIN inventory_balance bal ON bal.balance_id=i.balance_id
                  LEFT JOIN warehouse_location loc ON loc.location_id=bal.location_id
                  LEFT JOIN quota_package_label q ON q.label_id=i.label_id
                  LEFT JOIN udi_trace_code u ON u.trace_code_id=i.trace_code_id
                 WHERE i.return_id=?
                 GROUP BY i.label_id,i.trace_code_id,p.product_code,p.product_name,scanCode
                """,id);
    }
    public Map<String,Object> handoffItems(String no) {
        var order=supplierOrder(no,false);
        var rows=expected(number(order,"return_id"));
        rows.forEach(row->row.remove("scanCode"));
        return Map.of("rows",rows);
    }
    @Transactional
    public Map<String,Object> handoff(String no,List<Scan> scans) {
        var order=supplierOrder(no,true);
        long id=number(order,"return_id");
        Long actor=operators.current().userId();
        if(actor==null) throw new AccessDeniedException("无法识别交接人员");
        if(scans==null || scans.isEmpty())throw new IllegalArgumentException("请扫描交接实物");
        var actual=new java.util.TreeMap<String,BigDecimal>();
        for(var scan:scans) {
            if(scan==null || scan.code()==null || scan.code().isBlank() || scan.code().length()>256 || scan.quantity()==null)
                throw new IllegalArgumentException("请核对扫码内容");
            QuantityRules.positive(scan.quantity(),"交接数量");
            if(actual.put(scan.code().trim(),scan.quantity().setScale(0))!=null)
                throw new IllegalArgumentException("扫描码重复，请合并同批次数量");
        }
        String json=new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(actual).toString();
        var result=Map.<String,Object>of("returnNo",no,"status","confirmed","noticeStatus","queued");
        if("confirmed".equals(order.get("status"))) {
            if(jdbc.queryForList("SELECT return_id FROM supplier_return_handoff WHERE return_id=? AND operator_id=? AND scanned_items=CAST(? AS JSON)",id,actor,json).isEmpty())
                throw new IllegalArgumentException("退货已处理，交接记录不符");
            return result;
        }
        if(!"pending_handoff".equals(order.get("status")))throw new IllegalArgumentException("退货单不在待交接状态");
        if (linked()) {
            int changed=jdbc.update("UPDATE mcp_supplier_return_flow SET stage='confirmed' WHERE return_id=? AND stage='accepted'",id);
            if(changed!=1) throw new IllegalArgumentException("请先完成院方审批并取得供应商同意");
        } else if (!jdbc.queryForList("SELECT 1 FROM mcp_supplier_return_flow WHERE return_id=?",id).isEmpty()) {
            throw new IllegalArgumentException("该单使用退货协同，请先恢复原渠道");
        }
        var rows=expected(id);
        if(actual.size()!=rows.size()) throw new IllegalArgumentException("请按整单核对交接实物");
        for(var row:rows) {
            var qty=actual.remove(row.get("scanCode"));
            if(qty==null || qty.compareTo((BigDecimal)row.get("quantity"))!=0)
                throw new IllegalArgumentException("实物码或数量与退货明细不符");
        }
        jdbc.update("INSERT INTO supplier_return_handoff(return_id,operator_id,scanned_items) VALUES(?,?,CAST(? AS JSON))",id,actor,json);
        finalizeOrder(id,no,number(order,"source_warehouse_id"),null,false);
        phase3Outbox.captureSupplierReturn(id);
        stock.writeAudit(SOURCE,"supplier_handoff",id,no,"医院扫码交接，协同退货通知已入队");
        return result;
    }

    private Map<String, Object> submittedResult(Map<String, Object> row, Long operatorId) {
        if (number(row, "created_by") != operatorId) throw new AccessDeniedException("退货提交标识已被占用");
        return Map.of("returnNo", row.get("return_no"), "status", row.get("status"));
    }

    @Transactional
    public Map<String, Object> confirmWarehouseReturn(String no) {
        var order = requireRow("SELECT * FROM stock_return_order WHERE return_no=? AND return_kind='department' FOR UPDATE", no);
        long sourceId = number(order, "source_warehouse_id");
        var source = sourceWarehouse(sourceId);
        if ("confirmed".equals(order.get("status"))) return Map.of("returnNo", no, "status", "confirmed");
        if (!"pending_confirm".equals(order.get("status"))) throw new IllegalArgumentException("退库单已处理");
        long destination = number(order, "destination_warehouse_id");
        requireCenter(destination, source.get("campus"));
        finalizeOrder(number(order, "return_id"), no, sourceId, destination, true);
        stock.writeAudit(SOURCE, "warehouse_confirm", number(order, "return_id"), no, "中心库确认科室退库");
        return Map.of("returnNo", no, "status", "confirmed");
    }

    @Transactional
    public Map<String, Object> cancelWarehouseReturn(String no) {
        var order = requireRow("SELECT * FROM stock_return_order WHERE return_no=? FOR UPDATE", no);
        if (order.get("dept_id") instanceof Number dept) access.requireDepartment(dept.longValue());
        else if (!access.isUnrestricted()) throw new AccessDeniedException("无权取消该退库单");
        var operator = operators.current();
        if (Integer.valueOf(com.hospital.spd.common.OperatorContext.DATA_SCOPE_SELF).equals(operator.dataScope())
                && (operator.userId() == null || number(order, "created_by") != operator.userId())) {
            throw new AccessDeniedException("只能取消本人登记的退库单");
        }
        boolean supplier="supplier".equals(order.get("return_kind"));
        boolean uncredited=supplier && "pending_handoff".equals(order.get("status"))
                && jdbc.queryForList("SELECT return_id FROM supplier_return_credit WHERE return_id=? FOR UPDATE",number(order,"return_id")).isEmpty();
        if (!uncredited && !(supplier ? "pending_finance" : "pending_confirm").equals(order.get("status"))) throw new IllegalArgumentException("退库单已处理");
        long id = number(order, "return_id");
        var items = items(id);
        pricing.lockProducts(items.stream().map(row -> number(row, "product_id")).toList());
        var restoredLabels = new HashSet<Long>();
        for (var item : items) {
            String prior=supplier ? (String)item.get("reserved_from_status") : "signed";
            if (prior==null && (item.get("label_id")!=null || item.get("trace_code_id")!=null))
                throw new IllegalArgumentException("缺少预占前状态，请核对原始实物记录");
            stock.releaseLockedToAvailable(number(item, "balance_id"), (BigDecimal) item.get("quantity"));
            if (item.get("label_id") instanceof Number label) {
                if (restoredLabels.add(label.longValue())) {
                    changeReservedPackage(label.longValue(), number(order, "source_warehouse_id"),
                            number(order, "source_warehouse_id"), prior, no);
                }
            } else if (item.get("trace_code_id") != null) {
                requireReservedTrace(number(item, "trace_code_id"), number(order, "source_warehouse_id"));
                setTrace(number(item, "trace_code_id"), number(order, "source_warehouse_id"), prior, no, "科室退库撤销");
            }
        }
        jdbc.update("UPDATE stock_return_order SET status='cancelled' WHERE return_id=?", id);
        if (supplier && jdbc.update("UPDATE mcp_supplier_return_flow SET stage='cancelled' WHERE return_id=?",id)==1) {
            requireLinked();
            phase3Outbox.captureSupplierReturn(id);
        }
        stock.writeAudit(SOURCE, "cancel", id, no, "取消退货预占");
        return Map.of("returnNo", no, "status", "cancelled");
    }

    // All loose, traced and package items now have their physical batch. A failure rolls back all reservations.
    private void validateReturnDeadline(long returnId) {
        var deadlines = jdbc.query("""
                SELECT b.expire_date, t.notice_months, DATE(r.create_time) AS applied_on
                  FROM stock_return_order r JOIN stock_return_item i ON i.return_id=r.return_id
                  LEFT JOIN inventory_batch b ON b.batch_id=i.batch_id
                  LEFT JOIN supplier_return_terms t ON t.batch_id=b.batch_id
                 WHERE r.return_id=? FOR SHARE
                """, (rs, row) -> checkDeadline(rs.getObject("expire_date", LocalDate.class),
                        rs.getObject("notice_months", Integer.class), rs.getObject("applied_on", LocalDate.class)), returnId);
        LocalDate earliest = deadlines.stream().min(LocalDate::compareTo)
                .orElseThrow(() -> new IllegalArgumentException("未找到实物批次，请重新选择退货库存"));
        jdbc.update("UPDATE stock_return_order SET near_expiry_deadline=? WHERE return_id=?", earliest, returnId);
    }

    static LocalDate checkDeadline(LocalDate expires, Integer months, LocalDate applied) {
        if (expires == null) throw new IllegalArgumentException("该批次缺少实物有效期，请先核对批次信息");
        if (months == null || months <= 0) {
            throw new IllegalArgumentException("该批次未登记合同退货月数，请先补齐合同条款");
        }
        LocalDate deadline = expires.minusMonths(months);
        if (applied.isAfter(deadline)) {
            throw new IllegalArgumentException("近效期退货最迟申请日为" + deadline + "，已超过期限，请核对批次和合同");
        }
        return deadline;
    }

    private void reserveLoose(ReturnRequest request, long returnId, Selection selection, boolean fromDepartment) {
        var row = requireRow("""
                SELECT bal.balance_id AS balanceId, bal.location_id AS locationId, bal.product_id AS productId, bal.batch_id AS batchId,
                       b.supplier_id AS supplierId, bal.available_qty AS available,
                       b.ownership_type AS ownership, b.settlement_mode AS settlementMode,
                       COALESCE(p.is_high_value,0) AS highValue,
                       EXISTS(SELECT 1 FROM inventory_batch_trace_code tc WHERE tc.batch_id=b.batch_id) AS hasTraces
                  FROM inventory_balance bal JOIN inventory_batch b ON b.batch_id=bal.batch_id
                  JOIN product p ON p.product_id=bal.product_id
                  LEFT JOIN warehouse_location loc ON loc.location_id=bal.location_id
                 WHERE bal.balance_id=? AND bal.warehouse_id=? AND %s FOR UPDATE
                """.formatted(returnableLocation(fromDepartment)), selection.id(), request.sourceWarehouseId());
        requireSupplier(request, row.get("supplierId"));
        if (fromDepartment && "supplier".equals(request.kind()) && "consignment".equals(row.get("ownership"))
                && ("department_receipt".equals(row.get("settlementMode")) || "department_consumption".equals(row.get("settlementMode")))) {
            throw new IllegalArgumentException("科室寄售散货请先退回一级库冲销签收结算，再办理供应商退货");
        }
        if (affirmative(row.get("highValue")) || affirmative(row.get("hasTraces"))) {
            throw new IllegalArgumentException("高值耗材请按唯一码选择退货");
        }
        long batch = number(row, "batchId");
        BigDecimal packageStock = row.get("locationId") != null ? BigDecimal.ZERO : jdbc.queryForObject("""
                SELECT COALESCE(SUM(s.source_qty),0) FROM quota_package_label_source s
                  JOIN quota_package_label q ON q.label_id=s.label_id
                 WHERE s.batch_id=? AND q.warehouse_id=? AND q.status='signed' FOR SHARE
                """, BigDecimal.class, batch, request.sourceWarehouseId());
        if (((BigDecimal) row.get("available")).subtract(packageStock).compareTo(selection.quantity()) < 0) {
            throw new IllegalArgumentException("所选批次可退散货数量不足，定数包库存须按包码选择");
        }
        reserveBalance(selection.id(), selection.quantity());
        insertItem(returnId, number(row, "productId"), batch, selection.id(), null, null, selection.quantity());
    }

    private void requireUnsettledInstance(long trace) {
        if (!jdbc.queryForList("SELECT item_id FROM settlement_bill_item WHERE trace_code_id=? FOR UPDATE",
                Long.class,trace).isEmpty()) throw new IllegalArgumentException("实例已有结算记录，禁止退货，请核查库存状态");
    }

    private void reserveTrace(ReturnRequest request, long returnId, Selection selection, boolean department) {
        var row = requireRow("""
                SELECT t.lifecycle_status AS status,b.supplier_id AS supplierId,b.product_id AS productId,b.batch_id AS batchId
                  FROM inventory_batch_trace_code t JOIN inventory_batch b ON b.batch_id=t.batch_id
                  JOIN udi_trace_code u ON u.trace_code_id=t.trace_code_id AND u.trace_scope='high_value'
                 WHERE t.trace_code_id=? AND t.current_warehouse_id=? FOR UPDATE
                """, selection.id(), request.sourceWarehouseId());
        requireSupplier(request, row.get("supplierId"));
        List<String> statuses = department ? List.of("signed") : List.of("in_stock", "signed");
        if (!statuses.contains(String.valueOf(row.get("status")))) throw new IllegalArgumentException("唯一码已被占用或不可退货");
        long product = number(row, "productId");
        long batch = number(row, "batchId");
        requireUnsettledInstance(selection.id());
        long balance = reserve(request.sourceWarehouseId(), product, batch, BigDecimal.ONE);
        {
            jdbc.update("UPDATE inventory_batch_trace_code SET lifecycle_status='return_reserved' WHERE trace_code_id=?", selection.id());
            jdbc.update("UPDATE udi_trace_code SET current_status='return_reserved' WHERE trace_code_id=?", selection.id());
        }
        insertItem(returnId, product, batch, balance, selection.id(), null, BigDecimal.ONE);
        if (!department) jdbc.update("UPDATE stock_return_item SET reserved_from_status=? WHERE return_id=? AND trace_code_id=?",
                row.get("status"),returnId,selection.id());
    }

    private void reservePackage(ReturnRequest request, long returnId, Selection selection, String no, boolean department) {
        var label = requireRow("""
                SELECT product_id AS productId,status,package_quantity AS quantity
                  FROM quota_package_label WHERE label_id=? AND warehouse_id=? FOR UPDATE
                """, selection.id(), request.sourceWarehouseId());
        boolean signed = "signed".equals(label.get("status"));
        if (!signed && (department || !"available".equals(label.get("status")))) {
            throw new IllegalArgumentException("定数包当前状态不可退货");
        }
        var parts = jdbc.queryForList("""
                SELECT s.batch_id AS batchId,s.source_qty AS quantity,b.supplier_id AS supplierId
                  FROM quota_package_label_source s JOIN inventory_batch b ON b.batch_id=s.batch_id
                 WHERE s.label_id=? ORDER BY s.source_id FOR SHARE
                """, selection.id());
        if (parts.isEmpty() || parts.stream().map(row -> (BigDecimal) row.get("quantity")).reduce(BigDecimal.ZERO, BigDecimal::add)
                .compareTo((BigDecimal) label.get("quantity")) != 0) throw new IllegalArgumentException("定数包来源数量不完整");
        for (var part : parts) requireSupplier(request, part.get("supplierId"));
        long trace = packages.ensureTrace(selection.id());
        requireUnsettledInstance(trace);
        long product = number(label, "productId");
        for (var part : parts) {
            long batch = number(part, "batchId");
            BigDecimal quantity = (BigDecimal) part.get("quantity");
            if (!signed) {
                Long in = stock.receiveAvailable(request.sourceWarehouseId(), product, batch, quantity,
                        "quota_unpack_in", SOURCE, returnId, "中心库定数包按来源批次退货：" + no);
                link(in, trace, selection.id(), quantity);
            }
            long balance = reserve(request.sourceWarehouseId(), product, batch, quantity);
            insertItem(returnId, product, batch, balance, trace, selection.id(), quantity);
        }
        if (!department) jdbc.update("UPDATE stock_return_item SET reserved_from_status=? WHERE return_id=? AND label_id=?",
                label.get("status"),returnId,selection.id());
        String status = "return_reserved";
        jdbc.update("UPDATE quota_package_label SET status=?,version=version+1 WHERE label_id=?", status, selection.id());
        packages.transitionLabel(selection.id(), status, "stock_return_reserve",
                department ? "科室定数包退库预占" : "供应商退包预占", no, null, null, request.reason(), 90);
    }

    @Transactional
    public Map<String,Object> setPeriod(String period, boolean open) {
        requireFinance();
        if (!period.matches("[0-9]{4}-(0[1-9]|1[0-2])")) throw new IllegalArgumentException("请选择有效结算月份");
        jdbc.update("""
                INSERT INTO finance_open_period(period_code,is_open,changed_by) VALUES (?,?,?)
                ON DUPLICATE KEY UPDATE is_open=?,changed_by=?
                """,period,open,operators.current().userId(),open,operators.current().userId());
        stock.writeAudit("finance_open_period",open?"open":"close",null,period,"财务调整开放期");
        return Map.of("period",period,"open",open);
    }

    private void requireFinance() {
        access.requirePermission("settlement-reconciliation:write");
        if (!access.isUnrestricted()) throw new AccessDeniedException("跨库红冲需全院结算权限");
    }

    @Transactional
    public Map<String,Object> approveCredit(String no,String period,String receipt) {
        requireFinance();
        if (receipt==null || receipt.isBlank() || receipt.length()>96) throw new IllegalArgumentException("请输入有效财务回执号");
        receipt=receipt.trim();
        var order=requireRow("SELECT * FROM stock_return_order WHERE return_no=? AND return_kind='supplier' FOR UPDATE",no);
        long id=number(order,"return_id");
        if ("confirmed".equals(order.get("status")) || "pending_handoff".equals(order.get("status"))) {
            var done=requireRow("""
                    SELECT c.receipt_no,b.settlement_period,b.settlement_no FROM supplier_return_credit c
                      JOIN settlement_bill b ON b.settlement_id=c.settlement_id WHERE c.return_id=?
                    """,id);
            if (!receipt.equals(done.get("receipt_no")) || !period.equals(done.get("settlement_period")))
                throw new IllegalArgumentException("退货已审核，回执或期间不一致");
            return Map.of("returnNo",no,"settlementNo",done.get("settlement_no"),"status",order.get("status"));
        }
        if (!"pending_finance".equals(order.get("status"))) throw new IllegalArgumentException("退货单不在待财务审核状态");
        var stages=jdbc.queryForList("SELECT stage FROM mcp_supplier_return_flow WHERE return_id=? FOR UPDATE",String.class,id);
        boolean coordinated=linked() || !stages.isEmpty();
        if (coordinated && !stages.equals(List.of("accepted")))
            throw new IllegalArgumentException("请先完成院方审批并取得供应商同意，再审核冲减");
        if (jdbc.queryForList("SELECT period_code FROM finance_open_period WHERE period_code=? AND is_open=1 FOR UPDATE",String.class,period).isEmpty())
            throw new IllegalArgumentException("所选期间未开放");
        var lines=items(id);
        pricing.lockProducts(lines.stream().map(row->number(row,"product_id")).toList());
        String bill=stock.nextNo(com.hospital.spd.common.service.DocumentKind.SETTLEMENT_BILL);
        jdbc.update("""
                INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status,confirm_time)
                VALUES (?,?,?,'purchase_in',0,'confirmed',NOW())
                """,bill,order.get("supplier_id"),period);
        long billId=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        jdbc.update("INSERT INTO supplier_return_credit(return_id,settlement_id,receipt_no,approved_by) VALUES (?,?,?,?)",
                id,billId,receipt,operators.current().userId());
        BigDecimal total=BigDecimal.ZERO;
        for (var item:lines) {
            var originals=jdbc.queryForList("""
                    SELECT b.status AS original_status,i.settlement_id,i.item_id,i.quantity,i.unit_price,i.amount,i.goods_type FROM settlement_bill_item i
                      JOIN settlement_bill b ON b.settlement_id=i.settlement_id
                     WHERE i.batch_id=? AND i.product_id=? AND b.supplier_id=? AND i.source_biz_type='receiving_order_item'
                       AND b.status IN ('pending_confirm','confirmed') FOR UPDATE
                    """,item.get("batch_id"),item.get("product_id"),order.get("supplier_id"));
            if (originals.size()!=1) throw new IllegalArgumentException("无法唯一定位原采购应付行，请按结算来源分单");
            var original=originals.get(0);
            if (coordinated && !"confirmed".equals(original.get("original_status")))
                throw new IllegalArgumentException("请先由院方确认原结算单，再审核退货冲减");
            BigDecimal quantity=(BigDecimal)item.get("quantity");
            BigDecimal price=(BigDecimal)original.get("unit_price");
            var used=FinanceCreditService.usedCredits(jdbc,original.get("item_id"));
            BigDecimal amount=creditAmount(quantity,price,original,used);
            if (amount.signum()<0 || quantity.add((BigDecimal)used.get("qty")).compareTo((BigDecimal)original.get("quantity"))>0
                    || amount.add((BigDecimal)used.get("amt")).compareTo((BigDecimal)original.get("amount"))>0)
                throw new IllegalArgumentException("累计退货数量或金额超出原应付行");
            InvoiceService.requireNetPayable(jdbc,number(original,"settlement_id"),amount);
            jdbc.update("INSERT INTO supplier_return_credit_line(return_item_id,original_item_id,quantity,amount) VALUES (?,?,?,?)",
                    item.get("item_id"),original.get("item_id"),quantity,amount);
            jdbc.update("""
                    INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,quantity,unit_price,amount,goods_type)
                    VALUES (?,'supplier_return_credit',?,?,?,?,?,?,?)
                    """,billId,item.get("item_id"),item.get("product_id"),item.get("batch_id"),quantity.negate(),price,amount.negate(),original.get("goods_type"));
            copySettlementCampus(billId,number(original,"item_id"),"supplier_return_credit",number(item,"item_id"));
            total=total.add(amount);
        }
        jdbc.update("UPDATE settlement_bill SET total_amount=? WHERE settlement_id=?",total.negate(),billId);
        jdbc.update("UPDATE stock_return_order SET status='pending_handoff' WHERE return_id=?",id);
        if (phase3Outbox != null) phase3Outbox.captureSettlement(billId);
        stock.writeAudit(SOURCE,"approve_credit",id,no,"红冲单 "+bill+" 期间 "+period+" 金额 "+total);
        return Map.of("returnNo",no,"settlementNo",bill,"status","pending_handoff");
    }

    private record CreditBill(long supplier, String mode) {}

    // 三级退回的拆包散货先按实际退回数冲原拆包行，余量再按最近签收分摊。
    // 可退上限和原行总量必须分开，部分退货不能提前用掉原行全部金额。
    private void creditDepartmentReceipts(List<Map<String,Object>> items, long source, String no) {
        Map<CreditBill, Long> bills = new LinkedHashMap<>();
        for (var item : items) {
            if (item.get("trace_code_id") != null || item.get("label_id") != null) continue;
            var batches = jdbc.queryForList("""
                    SELECT ib.supplier_id FROM inventory_batch ib JOIN product p ON p.product_id=ib.product_id
                     WHERE ib.batch_id=? AND ib.product_id=? AND ib.ownership_type='consignment'
                       AND ib.settlement_mode IN ('department_receipt','department_consumption')
                       AND COALESCE(p.is_high_value,0)=0 FOR UPDATE
                    """, item.get("batch_id"), item.get("product_id"));
            if (batches.isEmpty()) continue;
            if (!(batches.get(0).get("supplier_id") instanceof Number supplier)) {
                throw new IllegalArgumentException("寄售批次缺少供应商，无法冲销签收结算");
            }
            var originals = new ArrayList<>(jdbc.queryForList("""
                    SELECT i.item_id,i.settlement_id,i.quantity,i.amount,i.unit_price,i.goods_type,i.requisition_type,
                           b.settlement_mode,b.status AS original_status,SUM(r.quantity) AS returned_qty
                      FROM tertiary_loose_return r
                      JOIN settlement_bill_item i ON i.item_id=r.original_item_id AND i.batch_id=r.batch_id
                           AND i.source_biz_type='department_consumption_item' AND i.source_biz_id=r.consumption_item_id
                      JOIN settlement_bill b ON b.settlement_id=i.settlement_id
                     WHERE r.batch_id=? AND i.product_id=? AND r.warehouse_id=? AND b.supplier_id=?
                       AND b.status IN ('pending_confirm','confirmed')
                     GROUP BY i.item_id,i.settlement_id,i.quantity,i.amount,i.unit_price,i.goods_type,i.requisition_type,b.settlement_mode,b.status
                     ORDER BY MAX(r.return_id) DESC FOR UPDATE
                    """, item.get("batch_id"), item.get("product_id"), source, supplier.longValue()));
            BigDecimal remaining = (BigDecimal) item.get("quantity");
            if (!originals.isEmpty()) {
                BigDecimal paid=jdbc.queryForObject("""
                        SELECT COALESCE(SUM(qty),0) FROM loose_settled_delta
                         WHERE warehouse_id=? AND batch_id=? AND location_id IS NULL FOR SHARE
                        """,BigDecimal.class,source,item.get("batch_id"));
                if (paid==null || remaining.compareTo(paid)>0)
                    throw new IllegalArgumentException("该库房同批次已结算散货余额不足，不能重复冲销");
            }
            originals.addAll(jdbc.queryForList("""
                    SELECT i.item_id,i.settlement_id,i.quantity,i.amount,i.unit_price,i.goods_type,i.requisition_type,b.settlement_mode,b.status AS original_status
                      FROM settlement_bill_item i
                      JOIN settlement_bill b ON b.settlement_id=i.settlement_id
                      JOIN inventory_event e ON e.event_id=i.source_biz_id AND e.batch_id=i.batch_id AND e.product_id=i.product_id
                     WHERE i.source_biz_type='department_receipt' AND i.batch_id=? AND i.product_id=?
                       AND e.warehouse_id=? AND e.qty_change>0 AND b.supplier_id=?
                       AND b.status IN ('pending_confirm','confirmed')
                     ORDER BY e.event_time DESC,e.event_id DESC FOR UPDATE
                    """, item.get("batch_id"), item.get("product_id"), source, supplier.longValue()));
            for (var original : originals) {
                if (remaining.signum() == 0) break;
                var used = FinanceCreditService.usedCredits(jdbc,original.get("item_id"));
                BigDecimal ceiling=(BigDecimal) original.get("quantity");
                if (original.get("returned_qty") instanceof BigDecimal returned) ceiling=ceiling.min(returned);
                BigDecimal available = ceiling.subtract((BigDecimal) used.get("qty"));
                if (available.signum()<0) throw new IllegalArgumentException("原结算已冲数量超过可退上限");
                if (available.signum() == 0) continue;
                if (linked() && !"confirmed".equals(original.get("original_status")))
                    throw new IllegalArgumentException("请先确认对应的科室原结算单，再办理退库冲减");
                BigDecimal quantity = remaining.min(available);
                BigDecimal price = (BigDecimal) original.get("unit_price");
                BigDecimal amount = creditAmount(quantity,price,original,used);
                if (quantity.signum() <= 0 || amount.add((BigDecimal) used.get("amt")).compareTo((BigDecimal) original.get("amount")) > 0) {
                    throw new IllegalArgumentException("累计退库数量或金额超出原结算行");
                }
                InvoiceService.requireNetPayable(jdbc, number(original, "settlement_id"), amount);
                var key=new CreditBill(supplier.longValue(),(String)original.get("settlement_mode"));
                long bill = bills.computeIfAbsent(key, this::newDepartmentCreditBill);
                jdbc.update("""
                        INSERT INTO department_return_credit_line(return_item_id,original_item_id,settlement_id,quantity,amount)
                        VALUES (?,?,?,?,?)
                        """, item.get("item_id"), original.get("item_id"), bill, quantity, amount);
                long line = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
                jdbc.update("""
                        INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,
                                                         quantity,unit_price,amount,goods_type,requisition_type)
                        VALUES (?,'department_return_credit',?,?,?,?,?,?,?,?)
                        """, bill, line, item.get("product_id"), item.get("batch_id"), quantity.negate(), price,
                        amount.negate(), original.get("goods_type"), original.get("requisition_type"));
                copySettlementCampus(bill,number(original,"item_id"),"department_return_credit",line);
                jdbc.update("UPDATE settlement_bill SET total_amount=total_amount-? WHERE settlement_id=?", amount, bill);
                remaining = remaining.subtract(quantity);
            }
            if (remaining.signum() > 0) throw new IllegalArgumentException("该库房同批次原签收结算可冲数量不足，请核对拆包退回和签收记录");
        }
        for (long bill : bills.values()) {
            if (phase3Outbox != null) phase3Outbox.captureSettlement(bill);
            stock.writeAudit("settlement_bill", "department_return_credit", bill, no, "科室退库冲销原结算：" + no);
        }
    }

    private void copySettlementCampus(long bill,long original,String type,long source) {
        jdbc.update("""
                UPDATE settlement_bill_item credit JOIN settlement_bill_item origin ON origin.item_id=?
                   SET credit.attribution_basis=origin.attribution_basis, credit.settlement_campus=origin.settlement_campus
                 WHERE credit.settlement_id=? AND credit.source_biz_type=? AND credit.source_biz_id=?
                """,original,bill,type,source);
    }

    private long newDepartmentCreditBill(CreditBill key) {
        jdbc.update("""
                INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status)
                VALUES (?,?,DATE_FORMAT(CURRENT_DATE,'%Y-%m'),?,0,'pending_confirm')
                """, stock.nextNo(DocumentKind.SETTLEMENT_BILL), key.supplier(),key.mode());
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void finalizeOrder(long id, String no, long source, Long destination, boolean department) {
        var items = items(id);
        if (items.isEmpty()) throw new IllegalArgumentException("退货单缺少库存明细");
        pricing.lockProducts(items.stream().map(row -> number(row, "product_id")).toList());
        if (department) creditDepartmentReceipts(items, source, no);
        var transferredLabels = new HashSet<Long>();
        for (var item : items) {
            long product = number(item, "product_id");
            long batch = number(item, "batch_id");
            BigDecimal quantity = (BigDecimal) item.get("quantity");
            Long trace = item.get("trace_code_id") instanceof Number n ? n.longValue() : null;
            Long label = item.get("label_id") instanceof Number n ? n.longValue() : null;
            if (trace != null && label == null) requireReservedTrace(trace, source);
            if (!department && label!=null && transferredLabels.add(label)) {
                if (jdbc.update("UPDATE quota_package_label SET status='returned',version=version+1 WHERE label_id=? AND warehouse_id=? AND status='return_reserved'",label,source)!=1)
                    throw new IllegalArgumentException("退包预占状态已变化");
                packages.transitionLabel(label,"returned","supplier_return","扫码交还供应商",no,null,null,"退货交接",90);
            }
            Long out = stock.consumeLocked(number(item, "balance_id"), source, product, batch, quantity,
                    department ? "warehouse_transfer_out" : "supplier_return_out", SOURCE, id, "确认退货：" + no);
            link(out, trace, label, quantity);
            if (destination != null) {
                Long in = stock.receiveAvailable(destination, product, batch, quantity,
                        "warehouse_transfer_in", SOURCE, id, "中心库确认退库：" + no);
                link(in, trace, label, quantity);
                if (label != null) {
                    long centerBalance = reserve(destination, product, batch, quantity);
                    Long packed = stock.consumeLocked(centerBalance, destination, product, batch, quantity,
                            "quota_pack_out", SOURCE, id, "中心库保留退回定数包：" + no);
                    link(packed, trace, label, quantity);
                    transferredLabels.add(label);
                }
            }
            if (trace != null && label == null) setTrace(trace, destination, department ? "in_stock" : "supplier_returned", no,
                    department ? "中心库确认退库" : "高值耗材退还供应商");
        }
        if(department) for (Long label : transferredLabels) changeReservedPackage(label, source, destination, "available", no);
        jdbc.update("UPDATE stock_return_order SET status='confirmed',confirm_time=NOW() WHERE return_id=?", id);
    }

    private void changeReservedPackage(long label, long source, long destination, String status, String no) {
        int changed = jdbc.update("""
                UPDATE quota_package_label SET warehouse_id=?,status=?,version=version+1
                 WHERE label_id=? AND warehouse_id=? AND status='return_reserved'
                """, destination, status, label, source);
        if (changed != 1) throw new IllegalArgumentException("退库定数包预占状态已变化，请核对库存");
        boolean moved = source != destination;
        String location = null;
        if (moved) {
            jdbc.update("UPDATE quota_package_label_source SET warehouse_id=? WHERE label_id=?", destination, label);
            jdbc.update("UPDATE udi_trace_code SET current_department=NULL WHERE trace_code_id=(SELECT trace_code_id FROM quota_package_label WHERE label_id=?)", label);
            location = jdbc.queryForObject("SELECT warehouse_name FROM warehouse WHERE warehouse_id=?", String.class, destination);
        }
        packages.transitionLabel(label, status, moved ? "stock_return_confirm" : "stock_return_cancel",
                moved ? "中心库确认定数包退库" : "撤销定数包退库预占", no, location, null, null, 90);
    }

    private void requireReservedTrace(long trace, long warehouse) {
        if (jdbc.queryForList("""
                SELECT trace_code_id FROM inventory_batch_trace_code WHERE trace_code_id=? AND current_warehouse_id=?
                   AND lifecycle_status='return_reserved' FOR UPDATE
                """, Long.class, trace, warehouse).isEmpty()) {
            throw new IllegalArgumentException("退库唯一码预占状态已变化，请核对库存");
        }
    }

    private void setTrace(long trace, Long warehouse, String status, String no, String eventName) {
        jdbc.update("UPDATE inventory_batch_trace_code SET current_warehouse_id=?,lifecycle_status=? WHERE trace_code_id=?",
                warehouse, status, trace);
        jdbc.update("""
                UPDATE udi_trace_code u LEFT JOIN warehouse w ON w.warehouse_id=?
                   LEFT JOIN sys_dept d ON d.dept_id=w.dept_id
                   SET u.current_status=?,u.current_location=w.warehouse_name,u.current_department=d.dept_name,
                       u.last_event_name=?,u.last_event_time=NOW()
                 WHERE u.trace_code_id=?
                """, warehouse, status, eventName, trace);
        jdbc.update("""
                INSERT INTO udi_trace_event(trace_code_id,event_no,event_type,event_name,biz_no,status,event_time,sort_order)
                VALUES (?,?,'stock_return',?,?,'done',NOW(),90)
                """, trace, stock.nextNo(DocumentKind.UDI_TRACE_EVENT), eventName, no);
    }

    private long selectedProduct(String type, long id) {
        String sql = switch (type) {
            case "batch" -> "SELECT product_id AS productId FROM inventory_balance WHERE balance_id=?";
            case "trace" -> "SELECT b.product_id AS productId FROM inventory_batch_trace_code t JOIN inventory_batch b ON b.batch_id=t.batch_id WHERE t.trace_code_id=?";
            case "package" -> "SELECT product_id AS productId FROM quota_package_label WHERE label_id=?";
            default -> throw new IllegalArgumentException("请选择退货库存类型");
        };
        return number(requireRow(sql, id), "productId");
    }

    private long reserve(long warehouse, long product, long batch, BigDecimal quantity) {
        long balance = number(requireRow("""
                SELECT balance_id AS id FROM inventory_balance WHERE warehouse_id=? AND product_id=? AND batch_id=?
                   AND location_id IS NULL FOR UPDATE
                """, warehouse, product, batch), "id");
        reserveBalance(balance, quantity);
        return balance;
    }

    private void reserveBalance(long balance, BigDecimal quantity) {
        if (jdbc.update("""
                UPDATE inventory_balance SET available_qty=available_qty-?,locked_qty=locked_qty+?
                 WHERE balance_id=? AND available_qty>=?
                """, quantity, quantity, balance, quantity) != 1) {
            throw new IllegalArgumentException("可退库存不足，请重新查询");
        }
    }

    private static boolean isDepartmentWarehouse(String type) {
        return !type.contains("三级") && (type.contains("二级") || type.contains("科室库"));
    }

    private Map<String, Object> sourceWarehouse(long id) {
        var warehouse = requireRow("""
                SELECT warehouse_type AS type,dept_id AS deptId,campus_name AS campus
                  FROM warehouse WHERE warehouse_id=? AND status=1 AND deleted=0
                """, id);
        String type = String.valueOf(warehouse.get("type"));
        if (type.contains("三级") || !type.contains("一级") && !type.contains("中心") && !"central".equals(type) && !isDepartmentWarehouse(type)) {
            throw new IllegalArgumentException("请选择一级库或二级库");
        }
        if (warehouse.get("deptId") instanceof Number dept) access.requireDepartment(dept.longValue());
        else if (!access.isUnrestricted()) throw new AccessDeniedException("当前账号无权操作中心库库存");
        return warehouse;
    }

    private void requireCenter(Long id, Object campus) {
        if (id == null || jdbc.queryForList("""
                SELECT warehouse_id FROM warehouse WHERE warehouse_id=? AND campus_name=? AND status=1 AND deleted=0
                   AND (warehouse_type LIKE '%一级%' OR warehouse_type LIKE '%中心%' OR warehouse_type='central')
                   AND warehouse_type NOT LIKE '%三级%' AND warehouse_type NOT LIKE '%二级%' AND warehouse_type NOT LIKE '%科室库%'
                """, Long.class, id, campus).isEmpty()) {
            throw new IllegalArgumentException("请选择同院区的启用中心库");
        }
    }

    private void requireSupplier(ReturnRequest request, Object actual) {
        if ("supplier".equals(request.kind()) && (!(actual instanceof Number supplier)
                || supplier.longValue() != request.supplierId().longValue())) {
            throw new IllegalArgumentException("库存来源供应商与退货供应商不一致，混供应商定数包须分批处理");
        }
    }

    private void insertItem(long id, long product, long batch, long balance, Long trace, Long label, BigDecimal quantity) {
        jdbc.update("""
                INSERT INTO stock_return_item(return_id,product_id,batch_id,balance_id,trace_code_id,label_id,quantity)
                VALUES (?,?,?,?,?,?,?)
                """, id, product, batch, balance, trace, label, quantity);
    }

    private List<Map<String, Object>> items(long id) {
        return jdbc.queryForList("SELECT * FROM stock_return_item WHERE return_id=? ORDER BY product_id,batch_id,item_id", id);
    }

    private void link(Long event, Long trace, Long label, BigDecimal quantity) {
        if (trace != null) stock.linkInventoryEventTraceCodes(event,
                List.of(new TraceLink(trace, label == null ? "high_value_unit" : "quota_package", quantity)));
    }

    private Map<String, Object> requireRow(String sql, Object... args) {
        var rows = jdbc.queryForList(sql, args);
        if (rows.size() != 1) throw new IllegalArgumentException("退货单或库存记录不存在，请刷新后重试");
        return rows.get(0);
    }

    private static long number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static boolean affirmative(Object value) {
        return Boolean.TRUE.equals(value) || value instanceof Number n && n.intValue() == 1;
    }
}
