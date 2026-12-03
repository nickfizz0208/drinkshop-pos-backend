package com.example.drinkshop.config;

import com.example.drinkshop.service.DailyShiftService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * 定時自動關店（069）：每分鐘看一次，店長設的自動關店時間到了還沒關班的分店，由系統關班並讓在班的人打卡下班。
 * pos.auto-close.enabled=false 可以關掉（預設開）。
 */
@Component
@ConditionalOnProperty(name = "pos.auto-close.enabled", havingValue = "true", matchIfMissing = true)
public class AutoStoreClosingJob {
    private static final Logger log = LoggerFactory.getLogger(AutoStoreClosingJob.class);

    private final DailyShiftService shifts;
    private final Clock clock;

    public AutoStoreClosingJob(DailyShiftService shifts, Clock clock) {
        this.shifts = shifts; this.clock = clock;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void run() {
        try {
            int closed = shifts.closeScheduledShifts(LocalDateTime.now(clock));
            if (closed > 0) log.info("【定時自動關店】已關閉 {} 個班次", closed);
        } catch (Exception ex) {
            log.error("【定時自動關店】檢查時發生錯誤: {}", ex.getMessage(), ex);
        }
    }
}
