package com.hospital.spd.system.service;

import com.hospital.spd.supplychain.service.DailyInventorySummaryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/** Generates the preceding business day's inventory summary at midnight and catches up missed days. */
@Component
public class DailyInventorySummaryJob {
    private static final Logger log = LoggerFactory.getLogger(DailyInventorySummaryJob.class);
    private final DailyInventorySummaryService summaryService;

    public DailyInventorySummaryJob(DailyInventorySummaryService summaryService) {
        this.summaryService = summaryService;
    }

    @org.springframework.beans.factory.annotation.Autowired private JobWatch watch;

    @Scheduled(cron = "${spd.jobs.inventory-summary.cron:0 0 0 * * *}", zone = "${spd.jobs.zone:Asia/Shanghai}")
    public void runAtMidnight() {
        var date=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        watch.run("summary",date,()->execute(date));
    }

    public void execute(java.time.LocalDate date) {
        summaryService.generateThrough(date.minusDays(1));
    }

    @EventListener(ApplicationReadyEvent.class)
    public void initialiseLatestSnapshot() {
        generateMissingDays("startup");
    }

    private void generateMissingDays(String trigger) {
        LocalDate target = LocalDate.now().minusDays(1);
        int generated = summaryService.generateThrough(target);
        log.info("Inventory daily summary {} completed through {}; processed {} day(s)", trigger, target, generated);
    }
}
