package com.example.drinkshop.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 總部報表細項（飲品、冷熱、甜度、加料、客製）。只統計有效的杯：訂單沒取消、品項不是取消或報廢。
 * 杯型 size：M、L、BOTTLE；冷熱冰量 tempIce：HOT、WARM、ROOM、ICE_FREE、NO_ICE、LIGHT、LESS、NORMAL、EXTRA；
 * 甜度 sugar：NONE、S0_5、S1、S3、S5、S7、S10、EXTRA。各分布都照這個順序列出所有選項（沒有就是 0）。
 */
public final class HqDetailDtos {
    private HqDetailDtos() {}

    /** 一個選項有幾杯。 */
    public record Count(String key, long cups) {}

    /** 一杯飲品：杯數、營收、上一期杯數，以及它自己的杯型、冷熱、甜度分布。 */
    public record ProductStat(long productId, String productName, String category, long cups, BigDecimal revenue, long prevCups,
                              List<Count> sizes, List<Count> tempIce, List<Count> sugar, List<Count> options) {}

    /** 一杯飲品用了某個客製選項幾杯（客製分頁展開時用）；share＝佔這杯飲品的百分比。 */
    public record OptionProduct(long productId, String productName, long cups, long productCups) {}

    /**
     * 一個客製選項（041）：cups 用了它的杯數、prevCups 上一期杯數、products 是哪些飲品用的（全部，杯數多的在前）、
     * trend 每小時或每天的杯數（key 和 Details.trend 的 label 一樣）。以 option_id 統計，名稱用目前的名稱。
     */
    public record OptionStat(long optionId, String name, long cups, long prevCups, List<OptionProduct> products, List<Count> trend) {}

    /** 客製統計：optionCups 至少用了一個客製選項的杯數。 */
    public record Options(long optionCups, List<OptionStat> items) {}

    /** 一種加料最常加在哪杯飲品：加了幾份。 */
    public record Pairing(String productName, long portions) {}

    /**
     * 一種加料：portions 加了幾份（杯數 × 每杯份數）、cups 有加它的杯數、revenue 實收（不含首份免費）、
     * freePortions／freeValue 首份免費送出幾份、少收多少（046）、prevPortions 上一期份數、topProducts 最常加在哪幾杯（前 3）。
     */
    public record ToppingStat(long toppingId, String name, long portions, long cups, BigDecimal revenue, long freePortions,
                              BigDecimal freeValue, long prevPortions, List<Pairing> topProducts) {}

    /**
     * 加料統計：toppedCups 有加料的杯數（加料率＝toppedCups ÷ totalCups）、totalPortions 全部加料份數、
     * revenue 加料實收、freePortions／freeValue 首份免費合計、prevPortions 上一期份數。
     */
    public record Toppings(long toppedCups, long totalPortions, BigDecimal revenue, long freePortions, BigDecimal freeValue,
                           long prevPortions, List<ToppingStat> items) {}

    /** 冷熱 × 甜度交叉：這個組合有幾杯（0 杯的不列）。 */
    public record Cross(String tempIce, String sugar, long cups) {}

    /** 趨勢的一格（一天看每小時，多天看每天）：總杯數與冷熱、甜度分布。 */
    public record TrendPoint(String label, long cups, List<Count> tempIce, List<Count> sugar) {}

    /**
     * from～to：統計期間；prevFrom～prevTo：上一期（往前同樣天數），用來比較杯數。
     * trendBy：hour（只看一天時，每小時）或 date（每天）。categories：可以篩選的飲品分類。
     */
    public record Details(String from, String to, String prevFrom, String prevTo, long totalCups, BigDecimal totalRevenue,
                          long prevTotalCups, List<ProductStat> products, List<Count> sizes, List<Count> tempIce, List<Count> sugar,
                          List<Cross> cross, String trendBy, List<TrendPoint> trend, List<String> categories, Toppings toppings,
                          Options options) {}
}
