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

    // 消耗統計（舊單紙杯快照）用到的 MySQL JSON 函式，只支援 $."鍵" 這種最簡單的路徑
    private static String key(String path) {
        if (path == null) return null;
        String p = path.startsWith("$.") ? path.substring(2) : path;
        return p.startsWith("\"") && p.endsWith("\"") ? p.substring(1, p.length() - 1) : p;
    }
    public static Boolean jsonContainsPath(String json, String mode, String path) {
        if (json == null) return null;
        return json.contains("\"" + key(path) + "\"");
    }
    public static String jsonExtract(String json, String path) {
        if (json == null) return null;
        var m = java.util.regex.Pattern.compile("\"" + java.util.regex.Pattern.quote(key(path)) + "\"\\s*:\\s*(\"[^\"]*\"|[-0-9.]+)").matcher(json);
        return m.find() ? m.group(1) : null;
    }
    public static String jsonUnquote(String value) {
        if (value == null) return null;
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"") ? value.substring(1, value.length() - 1) : value;
    }
}
