package com.example.drinkshop.service;

import com.example.drinkshop.dto.HqDetailDtos.*;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 總部報表細項：飲品（杯數、營收、和上一期比較、每杯的杯型／冷熱／甜度分布）、冷熱甜度的分布、交叉、趨勢，
 * 加料（份數、實收、加料率、最常搭配的飲品、首份免費），以及客製選項（杯數、是哪些飲品用的、趨勢；例如換茶底）。
 * 只讀訂單資料，不需要新的資料表。只算有效的杯：訂單沒取消、品項不是取消或報廢。
 */
@Service
public class HqDetailService {
    /** 一次最多查幾天。 */
    static final int MAX_DAYS = 92;
    static final List<String> SIZES = List.of("M", "L", "BOTTLE");
    static final List<String> TEMP_ICE = List.of("HOT", "WARM", "ROOM", "ICE_FREE", "NO_ICE", "LIGHT", "LESS", "NORMAL", "EXTRA");
    static final List<String> SUGARS = List.of("NONE", "S0_5", "S1", "S3", "S5", "S7", "S10", "EXTRA");
    static final List<String> SOURCES = List.of("DINE_IN", "TAKE_OUT", "PHONE_DELIVERY", "UBER_EATS");

    private final PosRepository repo;
    private final Clock clock;
    public HqDetailService(PosRepository repo, Clock clock) { this.repo = repo; this.clock = clock; }

    /**
     * from、to 不給＝今天。category、source、size 不給＝全部。
     */
    @Transactional(readOnly = true)
    /** storeIds（052）：null 或空的＝全部分店合計；有給就只算這些分店（區域、縣市篩選）。 */
    public Details details(LocalDate from, LocalDate to, String category, String source, String size, List<Long> storeIds) {
        LocalDate end = to != null ? to : (from != null ? from : LocalDate.now(clock));
        LocalDate start = from != null ? from : end;
        if (start.isAfter(end)) throw ApiException.bad("開始日期不能晚於結束日期");
        long days = ChronoUnit.DAYS.between(start, end) + 1;
        if (days > MAX_DAYS) throw ApiException.bad("一次最多查詢 " + MAX_DAYS + " 天");
        if (source != null && !source.isBlank() && !SOURCES.contains(source)) throw ApiException.bad("沒有這種訂單來源：" + source);
        if (size != null && !size.isBlank() && !SIZES.contains(size)) throw ApiException.bad("沒有這種杯型：" + size);
        LocalDate prevEnd = start.minusDays(1), prevStart = prevEnd.minusDays(days - 1);

        // 篩選條件（三段查詢共用）
        StringBuilder filter = new StringBuilder(" AND o.status <> 'CANCELLED' AND i.status NOT IN ('CANCELLED','WASTED')");
        List<Object> filterArgs = new ArrayList<>();
        if (category != null && !category.isBlank()) { filter.append(" AND p.category = ?"); filterArgs.add(category.trim()); }
        if (source != null && !source.isBlank()) { filter.append(" AND o.source = ?"); filterArgs.add(source); }
        if (size != null && !size.isBlank()) { filter.append(" AND i.size = ?"); filterArgs.add(size); }
        if (storeIds != null && !storeIds.isEmpty()) {
            filter.append(" AND o.store_id IN (").append(String.join(",", Collections.nCopies(storeIds.size(), "?"))).append(")");
            filterArgs.addAll(storeIds);
        }
        String from_ = " FROM pos_order o JOIN order_item i ON i.order_id = o.order_id LEFT JOIN product p ON p.product_id = i.product_id"
            + " WHERE o.business_date BETWEEN ? AND ?" + filter
            // 非飲料商品（073，購物袋等）不算杯數、不進飲品分析
            + " AND COALESCE(p.kind, 'DRINK') = 'DRINK'";

        // 1. 飲品 × 杯型 × 冷熱 × 甜度
        Map<Long, Acc> products = new LinkedHashMap<>();
        Map<String, Long> sizeTotals = new HashMap<>(), tempTotals = new HashMap<>(), sugarTotals = new HashMap<>(), cross = new HashMap<>();
        long totalCups = 0; BigDecimal totalRevenue = BigDecimal.ZERO;
        for (var r : repo.rows("SELECT i.product_id, MAX(COALESCE(p.name, i.product_name)) AS name, MAX(p.category) AS category,"
                + " i.size, i.temp_ice, i.sugar, SUM(i.qty) AS cups, SUM(i.qty * i.unit_price) AS revenue" + from_
                + " GROUP BY i.product_id, i.size, i.temp_ice, i.sugar", args(start, end, filterArgs))) {
            long id = PosRepository.number(r, "product_id"), cups = PosRepository.number(r, "cups");
            BigDecimal revenue = new BigDecimal(r.get("revenue").toString());
            String s = str(r, "size"), t = str(r, "temp_ice"), g = str(r, "sugar");
            Acc a = products.computeIfAbsent(id, k -> new Acc((String) r.get("name"), (String) r.get("category")));
            a.cups += cups; a.revenue = a.revenue.add(revenue);
            a.sizes.merge(s, cups, Long::sum); a.temp.merge(t, cups, Long::sum); a.sugar.merge(g, cups, Long::sum);
            sizeTotals.merge(s, cups, Long::sum); tempTotals.merge(t, cups, Long::sum); sugarTotals.merge(g, cups, Long::sum);
            cross.merge(t + "|" + g, cups, Long::sum);
            totalCups += cups; totalRevenue = totalRevenue.add(revenue);
        }

        // 2. 上一期每杯飲品的杯數
        Map<Long, Long> prev = new HashMap<>();
        long prevTotal = 0;
        for (var r : repo.rows("SELECT i.product_id, SUM(i.qty) AS cups" + from_ + " GROUP BY i.product_id", args(prevStart, prevEnd, filterArgs))) {
            long cups = PosRepository.number(r, "cups");
            prev.put(PosRepository.number(r, "product_id"), cups); prevTotal += cups;
        }

        // 3. 趨勢：一天看每小時，多天看每天
        boolean byHour = days == 1;
        String bucket = byHour ? "HOUR(o.created_at)" : "o.business_date";
        Map<String, TrendAcc> trend = new TreeMap<>();
        // 多天：每一天都列（沒賣也是 0）；一天：只列有賣的小時
        if (!byHour) for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) trend.put(d.toString(), new TrendAcc());
        for (var r : repo.rows("SELECT " + bucket + " AS bucket, i.temp_ice, i.sugar, SUM(i.qty) AS cups" + from_
                + " GROUP BY " + bucket + ", i.temp_ice, i.sugar", args(start, end, filterArgs))) {
            String label = byHour ? String.format("%02d:00", ((Number) r.get("bucket")).intValue()) : String.valueOf(r.get("bucket"));
            long cups = PosRepository.number(r, "cups");
            TrendAcc ta = trend.computeIfAbsent(label, k -> new TrendAcc());
            ta.cups += cups; ta.temp.merge(str(r, "temp_ice"), cups, Long::sum); ta.sugar.merge(str(r, "sugar"), cups, Long::sum);
        }

