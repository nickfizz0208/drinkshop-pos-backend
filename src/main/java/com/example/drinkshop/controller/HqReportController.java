package com.example.drinkshop.controller;

import com.example.drinkshop.dto.HqDetailDtos;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.service.HqDetailService;
import com.example.drinkshop.service.StoreRegion;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 總部專屬營運報表 API（只限 HQ 帳號，由 SecurityConfig 控制）：
 * 支援「日營收（mode=day）」與「月營收（mode=month）」切換，
 * 統計總營收、訂單數、銷售杯數、報廢損耗、營收走勢圖、熱銷飲品排行與訂單明細；/details 另有飲品、冷熱、甜度細項。
 * 分店（052）：storeId／storeIds 都不給＝全部分店合計；storeId 只算那間店，storeIds（逗號分隔）算這幾間店的合計（區域、縣市篩選）。
 * /stores 列出分店（附縣市、區域）給篩選用。
 */
@RestController
@RequestMapping("/api/hq-reports")
public class HqReportController {

        private final JdbcTemplate jdbc;
        private final Clock clock;
        private final HqDetailService details;

        /** 區間模式一次最多查幾天（和細項分頁一致）。 */
    static final int MAX_RANGE_DAYS = 92;

    public HqReportController(JdbcTemplate jdbc, Clock clock, HqDetailService details) {
                this.jdbc = jdbc;
                this.clock = clock;
                this.details = details;
        }

