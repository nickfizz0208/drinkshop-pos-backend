package com.example.drinkshop.controller;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 物料月消耗統計 API（只統計、不扣帳面庫存；帳面以原料盤點為準）：
 * 原料（inventory）的消耗只在兩個地方記：賣出時飲品／加料直接用的原料，以及登記備料（050）時半成品材料裡的原料
 * （份數 × prep_item_ingredient.qty；材料是別的半成品不算，它的原料在做它時已經記過）。
 * 半成品（prep_item，編號 100000＋prep_id、單位「份」）的消耗由訂單計算，只看份數、不再換算成原料，和原料分開列。
 * 另外列出門市原料報廢紀錄（raw_material_wastage）。
 * 分店（052）：只算登入帳號那間店的。
 */
@RestController
@RequestMapping("/api/inventory-consumption")
public class ConsumptionController {

    private final JdbcTemplate jdbc;
    private final com.example.drinkshop.service.CurrentStore stores;

    public ConsumptionController(JdbcTemplate jdbc, com.example.drinkshop.service.CurrentStore stores) {
        this.jdbc = jdbc;
        this.stores = stores;
    }

    @GetMapping
    public Map<String, Object> getMonthlyConsumption(
            @RequestParam(name = "year", defaultValue = "2026") int year,
            @RequestParam(name = "month", defaultValue = "11") int month) {
        // 分店（052）：只算登入帳號那間店的訂單、備料、報廢、庫存；分店編號是 long，直接寫進 SQL
        String store = Long.toString(stores.id());

        // 舊單紙杯（historical_cups）：依當時扣料快照 deducted_inventory_json 計算，避免現行配方缺少杯材或重算。
        String sql = """
            WITH historical_cups AS (
                SELECT oi.item_id, o.business_date, i.inventory_id,
                       CAST(JSON_UNQUOTE(JSON_EXTRACT(oi.deducted_inventory_json,
                           CONCAT('$."', i.inventory_id, '"'))) AS DECIMAL(20,6)) AS qty
                FROM pos_order o
                JOIN order_item oi ON oi.order_id = o.order_id
                JOIN inventory i ON i.name LIKE '%紙杯%' AND JSON_CONTAINS_PATH(
                    oi.deducted_inventory_json, 'one', CONCAT('$."', i.inventory_id, '"'))
                WHERE o.status != 'CANCELLED' AND oi.status != 'CANCELLED'
                  AND o.store_id = {S} AND YEAR(o.business_date) = ? AND MONTH(o.business_date) = ?
            )
            SELECT 
                DATE_FORMAT(c.business_date, '%Y-%m-%d') AS business_date,
                DAY(c.business_date) AS day_of_month,
                c.material_id AS inventory_id,
                c.material_name,
                c.unit,
                ROUND(SUM(c.qty), 2) AS total_consumed
            FROM (
                -- 1. 訂單商品半成品配方（prep_item，例如紅茶、綠茶、茶凍等半成品料）
                SELECT o.business_date,
                       (100000 + p.prep_id) AS material_id,
                       p.name AS material_name,
                       '份' AS unit,
                       SUM(oi.qty * {PR_PORTIONS}) AS qty
                FROM pos_order o
                JOIN order_item oi ON oi.order_id = o.order_id
                JOIN product_recipe pr ON pr.product_id = oi.product_id
                JOIN prep_item p ON p.prep_id = pr.prep_id
                WHERE o.status != 'CANCELLED' AND oi.status != 'CANCELLED'
                  AND pr.prep_id IS NOT NULL
                  AND o.store_id = {S} AND YEAR(o.business_date) = ? AND MONTH(o.business_date) = ?
                GROUP BY o.business_date, p.prep_id, p.name

                UNION ALL

                -- 2. 訂單加料半成品消耗（topping -> prep_item，例如加料茶凍等；每份用 material_qty 份，059）
                SELECT o.business_date,
                       (100000 + p.prep_id) AS material_id,
                       p.name AS material_name,
                       '份' AS unit,
                       SUM(oi.qty * COALESCE(oit.qty, 1) * t.material_qty) AS qty
                FROM pos_order o
                JOIN order_item oi ON oi.order_id = o.order_id
                JOIN order_item_topping oit ON oit.item_id = oi.item_id
                JOIN topping t ON t.topping_id = oit.topping_id
                JOIN prep_item p ON p.prep_id = t.prep_id
                WHERE o.status != 'CANCELLED' AND oi.status != 'CANCELLED'
                  AND t.prep_id IS NOT NULL
                  AND o.store_id = {S} AND YEAR(o.business_date) = ? AND MONTH(o.business_date) = ?
                GROUP BY o.business_date, p.prep_id, p.name

                UNION ALL

                -- 3. 訂單商品直配原料（product_recipe -> inventory，例如牛奶／鮮奶等直接入杯原料）
                SELECT o.business_date,
                       i.inventory_id AS material_id,
                       i.name AS material_name,
                       COALESCE(i.base_unit, '份') AS unit,
                       SUM(oi.qty * {PR_PORTIONS}) AS qty
                FROM pos_order o
                JOIN order_item oi ON oi.order_id = o.order_id
                JOIN product_recipe pr ON pr.product_id = oi.product_id
                JOIN inventory i ON i.inventory_id = pr.inventory_id
                WHERE o.status != 'CANCELLED' AND oi.status != 'CANCELLED'
                  AND pr.inventory_id IS NOT NULL
                  AND o.store_id = {S} AND YEAR(o.business_date) = ? AND MONTH(o.business_date) = ?
                  AND NOT EXISTS (SELECT 1 FROM historical_cups h WHERE h.item_id = oi.item_id AND h.inventory_id = pr.inventory_id)
                GROUP BY o.business_date, i.inventory_id, i.name, i.base_unit

                UNION ALL

                -- 4. 訂單加料直配原料（topping -> inventory，同一種加兩份就算兩份，039；每份用 material_qty，059）
                SELECT o.business_date,
                       i.inventory_id AS material_id,
                       i.name AS material_name,
                       COALESCE(i.base_unit, '份') AS unit,
                       SUM(oi.qty * COALESCE(oit.qty, 1) * t.material_qty) AS qty
                FROM pos_order o
                JOIN order_item oi ON oi.order_id = o.order_id
                JOIN order_item_topping oit ON oit.item_id = oi.item_id
                JOIN topping t ON t.topping_id = oit.topping_id
                JOIN inventory i ON i.inventory_id = t.inventory_id
                WHERE o.status != 'CANCELLED' AND oi.status != 'CANCELLED'
                  AND t.inventory_id IS NOT NULL
                  AND o.store_id = {S} AND YEAR(o.business_date) = ? AND MONTH(o.business_date) = ?
                GROUP BY o.business_date, i.inventory_id, i.name, i.base_unit

                UNION ALL

                -- 5. 登記備料（050）：做了幾份半成品 × 每份用的原料（只算原料，材料是別的半成品不算）
                SELECT b.business_date,
                       i.inventory_id AS material_id,
                       i.name AS material_name,
                       COALESCE(i.base_unit, '份') AS unit,
                       SUM(b.qty * g.qty) AS qty
                FROM prep_batch b
                JOIN prep_item_ingredient g ON g.prep_id = b.prep_id
                JOIN inventory i ON i.inventory_id = g.inventory_id
                WHERE b.store_id = {S} AND YEAR(b.business_date) = ? AND MONTH(b.business_date) = ?
                GROUP BY b.business_date, i.inventory_id, i.name, i.base_unit

                UNION ALL

                -- 6. 舊單紙杯：依當時扣料快照
                SELECT h.business_date,
                       i.inventory_id AS material_id,
                       i.name AS material_name,
                       COALESCE(i.base_unit, '份') AS unit,
                       SUM(h.qty) AS qty
                FROM historical_cups h
                JOIN inventory i ON i.inventory_id = h.inventory_id
                GROUP BY h.business_date, i.inventory_id, i.name, i.base_unit
            ) c
            GROUP BY c.business_date, c.material_id, c.material_name, c.unit
            ORDER BY c.business_date ASC, c.material_id ASC
        """;

        List<Map<String, Object>> records = jdbc.queryForList(sql.replace("{S}", store).replace("{PR_PORTIONS}", com.example.drinkshop.repository.LiquidSql.PORTIONS), year, month, year, month, year, month, year, month, year, month, year, month);

        List<Map<String, Object>> allMaterials = jdbc.queryForList("""
            SELECT (100000 + p.prep_id) AS inventory_id, p.name AS name, '份' AS base_unit,
                   0.00 AS book_qty, 0.00 AS safety_stock, COALESCE(p.category, '半成品') AS category
            FROM prep_item p
            WHERE p.on_sale = TRUE
            UNION ALL
            SELECT i.inventory_id AS inventory_id, i.name AS name, COALESCE(i.base_unit, '份') AS base_unit,
                   COALESCE(si.book_qty, 0.00) AS book_qty, COALESCE(si.safety_stock, 0.00) AS safety_stock,
                   COALESCE(i.category, '未分類') AS category
            FROM inventory i
            LEFT JOIN store_inventory si ON si.inventory_id = i.inventory_id AND si.store_id = {S}
            WHERE i.on_sale = TRUE AND (EXISTS (SELECT 1 FROM product_recipe pr WHERE pr.inventory_id = i.inventory_id)
               OR EXISTS (SELECT 1 FROM topping t WHERE t.inventory_id = i.inventory_id)
               OR EXISTS (SELECT 1 FROM prep_item_ingredient g WHERE g.inventory_id = i.inventory_id)
               OR i.name LIKE '%紙杯%')
            ORDER BY inventory_id
        """.replace("{S}", store));

        // 獨立查詢當月原料報廢損耗（每日彙總折線圖資料）
        List<Map<String, Object>> wastageRecords = jdbc.queryForList("""
            SELECT 
                DATE_FORMAT(w.business_date, '%Y-%m-%d') AS business_date,
                DAY(w.business_date) AS day_of_month,
                w.inventory_id AS inventory_id,
                i.name AS material_name,
                COALESCE(i.base_unit, '份') AS unit,
                ROUND(SUM(w.quantity), 2) AS total_consumed
            FROM raw_material_wastage w
            JOIN inventory i ON i.inventory_id = w.inventory_id
            WHERE w.store_id = {S} AND YEAR(w.business_date) = ? AND MONTH(w.business_date) = ?
            GROUP BY w.business_date, w.inventory_id, i.name, i.base_unit
            ORDER BY w.business_date ASC, w.inventory_id ASC
        """.replace("{S}", store), year, month);

        List<Map<String, Object>> wastageMaterials = jdbc.queryForList("""
            SELECT i.inventory_id, i.name, COALESCE(i.base_unit, '份') AS base_unit,
                   COALESCE(si.book_qty, 0.00) AS book_qty, COALESCE(si.safety_stock, 0.00) AS safety_stock,
                   COALESCE(i.category, '未分類') AS category
            FROM inventory i
            LEFT JOIN store_inventory si ON si.inventory_id = i.inventory_id AND si.store_id = {S}
            WHERE i.on_sale = TRUE
            ORDER BY i.inventory_id
        """.replace("{S}", store));

        // 當月報廢損耗完整明細（含日期、報廢人姓名、原因、成本等）
        List<Map<String, Object>> wastageDetails = jdbc.queryForList("""
            SELECT 
                w.wastage_id,
                DATE_FORMAT(w.business_date, '%Y-%m-%d') AS business_date,
                w.inventory_id,
                i.name AS material_name,
                COALESCE(i.base_unit, '份') AS unit,
                w.quantity,
                w.unit_cost,
                w.material_cost,
                w.reason,
                w.reported_by,
                s.name AS reported_by_name,
                DATE_FORMAT(w.reported_at, '%Y-%m-%d %H:%i') AS reported_at
            FROM raw_material_wastage w
            JOIN inventory i ON i.inventory_id = w.inventory_id
            LEFT JOIN staff_account s ON s.staff_id = w.reported_by
            WHERE w.store_id = {S} AND YEAR(w.business_date) = ? AND MONTH(w.business_date) = ?
            ORDER BY w.business_date DESC, w.wastage_id DESC
        """.replace("{S}", store), year, month);

        return Map.of(
            "year", year,
            "month", month,
            "records", records,
            "materials", allMaterials,
            "wastage_records", wastageRecords,
            "wastage_materials", wastageMaterials,
            "wastage_details", wastageDetails
        );
    }

