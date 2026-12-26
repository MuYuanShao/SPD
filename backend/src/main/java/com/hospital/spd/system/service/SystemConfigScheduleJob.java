package com.hospital.spd.system.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class SystemConfigScheduleJob {
    private final JdbcTemplate db;
    private final SystemConfigReviewService reviews;

    public SystemConfigScheduleJob(JdbcTemplate db,SystemConfigReviewService reviews) {
        this.db=db;
        this.reviews=reviews;
    }

    @Scheduled(fixedDelay=15000)
    public void runDue() {
        var due=db.queryForList("""
                SELECT review_id FROM system_config_review WHERE state='scheduled' AND scheduled_at<=NOW()
                 ORDER BY scheduled_at,review_id LIMIT 100
                """,Long.class);
        for(long id:due) {
            try {reviews.activate(id,false);}
            catch(IllegalArgumentException ex) {reviews.activate(id,true);}
        }
    }
}
