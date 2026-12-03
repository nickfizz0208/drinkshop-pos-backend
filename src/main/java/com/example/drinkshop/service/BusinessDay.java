package com.example.drinkshop.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Time;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * 營業日（069）：店長設定的結算時間就是一天的分界。
 * - 沒設定：照日曆日期（台北時間）。
 * - 設 08:00 這種中午以前的時間：還沒到 8 點都算前一天；每天 08:00 結算前一天。
 * - 設 22:00 這種中午以後的時間：22:00 以前算今天；每天 22:00 結算今天，之後算明天。
 * 訂單、開關班、打卡、售完、報廢、備料、取料的「今天」都照這個算。
 */
@Component
public class BusinessDay {
    static final LocalTime NOON = LocalTime.NOON;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public BusinessDay(JdbcTemplate jdbc, Clock clock) { this.jdbc = jdbc; this.clock = clock; }

    /** 這間店現在的營業日。 */
    public LocalDate today(long storeId) { return dateOf(LocalDateTime.now(clock), cutoff(storeId)); }

    /** 這間店的結算時間；沒設定是 null。 */
    public LocalTime cutoff(long storeId) {
        List<Time> rows = jdbc.queryForList("SELECT auto_close_time FROM store WHERE store_id = ?", Time.class, storeId);
        return rows.isEmpty() || rows.get(0) == null ? null : rows.get(0).toLocalTime();
    }

    /** 某個時間點屬於哪一個營業日。 */
    public static LocalDate dateOf(LocalDateTime at, LocalTime cutoff) {
        if (cutoff == null) return at.toLocalDate();
        if (cutoff.isBefore(NOON)) return at.toLocalTime().isBefore(cutoff) ? at.toLocalDate().minusDays(1) : at.toLocalDate();
        return at.toLocalTime().isBefore(cutoff) ? at.toLocalDate() : at.toLocalDate().plusDays(1);
    }

    /** 這個營業日的結算時間點。 */
    public static LocalDateTime settleAt(LocalDate businessDate, LocalTime cutoff) {
        return (cutoff.isBefore(NOON) ? businessDate.plusDays(1) : businessDate).atTime(cutoff);
    }
}
