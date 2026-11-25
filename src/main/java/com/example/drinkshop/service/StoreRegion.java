package com.example.drinkshop.service;

import java.util.List;
import java.util.Map;

/**
 * 分店區域：依縣市分成北、中、南、東、離島（總部報表的分店選單用）。
 * 縣市寫「台」或「臺」都可以，一律轉成「臺」。沒填或認不得的縣市歸到「未設定」。
 */
public final class StoreRegion {
    /** 區域順序（選單照這個排）。 */
    public static final List<String> REGIONS = List.of("北部", "中部", "南部", "東部", "離島", "未設定");

    /** 縣市順序：大致由北往南、由西往東。 */
    public static final List<String> CITIES = List.of(
            "基隆市", "臺北市", "新北市", "桃園市", "新竹市", "新竹縣", "宜蘭縣",
            "苗栗縣", "臺中市", "彰化縣", "南投縣", "雲林縣",
            "嘉義市", "嘉義縣", "臺南市", "高雄市", "屏東縣",
            "花蓮縣", "臺東縣",
            "澎湖縣", "金門縣", "連江縣");

    private static final Map<String, String> REGION_OF = Map.ofEntries(
            Map.entry("基隆市", "北部"), Map.entry("臺北市", "北部"), Map.entry("新北市", "北部"),
            Map.entry("桃園市", "北部"), Map.entry("新竹市", "北部"), Map.entry("新竹縣", "北部"),
            Map.entry("宜蘭縣", "北部"),
            Map.entry("苗栗縣", "中部"), Map.entry("臺中市", "中部"), Map.entry("彰化縣", "中部"),
            Map.entry("南投縣", "中部"), Map.entry("雲林縣", "中部"),
            Map.entry("嘉義市", "南部"), Map.entry("嘉義縣", "南部"), Map.entry("臺南市", "南部"),
            Map.entry("高雄市", "南部"), Map.entry("屏東縣", "南部"),
            Map.entry("花蓮縣", "東部"), Map.entry("臺東縣", "東部"),
            Map.entry("澎湖縣", "離島"), Map.entry("金門縣", "離島"), Map.entry("連江縣", "離島"));

    private StoreRegion() { }

    /** 統一寫法：去空白、台→臺；空的回傳 null。 */
    public static String normalizeCity(String city) {
        if (city == null || city.isBlank()) return null;
        return city.trim().replace('台', '臺');
    }

    public static String regionOf(String city) {
        String c = normalizeCity(city);
        return c == null ? "未設定" : REGION_OF.getOrDefault(c, "未設定");
    }

    /** 排序用：區域順序。 */
    public static int regionOrder(String region) {
        int i = REGIONS.indexOf(region);
        return i < 0 ? REGIONS.size() : i;
    }

    /** 排序用：縣市順序；沒填或認不得的排最後。 */
    public static int cityOrder(String city) {
        int i = CITIES.indexOf(normalizeCity(city));
        return i < 0 ? CITIES.size() : i;
    }
}