    /**
     * 預估 vs 實際（前端「消耗分析」的對比分頁）：這個月每項原料
     * - 預估用量：照配方算出來的用量（訂單直接用的原料、加料用的原料、登記備料用的原料，跟上面月統計同一套算法）
     * - 實際取料：取料登記的數量（作廢的不算）
     * - 報廢：原料報廢紀錄的數量（開封後報廢的，通常已經算在取料裡，用來解釋差異）
     * 差異＝實際取料－預估用量：正的＝拿得比照配方該用的多（浪費、做壞、份量給太多、漏記報廢），負的＝拿得比較少（取料漏登記、配方份量設太多）。
     * 數量都是原料的基本單位。只列使用中的原料，三個數字都是 0 的不列。
     */
    @GetMapping("/compare")
    public Map<String, Object> compare(
            @RequestParam(name = "year", defaultValue = "2026") int year,
            @RequestParam(name = "month", defaultValue = "11") int month) {
        long store = stores.id();
        var estimated = new HashMap<Long, java.math.BigDecimal>();
        @SuppressWarnings("unchecked")
        var records = (List<Map<String, Object>>) getMonthlyConsumption(year, month).get("records");
        for (var r : records) {
            long id = ((Number) r.get("inventory_id")).longValue();
            if (id >= 100000) continue; // 半成品的份數不換算成原料（它的原料在登記備料時已經算過）
            estimated.merge(id, decimal(r.get("total_consumed")), java.math.BigDecimal::add);
        }
        var withdrawn = sums("""
            SELECT inventory_id, SUM(qty) AS q FROM material_withdrawal
            WHERE store_id = ? AND voided_at IS NULL AND YEAR(business_date) = ? AND MONTH(business_date) = ? GROUP BY inventory_id""",
            store, year, month);
        var wasted = sums("""
            SELECT inventory_id, SUM(quantity) AS q FROM raw_material_wastage
            WHERE store_id = ? AND YEAR(business_date) = ? AND MONTH(business_date) = ? GROUP BY inventory_id""",
            store, year, month);
        var rows = new ArrayList<Map<String, Object>>();
        for (var m : jdbc.queryForList("""
                SELECT inventory_id, name, COALESCE(category, '未分類') AS category, COALESCE(base_unit, '份') AS unit, pack_unit, per_pack
                FROM inventory WHERE on_sale = TRUE ORDER BY inventory_id""")) {
            long id = ((Number) m.get("inventory_id")).longValue();
            var est = estimated.getOrDefault(id, java.math.BigDecimal.ZERO).setScale(2, java.math.RoundingMode.HALF_UP);
            var got = withdrawn.getOrDefault(id, java.math.BigDecimal.ZERO).setScale(2, java.math.RoundingMode.HALF_UP);
            var waste = wasted.getOrDefault(id, java.math.BigDecimal.ZERO).setScale(2, java.math.RoundingMode.HALF_UP);
            if (est.signum() == 0 && got.signum() == 0 && waste.signum() == 0) continue;
            var diff = got.subtract(est);
            var row = new LinkedHashMap<String, Object>();
            row.put("inventory_id", id);
            row.put("name", m.get("name"));
            row.put("category", m.get("category"));
            row.put("unit", m.get("unit"));
            row.put("pack_unit", m.get("pack_unit"));
            row.put("per_pack", m.get("per_pack"));
            row.put("estimated", est);
            row.put("withdrawn", got);
            row.put("wasted", waste);
            row.put("diff", diff);
            // 差異百分比：沒有預估用量時沒辦法算（null）
            row.put("diff_rate", est.signum() == 0 ? null
                : diff.multiply(java.math.BigDecimal.valueOf(100)).divide(est, 1, java.math.RoundingMode.HALF_UP));
            rows.add(row);
        }
        return Map.of("year", year, "month", month, "rows", rows);
    }

    private Map<Long, java.math.BigDecimal> sums(String sql, Object... args) {
        var map = new HashMap<Long, java.math.BigDecimal>();
        jdbc.query(sql, rs -> { map.put(rs.getLong("inventory_id"), rs.getBigDecimal("q")); }, args);
        return map;
    }

    private static java.math.BigDecimal decimal(Object v) {
        return v == null ? java.math.BigDecimal.ZERO : new java.math.BigDecimal(v.toString());
    }
}
