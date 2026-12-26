package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.JdbcPageQuery;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.QuantityRules;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Financial corrections keep the original physical movement and trace identity unchanged. */
@Service
public class FinanceCreditService {
    private final JdbcTemplate db;
    private final SupplyChainSupport support;
    private final DepartmentRequisitionAccessService access;
    private final OperatorContextProvider operators;

    public FinanceCreditService(JdbcTemplate db, SupplyChainSupport support,
                                DepartmentRequisitionAccessService access, OperatorContextProvider operators) {
        this.db = db;
        this.support = support;
        this.access = access;
        this.operators = operators;
    }

    private long authorize() {
        access.requirePermission("settlement-reconciliation:write");
        if (!access.isUnrestricted()) throw new AccessDeniedException("财务冲销需全院结算权限");
        return operators.current().userId();
    }

    public PageResponse<Map<String,Object>> list(PageRequest page) {
        authorize();
        return JdbcPageQuery.fetch(db, page, """
                SELECT c.id,c.original_item_id AS settlementItemId,b.settlement_no AS settlementNo,
                       p.product_name AS productName,s.supplier_name AS supplierName,i.unit_price AS unitPrice,
                       c.quantity,c.amount,c.reason,c.applicant_id AS applicantId,c.status,c.created_at AS createdAt,
                       COALESCE(a.real_name,a.username) AS applicantName,c.reviewer_id AS reviewerId,
                       COALESCE(r.real_name,r.username) AS reviewerName,c.review_reason AS reviewReason,
                       c.reviewed_at AS reviewedAt,n.settlement_no AS creditNo
                """, """
                 FROM finance_credit c JOIN settlement_bill_item i ON i.item_id=c.original_item_id
                 JOIN settlement_bill b ON b.settlement_id=i.settlement_id
                 LEFT JOIN product p ON p.product_id=i.product_id
                 LEFT JOIN supplier s ON s.supplier_id=b.supplier_id
                 LEFT JOIN sys_user a ON a.user_id=c.applicant_id
                 LEFT JOIN sys_user r ON r.user_id=c.reviewer_id
                 LEFT JOIN settlement_bill n ON n.settlement_id=c.credit_bill_id
                """, " ORDER BY (c.status='pending') DESC,c.id DESC", List.of());
    }

    private static String reason(String text) {
        if (text == null || text.isBlank() || text.strip().length() > 300)
            throw new IllegalArgumentException("请填写不超过300字的原因");
        return text.strip();
    }

    @Transactional
    public void apply(long item, BigDecimal quantity, String text) {
        long actor = authorize();
        quantity = QuantityRules.positive(quantity, "冲销数量");
        String note = reason(text);
        BigDecimal amount = quote(item, quantity);
        if (!db.queryForList("SELECT id FROM finance_credit WHERE pending_item=? FOR UPDATE", item).isEmpty())
            throw new IllegalArgumentException("该明细已有待审批冲销申请");
        db.update("""
                INSERT INTO finance_credit(original_item_id,quantity,amount,reason,applicant_id)
                VALUES (?,?,?,?,?)
                """, item, quantity, amount, note, actor);
        support.writeAudit("finance_credit","apply",lastId(),String.valueOf(item),"申请冲销原行 " + item + " 金额 " + amount);
    }

    @Transactional
    public void review(long id, Boolean approve, String text) {
        long actor = authorize();
        if (approve == null) throw new IllegalArgumentException("请选择审批结果");
        String note = reason(text);
        var requests = db.queryForList("SELECT * FROM finance_credit WHERE id=? AND status='pending' FOR UPDATE", id);
        if (requests.isEmpty()) throw new IllegalArgumentException("申请不存在或已审批");
        var request = requests.get(0);
        if (actor == ((Number) request.get("applicant_id")).longValue())
            throw new AccessDeniedException("申请人不能审批本人冲销申请");
        long item = ((Number) request.get("original_item_id")).longValue();
        Long bill = null;
        String no = String.valueOf(item);
        if (approve) {
            String period = openPeriod();
            BigDecimal quantity = (BigDecimal) request.get("quantity");
            BigDecimal amount = quote(item, quantity);
            if (amount.compareTo((BigDecimal) request.get("amount")) != 0)
                throw new IllegalArgumentException("可冲金额已变化，请驳回后重新申请");
            no = support.nextNo(DocumentKind.SETTLEMENT_BILL);
            db.update("""
                    INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status,confirm_time)
                    SELECT ?,b.supplier_id,?,b.settlement_mode,?,'confirmed',NOW()
                      FROM settlement_bill_item i JOIN settlement_bill b USING(settlement_id) WHERE i.item_id=?
                    """, no, period, amount.negate(), item);
            bill = lastId();
            db.update("""
                    INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,
                        quantity,unit_price,amount,goods_type,settlement_campus,attribution_basis)
                    SELECT ?,'finance_credit',?,product_id,batch_id,?,unit_price,?,goods_type,settlement_campus,attribution_basis
                      FROM settlement_bill_item WHERE item_id=?
                    """, bill, id, quantity.negate(), amount.negate(), item);
        }
        db.update("""
                UPDATE finance_credit SET status=?,reviewer_id=?,review_reason=?,reviewed_at=NOW(6),credit_bill_id=?
                 WHERE id=?
                """, approve ? "approved" : "rejected", actor, note, bill, id);
        support.writeAudit("finance_credit",approve ? "approve" : "reject",id,no,"冲销原行 " + item + " 审批人 " + actor);
    }

