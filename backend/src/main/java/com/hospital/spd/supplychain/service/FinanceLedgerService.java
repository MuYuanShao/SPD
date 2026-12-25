package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.AuditLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.util.*;

/** 院内业务台账。只登记财务系统的付款结果，不发起资金交易。 */
@Service
public class FinanceLedgerService {
    public record Command(String period,String strategy,String invoiceNo,BigDecimal amount,String reference,String reason) {}
    private final JdbcTemplate db;
    private final DepartmentRequisitionAccessService access;
    private final OperatorContextProvider actors;
    private final AuditLogService audit;
    public FinanceLedgerService(JdbcTemplate db, DepartmentRequisitionAccessService access, OperatorContextProvider actors, AuditLogService audit) {
        this.db=db;
        this.access=access;
        this.actors=actors;
        this.audit=audit;
    }

    private long authorize(String period,boolean write) {
        access.requirePermission(write?"invoice-management:write":"invoice-management");
        Long actor=actors.current().userId();
        if (actor==null || !access.isUnrestricted()) throw new AccessDeniedException("财务台账需全院数据权限");
        require(period!=null && period.matches("[1-9][0-9]{3}-(0[1-9]|1[0-2])"),"请选择有效月份");
        return actor;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> detail(String period) {
        return read(period,authorize(period,false));
    }

    private Map<String,Object> read(String period,long actor) {
        var state=new LinkedHashMap<String,Object>();
        state.put("period",period);
        state.put("status","open");
        state.put("strategy","invoice");
        db.queryForList("SELECT status,strategy,requester_id AS requesterId,reason FROM spd_finance_period WHERE period_code=?",period)
                .forEach(state::putAll);
        boolean review="pending_reopen".equals(state.get("status")) && ((Number)state.get("requesterId")).longValue()!=actor;
        if (review) {
            try { access.requirePermission("settlement-reconciliation:write"); }
            catch (AccessDeniedException denied) { review=false; }
        }
        state.put("canReview",review);
        state.put("invoices",db.queryForList("""
                SELECT i.invoice_no AS invoiceNo,s.supplier_name AS supplierName,i.amount,
                       DATE_FORMAT(i.payment_due_date,'%Y-%m-%d') AS dueDate,
                       COALESCE((SELECT SUM(r.amount) FROM spd_payment_record r WHERE r.invoice_id=i.invoice_id),0) paid
                  FROM supplier_invoice i JOIN supplier s ON s.supplier_id=i.supplier_id
                 WHERE i.status='verified' AND DATE_FORMAT(i.invoice_date,'%Y-%m')=? ORDER BY i.invoice_id DESC
                """,period));
        state.put("dueInvoices",db.queryForList("""
                SELECT i.invoice_no AS invoiceNo,s.supplier_name AS supplierName,
                       DATE_FORMAT(i.payment_due_date,'%Y-%m-%d') AS dueDate,
                       DATE_FORMAT(i.invoice_date,'%Y-%m') AS period,
                       i.amount-COALESCE((SELECT SUM(p.amount) FROM spd_payment_record p WHERE p.invoice_id=i.invoice_id),0) AS unpaid
                  FROM supplier_invoice i JOIN supplier s ON s.supplier_id=i.supplier_id
                 WHERE i.status='verified' AND i.payment_due_date<=CURRENT_DATE
                HAVING unpaid>0 ORDER BY i.payment_due_date,i.invoice_id
                """));
        state.put("entries",db.queryForList("""
                SELECT kind,source_no AS sourceNo,amount,created_at AS createTime FROM spd_finance_entry
                 WHERE period_code=? ORDER BY entry_id DESC
                """,period));
        state.put("payments",db.queryForList("""
                SELECT i.invoice_no AS invoiceNo,r.voucher_no AS `reference`,r.amount,r.created_at AS createTime
                  FROM spd_payment_record r JOIN supplier_invoice i ON i.invoice_id=r.invoice_id
                 WHERE r.period_code=? ORDER BY payment_id DESC
                """,period));
        return state;
    }

    @Transactional
    public Map<String,Object> execute(String action,Command cmd) {
        String period=cmd.period();
        long actor=authorize(period,true);
        db.update("INSERT INTO spd_finance_period(period_code) VALUES (?) ON DUPLICATE KEY UPDATE period_code=period_code",period);
        var row=db.queryForMap("SELECT * FROM spd_finance_period WHERE period_code=? FOR UPDATE",period);
        String status=row.get("status").toString();
        require(!"finance_closed".equals(status),"财务已关账，不允许重开或修改");
        if (!"finance-close".equals(action)) {
            require(db.queryForList("SELECT period_code FROM finance_open_period WHERE period_code=? AND is_open=0 FOR SHARE",period).isEmpty(),
                    "财务期间已关闭");
        }
        String note=period;
        switch (action) {
            case "due-date" -> {
                requireOpen(status);
                String date=cmd.reference();
                if(date!=null && !date.isBlank()) {
                    try {
                        require(java.time.LocalDate.parse(date).getYear()>=1000 && date.length()==10,"到期日无效");
                    } catch(java.time.DateTimeException ex) { throw new IllegalArgumentException("到期日无效"); }
                } else date=null;
                require(db.update("""
                        UPDATE supplier_invoice SET payment_due_date=?
                         WHERE invoice_no=? AND status='verified' AND DATE_FORMAT(invoice_date,'%Y-%m')=?
                           AND amount>(SELECT COALESCE(SUM(amount),0) FROM spd_payment_record WHERE invoice_id=supplier_invoice.invoice_id)
                        """,date,cmd.invoiceNo(),period)==1,"请选本期已核验且未付清的发票");
                note=cmd.invoiceNo()+" 到期日 "+(date==null?"清除":date);
            }
            case "configure" -> {
                requireOpen(status);
                require(cmd.strategy()!=null && List.of("consumption","estimate","invoice").contains(cmd.strategy()),"记账策略无效");
                require(db.queryForList("SELECT entry_id FROM spd_finance_entry WHERE period_code=? LIMIT 1",period).isEmpty(),"本期已有记账记录，不能变更策略");
                db.update("UPDATE spd_finance_period SET strategy=? WHERE period_code=?",cmd.strategy(),period);
                note=cmd.strategy();
            }
            case "post" -> {
                requireOpen(status);
                post(period,row.get("strategy").toString(),actor);
            }
            case "pay" -> {
                requireOpen(status);
                if (!register(cmd,actor)) return read(period,actor);
                note=cmd.invoiceNo()+" "+cmd.reference()+" "+cmd.amount();
            }
            case "close" -> {
                requireOpen(status);
                transition(period,"closed",null,null);
            }
            case "finance-close" -> {
                access.requirePermission("settlement-reconciliation:write");
                require("closed".equals(status),"财务关账前请先完成业务关账");
                transition(period,"finance_closed",null,null);
            }
            case "request-reopen" -> {
                require("closed".equals(status),"仅业务已关账的期间可申请反关账");
                requireReversible(period);
                note=reason(cmd.reason());
                transition(period,"pending_reopen",actor,note);
            }
            case "approve-reopen","reject-reopen" -> {
                access.requirePermission("settlement-reconciliation:write");
                require("pending_reopen".equals(status),"当前无待审反关账申请");
                if (((Number)row.get("requester_id")).longValue()==actor) throw new AccessDeniedException("不得审批本人申请");
                boolean approved="approve-reopen".equals(action);
                if (approved) requireReversible(period);
                else note=reason(cmd.reason());
                transition(period,approved?"open":"closed",null,approved?null:note);
            }
            default -> throw new IllegalArgumentException("不支持的财务操作");
        }
        audit.record("spd_finance_period",action,null,period,note);
        return read(period,actor);
    }

    private void transition(String period,String status,Long requester,String reason) {
        db.update("UPDATE spd_finance_period SET status=?,requester_id=?,reason=? WHERE period_code=?",status,requester,reason,period);
    }

    private void requireReversible(String period) {
        require(db.queryForList("SELECT entry_id FROM spd_finance_entry WHERE period_code=? AND kind IN ('invoice','consumption') LIMIT 1",period).isEmpty(),
                "已正式记账，不允许反关账");
        require(db.queryForList("SELECT payment_id FROM spd_payment_record WHERE period_code=? LIMIT 1",period).isEmpty(),
                "已付款，不允许反关账");
    }

    private boolean register(Command cmd,long actor) {
        require(cmd.reference()!=null && !cmd.reference().isBlank() && cmd.reference().trim().length()<=80,"请填写有效付款凭证号");
        require(cmd.amount()!=null && cmd.amount().signum()>0 && cmd.amount().stripTrailingZeros().scale()<=2,"登记金额应为正数且最多两位小数");
        var invoices=db.queryForList("""
                SELECT invoice_id,amount FROM supplier_invoice WHERE invoice_no=? AND status='verified'
                   AND DATE_FORMAT(invoice_date,'%Y-%m')=? FOR UPDATE
                """,cmd.invoiceNo(),cmd.period());
        require(invoices.size()==1,"只能登记本期开票且已核验的发票");
        var invoice=invoices.get(0);
        String reference=cmd.reference().trim();
        var prior=db.queryForList("SELECT invoice_id,amount FROM spd_payment_record WHERE voucher_no=? FOR UPDATE",reference);
        if (!prior.isEmpty()) {
            require(invoice.get("invoice_id").equals(prior.get(0).get("invoice_id"))
                    && cmd.amount().compareTo((BigDecimal)prior.get(0).get("amount"))==0,"付款凭证已用于其他登记");
            return false;
        }
        var paid=db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM spd_payment_record WHERE invoice_id=? FOR UPDATE",BigDecimal.class,invoice.get("invoice_id"));
        require(paid.add(cmd.amount()).compareTo((BigDecimal)invoice.get("amount"))<=0,"累计付款超出发票金额");
        db.update("INSERT INTO spd_payment_record(period_code,invoice_id,voucher_no,amount,operator_id) VALUES(?,?,?,?,?)",
                cmd.period(),invoice.get("invoice_id"),reference,cmd.amount(),actor);
        return true;
    }

    private void post(String period,String strategy,long actor) {
        if (!"invoice".equals(strategy)) {
            String filter="consumption".equals(strategy)
                    ? " AND b.settlement_mode IN ('actual_sale','department_consumption','department_receipt')"
                    : " AND b.status='confirmed'";
            db.update("""
                    INSERT INTO spd_finance_entry(period_code,kind,settlement_id,source_no,amount,operator_id)
                    SELECT b.settlement_period,?,b.settlement_id,b.settlement_no,b.total_amount,?
                      FROM settlement_bill b
                     WHERE b.settlement_period=? AND b.status IN ('pending_confirm','confirmed')
                       AND b.total_amount<>0
                    """+filter+" ON DUPLICATE KEY UPDATE entry_id=entry_id",strategy,actor,period);
        }
        // 以原结算期间归集跨月开票，按票、单分摊。一次核销和正式记账属于同一事务。
        var verified=db.queryForList("""
                SELECT b.settlement_id,i.invoice_no,SUM(COALESCE(a.amount,i.amount)) AS amount
                  FROM supplier_invoice i LEFT JOIN invoice_settlement_allocation a ON a.invoice_id=i.invoice_id
                  JOIN settlement_bill b ON b.settlement_id=COALESCE(a.settlement_id,i.settlement_id)
                   AND b.supplier_id=i.supplier_id
                 WHERE b.settlement_period=? AND i.status='verified'
                 GROUP BY b.settlement_id,i.invoice_no ORDER BY b.settlement_id,i.invoice_no
                """,period);
        for (var invoice : verified) {
            Object bill=invoice.get("settlement_id");
            var sources=db.queryForList("SELECT kind FROM spd_finance_entry WHERE settlement_id=? AND kind IN ('estimate','consumption')",String.class,bill);
            if (sources.contains("consumption")) continue;
            BigDecimal amount=(BigDecimal)invoice.get("amount");
            if (sources.contains("estimate")) addEntry(period,invoice,"offset",amount.negate(),actor);
            addEntry(period,invoice,"invoice",amount,actor);
        }
    }

    private void addEntry(String period,Map<String,Object> invoice,String kind,BigDecimal amount,long actor) {
        db.update("""
                INSERT INTO spd_finance_entry(period_code,kind,settlement_id,source_no,amount,operator_id)
                VALUES (?,?,?,?,?,?) ON DUPLICATE KEY UPDATE entry_id=entry_id
                """,period,kind,invoice.get("settlement_id"),invoice.get("invoice_no"),amount,actor);
    }

    private static void requireOpen(String status) { require("open".equals(status),"本期未开放"); }
    private static String reason(String text) {
        require(text!=null && !text.isBlank() && text.trim().length()<=500,"请填写原因，最多500字");
        return text.trim();
    }
    private static void require(boolean ok,String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