        // 客製（041）：以 option_id 統計，名稱用目前的名稱（沒有了才用訂單當時的名稱）
        String optionFrom = from_.replace(" WHERE ", " JOIN order_item_option oio ON oio.item_id = i.item_id"
            + " LEFT JOIN custom_option co ON co.option_id = oio.option_id WHERE ");
        Map<Long, OptAcc> opts = new LinkedHashMap<>();
        Map<Long, Map<String, Long>> productOptions = new HashMap<>();
        for (var r : repo.rows("SELECT oio.option_id, MAX(COALESCE(co.name, oio.option_name)) AS name, i.product_id, SUM(i.qty) AS cups"
                + optionFrom + " GROUP BY oio.option_id, i.product_id", args(start, end, filterArgs))) {
            long optionId = PosRepository.number(r, "option_id"), productId = PosRepository.number(r, "product_id");
            long cups = PosRepository.number(r, "cups");
            String name = (String) r.get("name");
            OptAcc o = opts.computeIfAbsent(optionId, k -> new OptAcc(name));
            o.cups += cups; o.byProduct.merge(productId, cups, Long::sum);
            productOptions.computeIfAbsent(productId, k -> new LinkedHashMap<>()).merge(name, cups, Long::sum);
        }
        Map<Long, Long> prevOpts = new HashMap<>();
        for (var r : repo.rows("SELECT oio.option_id, SUM(i.qty) AS cups" + optionFrom + " GROUP BY oio.option_id", args(prevStart, prevEnd, filterArgs))) {
            prevOpts.put(PosRepository.number(r, "option_id"), PosRepository.number(r, "cups"));
        }
        for (var r : repo.rows("SELECT " + bucket + " AS bucket, oio.option_id, SUM(i.qty) AS cups" + optionFrom
                + " GROUP BY " + bucket + ", oio.option_id", args(start, end, filterArgs))) {
            String label = byHour ? String.format("%02d:00", ((Number) r.get("bucket")).intValue()) : String.valueOf(r.get("bucket"));
            OptAcc o = opts.get(PosRepository.number(r, "option_id"));
            if (o != null) o.trend.merge(label, PosRepository.number(r, "cups"), Long::sum);
        }
        var optionCupsRow = repo.rows("SELECT COALESCE(SUM(i.qty), 0) AS cups" + from_
            + " AND EXISTS (SELECT 1 FROM order_item_option x WHERE x.item_id = i.item_id)", args(start, end, filterArgs));
        long optionCups = optionCupsRow.isEmpty() ? 0 : PosRepository.number(optionCupsRow.getFirst(), "cups");
        var optionStats = new ArrayList<OptionStat>();
        for (var e : opts.entrySet()) {
            OptAcc o = e.getValue();
            var users = o.byProduct.entrySet().stream()
                .map(p -> { Acc a = products.get(p.getKey());
                    return new OptionProduct(p.getKey(), a == null ? "#" + p.getKey() : a.name, p.getValue(), a == null ? 0 : a.cups); })
                .sorted(Comparator.comparingLong(OptionProduct::cups).reversed()).toList();
            var optTrend = trend.keySet().stream().map(label -> new Count(label, o.trend.getOrDefault(label, 0L))).toList();
            optionStats.add(new OptionStat(e.getKey(), o.name, o.cups, prevOpts.getOrDefault(e.getKey(), 0L), users, optTrend));
        }
        optionStats.sort(Comparator.comparingLong(OptionStat::cups).reversed());

