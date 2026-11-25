package com.example.drinkshop;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** 測試用：H2 沒有 MySQL 的 DATE_FORMAT，schema-h2.sql 用 CREATE ALIAS 掛上這個（只支援報表用到的 %Y %m %d %H %i）。 */
public final class H2Functions {
    private H2Functions() {}

    public static String dateFormat(java.sql.Timestamp value, String mysqlPattern) {
        if (value == null) return null;
        LocalDateTime t = value.toLocalDateTime();
        String javaPattern = mysqlPattern.replace("%Y", "yyyy").replace("%m", "MM").replace("%d", "dd")
            .replace("%H", "HH").replace("%i", "mm");
        return t.format(DateTimeFormatter.ofPattern(javaPattern));
    }
}