    private long lastId() {
        return db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private String openPeriod() {
        String period = db.queryForObject("SELECT DATE_FORMAT(CURRENT_DATE,'%Y-%m')", String.class);
        db.update("INSERT INTO spd_finance_period(period_code) VALUES (?) ON DUPLICATE KEY UPDATE period_code=period_code", period);
        if (!"open".equals(db.queryForObject("SELECT status FROM spd_finance_period WHERE period_code=? FOR UPDATE",String.class,period))
                || !db.queryForList("SELECT period_code FROM finance_open_period WHERE period_code=? AND is_open=0 FOR SHARE",period).isEmpty())
            throw new IllegalArgumentException("本期已关闭，不能冲销");
        return period;
    }

    private BigDecimal quote(long item, BigDecimal quantity) {
        var rows = db.queryForList("""
                SELECT i.settlement_id,i.quantity,i.unit_price,i.amount FROM settlement_bill_item i
                  JOIN settlement_bill b ON b.settlement_id=i.settlement_id
                 WHERE i.item_id=? AND b.status='confirmed' AND b.total_amount>0 AND i.quantity>0 AND i.amount>0 FOR UPDATE
                """, item);
        if (rows.isEmpty()) throw new IllegalArgumentException("仅可冲销已确认的正向结算明细");
        var original = rows.get(0);
        long bill = ((Number) original.get("settlement_id")).longValue();
        // Payments always reference an invoice. Include legacy direct links and every allocated bill.
        if (!db.queryForList("""
                SELECT invoice_id FROM supplier_invoice WHERE settlement_id=? LIMIT 1 FOR UPDATE
                """, bill).isEmpty() || !db.queryForList("""
                SELECT invoice_id FROM invoice_settlement_allocation WHERE settlement_id=? LIMIT 1 FOR UPDATE
                """, bill).isEmpty())
            throw new IllegalArgumentException("已关联发票或付款，不能独立冲销");
        if (!db.queryForList("SELECT charge_id FROM his_refund WHERE original_item_id=? FOR UPDATE", item).isEmpty())
            throw new IllegalArgumentException("已退费，不能再次冲销");
        var used = usedCredits(db,item);
        var amount = StockReturnService.creditAmount(quantity,(BigDecimal) original.get("unit_price"),original,used);
        if (amount.signum() <= 0) throw new IllegalArgumentException("本次可冲金额必须为正");
        InvoiceService.requireNetPayable(db,bill,amount);
        return amount;
    }

    // Caller locks the original line. Current reads see concurrent commits even at REPEATABLE READ.
    static Map<String,Object> usedCredits(JdbcTemplate db, Object item) {
        BigDecimal qty = BigDecimal.ZERO, amt = BigDecimal.ZERO;
        for (String query : List.of(
                "SELECT quantity,amount FROM finance_credit WHERE original_item_id=? AND status='approved' FOR UPDATE",
                "SELECT quantity,amount FROM supplier_return_credit_line WHERE original_item_id=? FOR UPDATE",
                "SELECT quantity,amount FROM department_return_credit_line WHERE original_item_id=? FOR UPDATE",
                "SELECT quantity-paid_quantity AS quantity,amount FROM low_value_refund_line WHERE original_item_id=? FOR UPDATE")) {
            for (var line : db.queryForList(query,item)) {
                qty = qty.add((BigDecimal) line.get("quantity"));
                amt = amt.add((BigDecimal) line.get("amount"));
            }
        }
        return Map.of("qty",qty,"amt",amt);
    }
}
