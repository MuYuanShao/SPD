package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.AuditLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BillingConflictReviewService {
    private final JdbcTemplate db;
    private final DepartmentRequisitionAccessService access;
    private final AuditLogService audit;

    public BillingConflictReviewService(JdbcTemplate db,DepartmentRequisitionAccessService access,AuditLogService audit) {
        this.db=db;
        this.access=access;
        this.audit=audit;
    }

    @Transactional
    public void review(long item,long version,String reason) {
        access.requirePermission("settlement-reconciliation:write");
        if(!access.isUnrestricted()) throw new org.springframework.security.access.AccessDeniedException("需全院结算复核权限");
        if(reason==null || reason.isBlank() || reason.length()>300)
            throw new IllegalArgumentException("请填写不超过300字的复核依据");
        var charges=db.queryForList("""
                SELECT h.charge_no FROM settlement_bill_item i JOIN settlement_bill b USING(settlement_id)
                JOIN high_value_charge h ON i.source_biz_type='high_value_charge' AND h.charge_id=i.source_biz_id
                WHERE i.item_id=? AND b.status='pending_confirm' FOR UPDATE
                """,String.class,item);
        if(charges.size()!=1) throw new IllegalArgumentException("仅支持待确认的计费结算明细");
        String no=charges.get(0);
        var counts=db.queryForList("SELECT occurrences FROM billing_conflict_kind WHERE charge_no=? FOR UPDATE",Long.class,no);
        if(counts.stream().mapToLong(Long::longValue).sum()!=version ||
            db.update("UPDATE billing_conflict_kind SET reviewed_count=occurrences WHERE charge_no=? AND reviewed_count<occurrences",no)==0)
            throw new IllegalArgumentException("差异已变更或已复核，请刷新");
        audit.record("settlement_bill_item","review_billing_conflict",item,no,reason.trim());
    }
}
