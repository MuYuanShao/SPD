package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.common.service.DocumentNumberService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Owns supplier invoice registration, verification, and settlement linkage.
 */
@Service
public class InvoiceService {
    @org.springframework.beans.factory.annotation.Value("${SPD_MCP_ENABLED:false}")
    private boolean collaborationEnabled;

    private final JdbcTemplate jdbcTemplate;
    private final DocumentNumberService documentNumberService;
    private final AuditLogService auditLogService;

    public InvoiceService(JdbcTemplate jdbcTemplate, DocumentNumberService documentNumberService, AuditLogService auditLogService) {
        this.jdbcTemplate = jdbcTemplate;
        this.documentNumberService = documentNumberService;
        this.auditLogService = auditLogService;
    }

    public Map<String, Object> list(Map<String, String> params) {
        PageRequest page = PageRequest.from(params);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String keyword = params.getOrDefault("keyword", "").trim();
        String status = params.getOrDefault("status", "").trim();
        if (!keyword.isEmpty()) {
            where.append(" AND (si.invoice_no LIKE ? OR si.invoice_code LIKE ? OR si.invoice_number LIKE ? OR s.supplier_name LIKE ?)");
            for (int i = 0; i < 4; i++) args.add("%" + keyword + "%");
        }
        if (!status.isEmpty()) {
            where.append(" AND si.status = ?");
            args.add(status);
        }
        List<Object> listArgs = new ArrayList<>(args);
        listArgs.add(page.size());
        listArgs.add(page.offset());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT si.invoice_id AS invoiceId, si.invoice_no AS invoiceNo,
                       si.invoice_code AS invoiceCode, si.invoice_number AS invoiceNumber,
                       s.supplier_name AS supplierName,
                       DATE_FORMAT(si.invoice_date, '%Y-%m-%d') AS invoiceDate,
                       si.amount, si.tax_amount AS taxAmount, si.status,
                       si.amount - COALESCE((SELECT SUM(a.amount) FROM invoice_settlement_allocation a
                                              WHERE a.invoice_id=si.invoice_id),si.amount) AS roundingDifference,
                       COALESCE((SELECT GROUP_CONCAT(CONCAT(b.settlement_no,' / ',a.campus_name,' ¥',a.amount,
                            ' / ',a.confirmation_date,' ',a.supplier_confirmation) ORDER BY a.settlement_id,a.campus_name SEPARATOR '；')
                          FROM invoice_settlement_allocation a JOIN settlement_bill b ON b.settlement_id=a.settlement_id
                         WHERE a.invoice_id=si.invoice_id), sb.settlement_no) AS settlementNo, si.remark,
                       DATE_FORMAT(si.update_time, '%Y-%m-%d %H:%i:%s') AS updateTime,
                       DATE_FORMAT(si.create_time, '%Y-%m-%d %H:%i') AS createTime
                  FROM supplier_invoice si
                  JOIN supplier s ON s.supplier_id = si.supplier_id
                  LEFT JOIN settlement_bill sb ON sb.settlement_id = si.settlement_id
                """ + where + " ORDER BY si.create_time DESC LIMIT ? OFFSET ?", listArgs.toArray());
        String countSql = "SELECT COUNT(*) FROM supplier_invoice si JOIN supplier s ON s.supplier_id = si.supplier_id" + where;
        Long total = args.isEmpty()
                ? jdbcTemplate.queryForObject(countSql, Long.class)
                : jdbcTemplate.queryForObject(countSql, Long.class, args.toArray());
        return PageResponse.of(rows, total == null ? 0L : total, page);
    }

    public List<Map<String, Object>> options() {
        return jdbcTemplate.queryForList("""
                SELECT supplier_id AS supplierId, supplier_name AS supplierName
                  FROM supplier WHERE deleted = 0 AND status = 1
                 ORDER BY supplier_name
                """);
    }

    public List<Map<String,Object>> payables(long supplierId) {
        var rows = jdbcTemplate.queryForList("""
                SELECT p.settlement_id AS settlementId,p.settlement_no AS settlementNo,p.settlement_period AS period,
                       c.message_id AS confirmationMessage,DATE_FORMAT(c.confirmed_on,'%Y-%m-%d') AS confirmedOn,
                       p.campus_name AS campus,p.payable-COALESCE(a.used_amount,0) AS remaining
                  FROM invoice_campus_payable p LEFT JOIN (
                       SELECT a.settlement_id,a.campus_name,SUM(a.amount) used_amount
                         FROM invoice_settlement_allocation a JOIN supplier_invoice i ON i.invoice_id=a.invoice_id
                        WHERE i.status IN ('pending_verification','verified') GROUP BY a.settlement_id,a.campus_name
                  ) a ON a.settlement_id=p.settlement_id AND a.campus_name=p.campus_name
                  LEFT JOIN mcp_phase3_document d ON d.document_type='settlement' AND d.source_id=p.settlement_id
                  LEFT JOIN settlement_supplier_confirmation c ON c.settlement_id=p.settlement_id AND c.revision=d.revision AND c.active=1
                 WHERE p.supplier_id=? AND p.payable>COALESCE(a.used_amount,0)
                 ORDER BY p.settlement_id DESC,p.campus_name
                """, supplierId);
        return rows.stream().map(row -> {
            Map<String,Object> result = new java.util.LinkedHashMap<>(row);
            result.put("collaborationEnabled",collaborationEnabled);
            return result;
        }).toList();
    }

    private Map<String,Object> confirmation(long bill, Date invoiceDate) {
        var matches = jdbcTemplate.queryForList("""
                SELECT c.message_id,c.confirmed_on FROM settlement_supplier_confirmation c
                  JOIN mcp_phase3_document d ON d.document_type='settlement' AND d.source_id=c.settlement_id AND d.revision=c.revision AND d.published=1
                  JOIN settlement_bill b ON b.settlement_id=c.settlement_id AND b.total_amount=c.confirmed_amount
                  JOIN supplier s ON s.supplier_id=b.supplier_id
                  JOIN mcp_phase3_feedback f ON f.message_id=c.message_id AND f.supplier_code=s.supplier_code AND f.feedback_type='confirmed'
                 WHERE c.settlement_id=? AND c.active=1 AND c.confirmed_on<=? FOR SHARE
                """,bill,invoiceDate);
        if (matches.size()!=1) throw new IllegalArgumentException("请先由供应商确认当前版本结算单，确认日期不得晚于开票日期");
        return matches.get(0);
    }

    private record Slice(long bill, String campus) {}

    @Transactional
    public Map<String, Object> create(Map<String, Object> body) {
        long supplierId = longValue(body.get("supplierId"), "supplierId");
        String invoiceCode = required(body, "invoiceCode");
        String invoiceNumber = required(body, "invoiceNumber");
        Date invoiceDate = Date.valueOf(required(body, "invoiceDate"));
        BigDecimal amount = decimal(body.get("amount"), "amount");
        BigDecimal taxAmount = body.get("taxAmount") == null ? BigDecimal.ZERO : decimal(body.get("taxAmount"), "taxAmount");
        Long settlementId = nullableLong(body.get("settlementId"));
        String remark = text(body.get("remark"));
        Long supplierCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM supplier WHERE supplier_id = ? AND deleted = 0 AND status = 1 FOR SHARE", Long.class, supplierId);
        if (supplierCount == null || supplierCount == 0) throw new IllegalArgumentException("supplier not found or disabled");
        requireSettlementSupplier(settlementId, supplierId);
        if (settlementId != null || !(body.get("allocations") instanceof List<?> lines) || lines.isEmpty())
            throw new IllegalArgumentException("请关联供应商已确认的结算单并填写分配金额");
        String proof = collaborationEnabled ? "" : required(body,"supplierConfirmation");
        Date confirmation = collaborationEnabled ? invoiceDate : Date.valueOf(required(body,"confirmationDate"));
        String mode = required(body,"groupingMode");
        if (proof.length()>120 || confirmation.after(invoiceDate) || invoiceDate.toLocalDate().isAfter(java.time.LocalDate.now()))
            throw new IllegalArgumentException("请核对供应商确认凭据及日期，须先确认再开票且不能使用未来日期");
        if (!List.of("campus","combined").contains(mode) || amount.stripTrailingZeros().scale()>2
                || taxAmount.stripTrailingZeros().scale()>2 || taxAmount.compareTo(amount)>0)
            throw new IllegalArgumentException("请核对结算模式及发票金额，金额最多两位小数");
        Map<Slice,BigDecimal> allocations = new java.util.LinkedHashMap<>();
        Map<Long,BigDecimal> totals = new java.util.TreeMap<>();
        for (Object line : lines) {
            if (!(line instanceof Map<?,?> row)) throw new IllegalArgumentException("结算分配格式错误");
            long bill = longValue(row.get("settlementId"),"settlementId");
            String campus = text(row.get("campus"));
            BigDecimal value = new BigDecimal(String.valueOf(row.get("amount")));
            if (campus==null || campus.isBlank() || value.signum()<=0 || value.stripTrailingZeros().scale()>4
                    || allocations.putIfAbsent(new Slice(bill,campus),value)!=null)
                throw new IllegalArgumentException("请核对院区、正数分配金额及重复结算行");
            totals.merge(bill,value,BigDecimal::add);
        }
        if ("campus".equals(mode) && allocations.keySet().stream().map(Slice::campus).distinct().count()>1)
            throw new IllegalArgumentException("分院区结算只能选择同一院区");
        BigDecimal allocated = totals.values().stream().reduce(BigDecimal.ZERO,BigDecimal::add);
        boolean rounding = allocated.compareTo(amount)!=0;
        if (rounding && (!Boolean.TRUE.equals(body.get("confirmRounding"))
                || allocated.setScale(2,java.math.RoundingMode.HALF_UP).compareTo(amount)!=0 || amount.signum()<=0))
            throw new IllegalArgumentException("分配合计与发票金额不符，只有明确核对过的分位舍入尾差可登记");
        // 按单号顺序持锁，全部锁定后才读取院区余额快照。
        Map<Long,Map<String,Object>> confirmations = new java.util.HashMap<>();
        totals.forEach((bill,value) -> {
            if (collaborationEnabled) confirmations.put(bill,confirmation(bill,invoiceDate));
            requireSettlementSupplier(bill,supplierId);
            requireNetPayable(jdbcTemplate,bill,value);
        });
        var available = payables(supplierId);
        allocations.forEach((slice,value) -> {
            if (available.stream().noneMatch(row -> ((Number)row.get("settlementId")).longValue()==slice.bill()
                    && slice.campus().equals(row.get("campus")) && value.compareTo((BigDecimal)row.get("remaining"))<=0
                    && (!rounding || value.compareTo((BigDecimal)row.get("remaining"))==0)))
                throw new IllegalArgumentException("院区结算可开票金额不足，请刷新后核对");
        });
        String invoiceNo = documentNumberService.next(DocumentKind.SUPPLIER_INVOICE);
        try {
            jdbcTemplate.update("""
                    INSERT INTO supplier_invoice (
                      invoice_no, supplier_id, invoice_code, invoice_number, invoice_date,
                      amount, tax_amount, settlement_id, status, remark
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, invoiceNo, supplierId, invoiceCode, invoiceNumber, invoiceDate,
                    amount, taxAmount, settlementId, "pending_verification", remark);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            Integer count = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM supplier_invoice
                    WHERE supplier_id=? AND invoice_code=? AND invoice_number=? FOR SHARE
                    """, Integer.class, supplierId, invoiceCode, invoiceNumber);
            if (count != null && count > 0) {
                throw new IllegalArgumentException("该供应商的发票代码和号码已登记，请核对原发票");
            }
            throw duplicate;
        }
        Long invoiceId = jdbcTemplate.queryForObject("SELECT invoice_id FROM supplier_invoice WHERE invoice_no = ?", Long.class, invoiceNo);
        allocations.forEach((slice,value) -> {
            var record = confirmations.get(slice.bill());
            jdbcTemplate.update("""
                INSERT INTO invoice_settlement_allocation(invoice_id,settlement_id,campus_name,amount,
                    supplier_confirmation,confirmation_date,grouping_mode,confirmation_message_id) VALUES(?,?,?,?,?,?,?,?)
                """,invoiceId,slice.bill(),slice.campus(),value,record==null?proof:record.get("message_id"),
                    record==null?confirmation:record.get("confirmed_on"),mode,record==null?null:record.get("message_id"));
        });
        auditLogService.record("supplier_invoice", "create", invoiceId, invoiceNo,
                rounding ? "供应商确认后登记发票，已核对票面尾差 " + amount.subtract(allocated) : "supplier invoice created");
        return Map.of("invoiceNo", invoiceNo, "status", "pending_verification");
    }

    @Transactional
    public Map<String, Object> verify(String invoiceNo) {
        Map<String, Object> invoice = jdbcTemplate.queryForMap("SELECT invoice_id AS invoiceId,amount,invoice_date AS invoiceDate,supplier_id AS supplierId, settlement_id AS settlementId FROM supplier_invoice WHERE invoice_no = ? FOR UPDATE", invoiceNo);
        requireSettlementSupplier(nullableLong(invoice.get("settlementId")), longValue(invoice.get("supplierId"), "supplierId"));
        if (invoice.get("settlementId")==null) {
            var lines = jdbcTemplate.queryForList("SELECT settlement_id,amount,confirmation_message_id FROM invoice_settlement_allocation WHERE invoice_id=? ORDER BY settlement_id FOR UPDATE",invoice.get("invoiceId"));
            BigDecimal sum = BigDecimal.ZERO;
            for (var line : lines) {
                long bill = longValue(line.get("settlement_id"),"settlement_id");
                if (line.get("confirmation_message_id")!=null) {
                    var current = confirmation(bill, Date.valueOf(invoice.get("invoiceDate").toString()));
                    if (!line.get("confirmation_message_id").equals(current.get("message_id")))
                        throw new IllegalArgumentException("供应商确认已变更，请重新核对");
                }
                requireSettlementSupplier(bill,longValue(invoice.get("supplierId"),"supplierId"));
                requireNetPayable(jdbcTemplate,bill,BigDecimal.ZERO);
                sum=sum.add((BigDecimal)line.get("amount"));
            }
            if (lines.isEmpty() || sum.setScale(2,java.math.RoundingMode.HALF_UP).compareTo((BigDecimal)invoice.get("amount"))!=0)
                throw new IllegalArgumentException("发票缺少完整结算关联，请核对历史单据");
        }
        int updated = jdbcTemplate.update("UPDATE supplier_invoice SET status = 'verified', verify_time = CURRENT_TIMESTAMP WHERE invoice_no = ? AND status = 'pending_verification'", invoiceNo);
        if (updated != 1) throw new IllegalArgumentException("invoice is not pending verification");
        Long invoiceId = jdbcTemplate.queryForObject("SELECT invoice_id FROM supplier_invoice WHERE invoice_no = ?", Long.class, invoiceNo);
        auditLogService.record("supplier_invoice", "verify", invoiceId, invoiceNo, "supplier invoice verified");
        return Map.of("invoiceNo", invoiceNo, "status", "verified");
    }

    // Caller holds the original settlement row lock, serializing invoices and credits.
    static void requireNetPayable(JdbcTemplate db, long settlement, BigDecimal additional) {
        BigDecimal gross = db.queryForObject("SELECT total_amount FROM settlement_bill WHERE settlement_id=? FOR UPDATE",
                BigDecimal.class, settlement);
        BigDecimal credits = db.queryForList("""
                SELECT c.amount FROM supplier_return_credit_line c
                JOIN settlement_bill_item i ON i.item_id=c.original_item_id WHERE i.settlement_id=? FOR UPDATE
                """,BigDecimal.class,settlement).stream().reduce(BigDecimal.ZERO,BigDecimal::add);
        BigDecimal financeCredits = db.queryForList("""
                SELECT c.amount FROM finance_credit c
                JOIN settlement_bill_item i ON i.item_id=c.original_item_id
                WHERE i.settlement_id=? AND c.status='approved' FOR UPDATE
                """,BigDecimal.class,settlement).stream().reduce(BigDecimal.ZERO,BigDecimal::add);
        BigDecimal departmentCredits = db.queryForList("""
                SELECT c.amount FROM (SELECT amount,original_item_id FROM department_return_credit_line UNION ALL SELECT amount,original_item_id FROM his_refund UNION ALL SELECT amount,original_item_id FROM low_value_refund_line) c
                JOIN settlement_bill_item i ON i.item_id=c.original_item_id WHERE i.settlement_id=? FOR UPDATE
                """,BigDecimal.class,settlement).stream().reduce(BigDecimal.ZERO,BigDecimal::add);
        BigDecimal invoiced = db.queryForList("""
                SELECT COALESCE(a.amount,i.amount) FROM supplier_invoice i
                LEFT JOIN invoice_settlement_allocation a ON a.invoice_id=i.invoice_id
                 WHERE COALESCE(a.settlement_id,i.settlement_id)=? AND i.status IN ('pending_verification','verified') FOR UPDATE
                """,BigDecimal.class,settlement).stream().reduce(BigDecimal.ZERO,BigDecimal::add);
        if (gross==null || gross.subtract(credits).subtract(departmentCredits).subtract(financeCredits).compareTo(invoiced.add(additional))<0)
            throw new IllegalArgumentException("开票金额超出冲减后应付余额，请先核对发票与红冲金额");
    }

    private void requireSettlementSupplier(Long settlementId, long supplierId) {
        if (settlementId == null) return;
        List<Long> suppliers = jdbcTemplate.queryForList("SELECT supplier_id FROM settlement_bill WHERE settlement_id = ? FOR UPDATE", Long.class, settlementId);
        if (suppliers.size() != 1 || suppliers.get(0) != supplierId) throw new IllegalArgumentException("发票与结算单必须属于同一供应商");
    }

    private static String required(Map<String, Object> body, String key) {
        String value = text(body.get(key));
        if (value == null || value.isBlank()) throw new IllegalArgumentException(key + " is required");
        return value.trim();
    }
    private static String text(Object value) { return value == null ? null : String.valueOf(value).trim(); }
    private static long longValue(Object value, String key) { if (value == null) throw new IllegalArgumentException(key + " is required"); return Long.parseLong(String.valueOf(value)); }
    private static Long nullableLong(Object value) { return value == null || String.valueOf(value).isBlank() ? null : Long.parseLong(String.valueOf(value)); }
    private static BigDecimal decimal(Object value, String key) { BigDecimal number = new BigDecimal(required(Map.of(key, value), key)); if (number.signum() < 0) throw new IllegalArgumentException(key + " cannot be negative"); return number; }
}