    /**
     * GET /api/hq-reports/details?from=&to=&category=&source=&size=：飲品、冷熱、甜度統計（不給日期＝今天，最多 92 天）。
     * 飲品：杯數、營收、和上一期（往前同樣天數）比較、每杯的杯型／冷熱／甜度分布；冷熱、甜度：分布、交叉與趨勢。
     */
    /**
     * GET /api/hq-reports/stores：分店清單（報表篩選用），每間店附縣市（city）與區域（region：北部、中部、南部、東部、離島、未設定）。
     * 依區域、縣市、store_id 排序。資料庫還沒升級 053（沒有 city 欄位）時照常回傳，縣市都是空的。
     */
    @GetMapping("/stores")
    public List<Map<String, Object>> stores() {
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList("SELECT store_id AS storeId, code, name, city, active FROM store");
        } catch (BadSqlGrammarException noCityColumn) {
            rows = jdbc.queryForList("SELECT store_id AS storeId, code, name, NULL AS city, active FROM store");
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> store = new LinkedHashMap<>();
            String city = StoreRegion.normalizeCity((String) row.get("city"));
            store.put("storeId", toLong(row.get("storeId")));
            store.put("code", row.get("code"));
            store.put("name", row.get("name"));
            store.put("city", city);
            store.put("region", StoreRegion.regionOf(city));
            store.put("active", row.get("active"));
            result.add(store);
        }
        result.sort(Comparator
                .comparingInt((Map<String, Object> m) -> StoreRegion.regionOrder((String) m.get("region")))
                .thenComparingInt(m -> StoreRegion.cityOrder((String) m.get("city")))
                .thenComparingLong(m -> (Long) m.get("storeId")));
        return result;
    }

    @GetMapping("/details")
    public HqDetailDtos.Details details(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "category", required = false) String category,
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "size", required = false) String size,
            @RequestParam(name = "storeId", required = false) Long storeId,
            @RequestParam(name = "storeIds", required = false) List<Long> storeIds) {
        return details.details(from, to, category, source, size, storeScope(storeId, storeIds));
    }

    @GetMapping
    public Map<String, Object> report(
            @RequestParam(name = "mode", defaultValue = "month") String mode,
            @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(name = "year", required = false) Integer year,
            @RequestParam(name = "month", required = false) Integer month,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "storeId", required = false) Long storeId,
            @RequestParam(name = "storeIds", required = false) List<Long> storeIds) {
        // 分店篩選：都是 long，直接寫進 SQL；不給＝全部分店
        List<Long> scope = storeScope(storeId, storeIds);
        String inList = scope == null ? null : scope.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElseThrow();
        String orderStore = scope == null ? "" : " AND o.store_id IN (" + inList + ")";
        String wasteStore = scope == null ? "" : " AND w.store_id IN (" + inList + ")";

        // 期間：day＝那一天；month＝那個月；range＝from～to（最多 MAX_RANGE_DAYS 天）。三種都換成 business_date BETWEEN 開始 AND 結束。
        LocalDate today = LocalDate.now(clock);
        boolean isDay = "day".equalsIgnoreCase(mode);
        boolean isRange = "range".equalsIgnoreCase(mode);
        LocalDate targetDate = date != null ? date : today;
        int targetYear = year != null ? year : today.getYear();
        int targetMonth = (month != null && month >= 1 && month <= 12) ? month : today.getMonthValue();
        LocalDate start, end;
        if (isRange) {
            end = to != null ? to : (from != null ? from : today);
            start = from != null ? from : end;
            if (start.isAfter(end)) throw ApiException.bad("開始日期不能晚於結束日期");
            if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_RANGE_DAYS)
                throw ApiException.bad("一次最多查詢 " + MAX_RANGE_DAYS + " 天");
        } else if (isDay) {
            start = end = targetDate;
        } else {
            start = LocalDate.of(targetYear, targetMonth, 1);
            end = start.withDayOfMonth(start.lengthOfMonth());
        }
        // 區間只有一天時，走勢圖照日模式顯示各時段
        boolean hourlyTrend = start.equals(end);

        String orderDateCondition = "o.business_date BETWEEN ? AND ?" + orderStore;
        String wasteDateCondition = "w.business_date BETWEEN ? AND ?" + wasteStore;
        Object[] params = new Object[] { start, end };

        // 1. 總覽指標：營收、訂單數、銷售杯數
        Map<String, Object> salesRow = jdbc.queryForMap(
                """
                        SELECT COALESCE(SUM(CASE WHEN i.status NOT IN ('CANCELLED', 'WASTED') THEN i.qty * i.unit_price ELSE 0 END), 0) AS revenue,
                               COUNT(DISTINCT CASE WHEN o.status != 'CANCELLED' THEN o.order_id END) AS order_count,
                               COALESCE(SUM(CASE WHEN i.status NOT IN ('CANCELLED', 'WASTED') THEN i.qty ELSE 0 END), 0) AS total_cups,
                               COALESCE(SUM(CASE WHEN i.status = 'WASTED' THEN i.qty ELSE 0 END), 0) AS wasted_cups
                        FROM pos_order o
                        LEFT JOIN order_item i ON i.order_id = o.order_id
                        WHERE"""
                        + " " + orderDateCondition,
                params);

        BigDecimal rawWastageCost = jdbc.queryForObject(
                "SELECT COALESCE(SUM(w.material_cost), 0) FROM raw_material_wastage w WHERE " + wasteDateCondition,
                BigDecimal.class, params);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("revenue", toDecimal(salesRow.get("revenue")));
        summary.put("orderCount", toLong(salesRow.get("order_count")));
        summary.put("totalCups", toLong(salesRow.get("total_cups")));
        summary.put("wastedCups", toLong(salesRow.get("wasted_cups")));
        summary.put("rawWastageCost", rawWastageCost != null ? rawWastageCost : BigDecimal.ZERO);

        // 2. 走勢圖資料（月模式：每日營收；日模式：每小時營收）
        List<Map<String, Object>> trend;
        if (hourlyTrend) {
            trend = jdbc.queryForList("""
                    SELECT CONCAT(LPAD(HOUR(o.created_at), 2, '0'), ':00') AS label,
                           COALESCE(SUM(i.qty * i.unit_price), 0) AS revenue,
                           COALESCE(SUM(i.qty), 0) AS cups
                    FROM pos_order o
                    JOIN order_item i ON i.order_id = o.order_id
                    WHERE o.business_date BETWEEN ? AND ?
                      AND o.status != 'CANCELLED'
                      AND i.status NOT IN ('CANCELLED', 'WASTED')
                    """ + orderStore + "\n" + """
                    GROUP BY label
                    ORDER BY label ASC
                    """, params);
        } else {
            // 跨年的區間日期加上年份，避免 12/31 和 01/01 看不出先後
            String dayFormat = start.getYear() == end.getYear() ? "%m/%d" : "%Y/%m/%d";
            trend = jdbc.queryForList("SELECT DATE_FORMAT(o.business_date, '" + dayFormat + "') AS label," + """

                           COALESCE(SUM(i.qty * i.unit_price), 0) AS revenue,
                           COALESCE(SUM(i.qty), 0) AS cups
                    FROM pos_order o
                    JOIN order_item i ON i.order_id = o.order_id
                    WHERE o.business_date BETWEEN ? AND ?
                      AND o.status != 'CANCELLED'
                      AND i.status NOT IN ('CANCELLED', 'WASTED')
                    """ + orderStore + "\n" + """
                    GROUP BY o.business_date
                    ORDER BY o.business_date ASC
                    """, params);
        }

        // 3. 熱銷飲品排行（賣的東西統計）
        List<Map<String, Object>> topProducts = jdbc.queryForList("""
                        SELECT i.product_name AS productName,
                               COALESCE(SUM(i.qty), 0) AS cups,
                               COALESCE(SUM(i.qty * i.unit_price), 0) AS revenue
                        FROM pos_order o
                        JOIN order_item i ON i.order_id = o.order_id
                        WHERE""" + " " + orderDateCondition + " \n" + """
                          AND o.status != 'CANCELLED'
                          AND i.status NOT IN ('CANCELLED', 'WASTED')
                        GROUP BY i.product_name
                        ORDER BY revenue DESC, cups DESC
                        LIMIT 15
                        """, params);

        // 4. 訂單紀錄明細（最新 100 筆）
        List<Map<String, Object>> orders = jdbc.queryForList(
                        """
                                        SELECT o.order_id AS orderId,
                                               st.name AS storeName,
                                               DATE_FORMAT(o.business_date, '%Y-%m-%d') AS businessDate,
                                               DATE_FORMAT(o.created_at, '%Y-%m-%d %H:%i') AS createdAt,
                                               o.status AS status,
                                               COALESCE(CAST(o.payment AS CHAR), '未收款') AS payment,
                                               COALESCE(SUM(CASE WHEN i.status NOT IN ('CANCELLED', 'WASTED') THEN i.qty ELSE 0 END), 0) AS totalCups,
                                               COALESCE(SUM(CASE WHEN i.status NOT IN ('CANCELLED', 'WASTED') THEN i.qty * i.unit_price ELSE 0 END), 0) AS revenue,
                                               GROUP_CONCAT(CONCAT(i.product_name, '×', i.qty) ORDER BY i.item_id SEPARATOR '、') AS itemsSummary
                                        FROM pos_order o
                                        JOIN store st ON st.store_id = o.store_id
                                        LEFT JOIN order_item i ON i.order_id = o.order_id
                                                        WHERE""" + " " + orderDateCondition + " \n"
                                        + """
                                                        GROUP BY o.order_id, st.name, o.business_date, o.created_at, o.status, o.payment
                                                        ORDER BY o.order_id DESC
                                                        LIMIT 100
                                                        """,
                        params);

        // 5. 各分店營運比較：同期間每間分店的營收、訂單、杯數、報廢（有篩選分店時只會有那一間）
        String storeFilter = scope == null ? "" : " WHERE st.store_id IN (" + inList + ")";
        String salesDate = "o.business_date BETWEEN ? AND ?";
        String wasteDate = "w.business_date BETWEEN ? AND ?";
        List<Object> storeParams = new ArrayList<>(Arrays.asList(params));
        storeParams.addAll(Arrays.asList(params));
        List<Map<String, Object>> byStore = jdbc.queryForList("""
                        SELECT st.store_id AS storeId, st.code AS code, st.name AS storeName, st.active AS active,
                               COALESCE(s.revenue, 0) AS revenue,
                               COALESCE(s.order_count, 0) AS orderCount,
                               COALESCE(s.total_cups, 0) AS totalCups,
                               COALESCE(s.wasted_cups, 0) AS wastedCups,
                               COALESCE(w.cost, 0) AS rawWastageCost
                        FROM store st
                        LEFT JOIN (
                            SELECT o.store_id,
                                   SUM(CASE WHEN i.status NOT IN ('CANCELLED', 'WASTED') THEN i.qty * i.unit_price ELSE 0 END) AS revenue,
                                   COUNT(DISTINCT CASE WHEN o.status != 'CANCELLED' THEN o.order_id END) AS order_count,
                                   SUM(CASE WHEN i.status NOT IN ('CANCELLED', 'WASTED') THEN i.qty ELSE 0 END) AS total_cups,
                                   SUM(CASE WHEN i.status = 'WASTED' THEN i.qty ELSE 0 END) AS wasted_cups
                            FROM pos_order o
                            LEFT JOIN order_item i ON i.order_id = o.order_id
                            WHERE\s""" + salesDate + """

                            GROUP BY o.store_id
                        ) s ON s.store_id = st.store_id
                        LEFT JOIN (
                            SELECT w.store_id, SUM(w.material_cost) AS cost
                            FROM raw_material_wastage w
                            WHERE\s""" + wasteDate + """

                            GROUP BY w.store_id
                        ) w ON w.store_id = st.store_id
                        """ + storeFilter + """

                        ORDER BY revenue DESC, st.store_id
                        """, storeParams.toArray());
        Map<Long, Map<String, Object>> storeInfo = new HashMap<>();
        for (Map<String, Object> s : stores()) storeInfo.put((Long) s.get("storeId"), s);
        byStore = byStore.stream().<Map<String, Object>>map(source -> {
            long id = toLong(source.get("storeId"));
            Map<String, Object> info = storeInfo.getOrDefault(id, Map.of());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("storeId", id);
            row.put("code", source.get("code"));
            row.put("storeName", source.get("storeName"));
            row.put("active", source.get("active"));
            row.put("city", info.get("city"));
            row.put("region", info.getOrDefault("region", "未設定"));
            row.put("revenue", toDecimal(source.get("revenue")));
            row.put("orderCount", toLong(source.get("orderCount")));
            row.put("totalCups", toLong(source.get("totalCups")));
            row.put("wastedCups", toLong(source.get("wastedCups")));
            row.put("rawWastageCost", toDecimal(source.get("rawWastageCost")));
            return row;
        }).toList();

        Map<String, Object> result = new LinkedHashMap<>();result.put("mode",isRange?"range":isDay?"day":"month");result.put("from",start.toString());result.put("to",end.toString());result.put("date",targetDate.toString());result.put("year",targetYear);result.put("month",targetMonth);result.put("storeId",storeId);result.put("storeIds",scope);result.put("summary",summary);result.put("trend",trend);result.put("topProducts",topProducts);result.put("orders",orders);result.put("byStore",byStore);return result;
    }

    /** storeId 和 storeIds 合在一起、去掉重複；都沒給回傳 null（＝全部分店）。 */
    private static List<Long> storeScope(Long storeId, List<Long> storeIds) {
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        if (storeId != null) ids.add(storeId);
        if (storeIds != null) storeIds.stream().filter(Objects::nonNull).forEach(ids::add);
        return ids.isEmpty() ? null : new ArrayList<>(ids);
    }

    private static BigDecimal toDecimal(Object value) {
        if (value == null)
            return BigDecimal.ZERO;
        if (value instanceof BigDecimal b)
            return b;
        return new BigDecimal(value.toString());
    }

    private static long toLong(Object value) {
        if (value == null)
            return 0L;
        if (value instanceof Number n)
            return n.longValue();
        return Long.parseLong(value.toString());
    }
}