        var productStats = new ArrayList<ProductStat>();
        for (var e : products.entrySet()) {
            Acc a = e.getValue();
            var optionCounts = productOptions.getOrDefault(e.getKey(), Map.of()).entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()).map(o -> new Count(o.getKey(), o.getValue())).toList();
            productStats.add(new ProductStat(e.getKey(), a.name, a.category, a.cups, a.revenue, prev.getOrDefault(e.getKey(), 0L),
                counts(SIZES, a.sizes), counts(TEMP_ICE, a.temp), counts(SUGARS, a.sugar), optionCounts));
        }
        productStats.sort(Comparator.comparingLong(ProductStat::cups).reversed().thenComparing(ProductStat::revenue, Comparator.reverseOrder()));
        var crossList = new ArrayList<Cross>();
        for (String t : TEMP_ICE) for (String g : SUGARS) {
            long c = cross.getOrDefault(t + "|" + g, 0L);
            if (c > 0) crossList.add(new Cross(t, g, c));
        }
        var trendList = trend.entrySet().stream()
            .map(e -> new TrendPoint(e.getKey(), e.getValue().cups, counts(TEMP_ICE, e.getValue().temp), counts(SUGARS, e.getValue().sugar)))
            .toList();
        // 4. 加料：每種加料 × 飲品的份數、實收、首份免費（046）；有加料的杯數；上一期份數
        String toppingFrom = from_.replace(" WHERE ", " JOIN order_item_topping oit ON oit.item_id = i.item_id WHERE ");
        Map<Long, TopAcc> tops = new LinkedHashMap<>();
        for (var r : repo.rows("SELECT oit.topping_id, MAX(oit.topping_name) AS name, MAX(COALESCE(p.name, i.product_name)) AS pname,"
                + " SUM(i.qty * oit.qty) AS portions, SUM(i.qty) AS cups,"
                + " SUM(i.qty * (oit.qty - COALESCE(oit.free_qty, 0)) * oit.price_at_order) AS revenue,"
                + " SUM(i.qty * COALESCE(oit.free_qty, 0)) AS free_portions,"
                + " SUM(i.qty * COALESCE(oit.free_qty, 0) * oit.price_at_order) AS free_value"
                + toppingFrom + " GROUP BY oit.topping_id, i.product_id", args(start, end, filterArgs))) {
            long id = PosRepository.number(r, "topping_id"), portions = PosRepository.number(r, "portions");
            TopAcc t = tops.computeIfAbsent(id, k -> new TopAcc((String) r.get("name")));
            t.portions += portions; t.cups += PosRepository.number(r, "cups");
            t.revenue = t.revenue.add(new BigDecimal(r.get("revenue").toString()));
            t.freePortions += PosRepository.number(r, "free_portions");
            t.freeValue = t.freeValue.add(new BigDecimal(r.get("free_value").toString()));
            t.byProduct.merge((String) r.get("pname"), portions, Long::sum);
        }
        Map<Long, Long> prevTops = new HashMap<>();
        for (var r : repo.rows("SELECT oit.topping_id, SUM(i.qty * oit.qty) AS portions" + toppingFrom + " GROUP BY oit.topping_id",
                args(prevStart, prevEnd, filterArgs))) {
            prevTops.put(PosRepository.number(r, "topping_id"), PosRepository.number(r, "portions"));
        }
        var toppedRow = repo.rows("SELECT COALESCE(SUM(i.qty), 0) AS cups" + from_
            + " AND EXISTS (SELECT 1 FROM order_item_topping x WHERE x.item_id = i.item_id)", args(start, end, filterArgs));
        long toppedCups = toppedRow.isEmpty() ? 0 : PosRepository.number(toppedRow.getFirst(), "cups");
        var toppingStats = new ArrayList<ToppingStat>();
        long totalPortions = 0, freePortions = 0; BigDecimal toppingRevenue = BigDecimal.ZERO, freeValue = BigDecimal.ZERO;
        for (var e : tops.entrySet()) {
            TopAcc t = e.getValue();
            var pairs = t.byProduct.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(3)
                .map(p -> new Pairing(p.getKey(), p.getValue())).toList();
            toppingStats.add(new ToppingStat(e.getKey(), t.name, t.portions, t.cups, t.revenue, t.freePortions, t.freeValue,
                prevTops.getOrDefault(e.getKey(), 0L), pairs));
            totalPortions += t.portions; freePortions += t.freePortions;
            toppingRevenue = toppingRevenue.add(t.revenue); freeValue = freeValue.add(t.freeValue);
        }
        toppingStats.sort(Comparator.comparingLong(ToppingStat::portions).reversed());
        var toppings = new Toppings(toppedCups, totalPortions, toppingRevenue, freePortions, freeValue,
            prevTops.values().stream().mapToLong(Long::longValue).sum(), toppingStats);

        var categories = repo.rows("SELECT DISTINCT category FROM product WHERE category IS NOT NULL ORDER BY category").stream()
            .map(r -> (String) r.get("category")).toList();
        return new Details(start.toString(), end.toString(), prevStart.toString(), prevEnd.toString(), totalCups, totalRevenue, prevTotal,
            productStats, counts(SIZES, sizeTotals), counts(TEMP_ICE, tempTotals), counts(SUGARS, sugarTotals), crossList,
            byHour ? "hour" : "date", trendList, categories, toppings, new Options(optionCups, optionStats));
    }

    private static Object[] args(LocalDate start, LocalDate end, List<Object> filterArgs) {
        var all = new ArrayList<Object>(); all.add(start); all.add(end); all.addAll(filterArgs); return all.toArray();
    }
    private static String str(Map<String, Object> r, String key) { return String.valueOf(r.get(key)); }
    private static List<Count> counts(List<String> keys, Map<String, Long> values) {
        return keys.stream().map(k -> new Count(k, values.getOrDefault(k, 0L))).toList();
    }
    private static final class Acc {
        final String name, category; long cups; BigDecimal revenue = BigDecimal.ZERO;
        final Map<String, Long> sizes = new HashMap<>(), temp = new HashMap<>(), sugar = new HashMap<>();
        Acc(String name, String category) { this.name = name; this.category = category; }
    }
    private static final class OptAcc {
        final String name; long cups;
        final Map<Long, Long> byProduct = new HashMap<>();
        final Map<String, Long> trend = new HashMap<>();
        OptAcc(String name) { this.name = name; }
    }
    private static final class TopAcc {
        final String name; long portions, cups, freePortions; BigDecimal revenue = BigDecimal.ZERO, freeValue = BigDecimal.ZERO;
        final Map<String, Long> byProduct = new HashMap<>();
        TopAcc(String name) { this.name = name; }
    }
    private static final class TrendAcc {
        long cups; final Map<String, Long> temp = new HashMap<>(), sugar = new HashMap<>();
    }
}
