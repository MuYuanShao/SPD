package com.hospital.spd.supplychain.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BillingReceiptConflictService {
    private final JdbcTemplate jdbc;

    public BillingReceiptConflictService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordLow(long chargeId, java.util.Set<String> kinds) {
        for (String kind : new java.util.TreeSet<>(kinds)) jdbc.update("""
                INSERT INTO low_value_billing_conflict(charge_detail_id,kind) VALUES (?,?)
                ON DUPLICATE KEY UPDATE occurrences=occurrences+1,last_seen=NOW(6)
                """,chargeId,kind);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String chargeNo,java.util.Set<String> kinds) {
        jdbc.update("""
                INSERT INTO billing_receipt_conflict(charge_no) VALUES (?)
                ON DUPLICATE KEY UPDATE occurrences=occurrences+1,last_seen=NOW()
                """,chargeNo);
        for(String kind:kinds) jdbc.update("""
                INSERT INTO billing_conflict_kind(charge_no,kind) VALUES (?,?)
                ON DUPLICATE KEY UPDATE occurrences=occurrences+1
                """,chargeNo,kind);
    }
}
