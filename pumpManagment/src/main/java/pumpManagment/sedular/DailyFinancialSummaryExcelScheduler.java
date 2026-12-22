package pumpManagment.sedular;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import pumpManagment.service.DailyFinancialSummaryExcelService;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Automatically generates/updates C:\Program Files\pumpdetails-eni\Daily_Financial_Summary.xlsx
 * every night at 10:00 PM IST, and safely recovers any missed dates on application startup.
 */
@Component
public class DailyFinancialSummaryExcelScheduler {

    private static final Logger log = LoggerFactory.getLogger(DailyFinancialSummaryExcelScheduler.class);
    private static final ZoneId IST_ZONE = ZoneId.of("Asia/Kolkata");

    @Autowired
    private DailyFinancialSummaryExcelService excelService;

    /**
     * Scheduled daily at 10:00 PM (22:00) IST.
     */
    @Scheduled(cron = "0 0 22 * * *", zone = "Asia/Kolkata")
    public void runNightlyExcelExport() {
        String todayIso = LocalDate.now(IST_ZONE).format(DateTimeFormatter.ISO_LOCAL_DATE);
        log.info("Starting scheduled 10:00 PM Daily Financial Summary Excel export for {}", todayIso);
        excelService.generateOrUpdateForDate(todayIso);
    }

    /**
     * Safely recovers missed dates if the computer/application was stopped at 10:00 PM.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        Thread recoveryThread = new Thread(() -> {
            try {
                // Brief delay so database pool & routing fully initialize
                Thread.sleep(5000);
                int count = excelService.recoverMissedDates();
                if (count > 0) {
                    log.info("Startup recovery updated {} missed date(s) in Daily_Financial_Summary.xlsx", count);
                }
            } catch (Exception ex) {
                log.error("Startup recovery for Daily Financial Summary Excel failed: {}", ex.getMessage(), ex);
            }
        }, "daily-summary-excel-recovery");
        recoveryThread.setDaemon(true);
        recoveryThread.start();
    }
}
