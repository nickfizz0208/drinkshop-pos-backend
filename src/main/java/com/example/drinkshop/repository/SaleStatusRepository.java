package com.example.drinkshop.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 停售狀態（028）。原料、半成品停售時，用到它的飲品與加料一起不能賣；
 * 飲品、加料自己的 on_sale 不會被改寫，所以原料恢復後會自動恢復。
 * 半成品的材料可以是原料或別的半成品（043）；每一項材料的 link（044）決定它停售時這個半成品要不要跟著停，
 * link＝TRUE 的半成品材料會一路往上連動（最多 MAX_SUB_PREP_LEVELS 層），例如生波霸 → 熟波霸 → 雙Q果。
 *
 * 分店（052）：停售、售完是各店自己的，記在 store_inventory／store_prep／store_product／store_topping；
 * 這幾張表沒有資料列＝這間店照常販售。主檔上的 on_sale 是總部上架（總部下架的話，每間店都不能賣）。
 * 一項東西「這間店停售」＝總部下架，或這間店售完。下面的 SQL 片段把分店編號直接寫進 SQL（long，不會有注入問題）。
 *
 * 售完（063）：各店的停售改叫「售完」，分成今日售完和永久售完。store_* 的 sold_out_until＝售完到哪一天，NULL＝永久。
 * 過了那一天就自動算販售中（SQL 裡直接比日期），不用排程去改資料。今天的日期照程式的 Clock（台北時間），由呼叫的地方傳進來（day）。
 * 舊的飲品售完（store_product.sold_out，048）已在 063 併成永久售完，以後不用。
 */
@Repository
public class SaleStatusRepository {
    /** 半成品裡的半成品最多往下追幾層（043）；停售連動、消耗報表、停售管理頁都照這個上限。 */
    public static final int MAX_SUB_PREP_LEVELS = 3;

    /** 這間店的售完資料列（別名 so）在 day 這天還算售完：on_sale＝FALSE，而且是永久或還沒過期。day 是 LocalDate，寫成 DATE 常數。 */
    private static String storeOff(String so, LocalDate day) {
        return so + ".on_sale = FALSE AND (" + so + ".sold_out_until IS NULL OR " + so + ".sold_out_until >= DATE '" + day + "')";
    }

    /** 原料（別名 alias）在這間店停售。 */
    private static String inventoryOff(String alias, long store, LocalDate day) {
        return "(" + alias + ".on_sale = FALSE OR EXISTS (SELECT 1 FROM store_inventory so_" + alias + " WHERE so_" + alias
            + ".store_id = " + store + " AND so_" + alias + ".inventory_id = " + alias + ".inventory_id AND " + storeOff("so_" + alias, day) + "))";
    }
    /** 半成品（別名 alias）自己在這間店停售。 */
    private static String prepOff(String alias, long store, LocalDate day) {
        return "(" + alias + ".on_sale = FALSE OR EXISTS (SELECT 1 FROM store_prep so_" + alias + " WHERE so_" + alias
            + ".store_id = " + store + " AND so_" + alias + ".prep_id = " + alias + ".prep_id AND " + storeOff("so_" + alias, day) + "))";
    }
    /** 飲品（別名 alias）自己在這間店停售。 */
    private static String productOff(String alias, long store, LocalDate day) {
        return "(" + alias + ".on_sale = FALSE OR EXISTS (SELECT 1 FROM store_product so_" + alias + " WHERE so_" + alias
            + ".store_id = " + store + " AND so_" + alias + ".product_id = " + alias + ".product_id AND " + storeOff("so_" + alias, day) + "))";
    }
    /** 飲品（別名 alias）是這間店自己售完（不是總部下架）。 */
    private static String productStoreSoldOut(String alias, long store, LocalDate day) {
        return "EXISTS (SELECT 1 FROM store_product sx_" + alias + " WHERE sx_" + alias + ".store_id = " + store
            + " AND sx_" + alias + ".product_id = " + alias + ".product_id AND " + storeOff("sx_" + alias, day) + ")";
    }
    /** 這間店這一項的售完期限（別名 alias 的主檔）：沒有售完、或永久售完都是 NULL。 */
    private static String soldOutUntil(Kind kind, String alias, long store, LocalDate day) {
        return "(SELECT su.sold_out_until FROM " + kind.storeTable + " su WHERE su.store_id = " + store + " AND su." + kind.key
            + " = " + alias + "." + kind.key + " AND " + storeOff("su", day) + ")";
    }
    /** 加料（別名 alias）自己在這間店停售。 */
    private static String toppingOff(String alias, long store, LocalDate day) {
        return "(" + alias + ".on_sale = FALSE OR EXISTS (SELECT 1 FROM store_topping so_" + alias + " WHERE so_" + alias
            + ".store_id = " + store + " AND so_" + alias + ".topping_id = " + alias + ".topping_id AND " + storeOff("so_" + alias, day) + "))";
    }

    /** 原料停售：inventoryIdExpr 是 NULL 時為假。 */
    private static String inventoryStopped(String inventoryIdExpr, long store, LocalDate day) {
        return "EXISTS (SELECT 1 FROM inventory ss_i WHERE ss_i.inventory_id = " + inventoryIdExpr + " AND " + inventoryOff("ss_i", store, day) + ")";
    }
    /**
     * 半成品停售：自己停售，或 link＝TRUE 的材料停售——原料停售，或半成品材料（再往下最多 MAX_SUB_PREP_LEVELS 層）停售。
     * prepIdExpr 是 NULL 時為假。level 只用來讓每一層的別名不重複。
     */
    private static String prepStopped(String prepIdExpr, int level, long store, LocalDate day) {
        String x = "ss_x" + level, g = "ss_g" + level, gi = "ss_gi" + level, s = "ss_s" + level;
        String sql = "EXISTS (SELECT 1 FROM prep_item " + x + " WHERE " + x + ".prep_id = " + prepIdExpr + " AND (" + prepOff(x, store, day)
            + " OR EXISTS (SELECT 1 FROM prep_item_ingredient " + g + " JOIN inventory " + gi + " ON " + gi + ".inventory_id = " + g + ".inventory_id"
            + " WHERE " + g + ".prep_id = " + x + ".prep_id AND " + g + ".link = TRUE AND " + inventoryOff(gi, store, day) + ")";
        if (level < MAX_SUB_PREP_LEVELS) {
            sql += " OR EXISTS (SELECT 1 FROM prep_item_ingredient " + s + " WHERE " + s + ".prep_id = " + x + ".prep_id AND " + s + ".link = TRUE AND "
                + prepStopped(s + ".sub_prep_id", level + 1, store, day) + ")";
        }
        return sql + "))";
    }
    /** 飲品（別名 p）在這間店現在能不能賣。點餐菜單用。 */
    public static String productSellable(long store, LocalDate day) {
        return "NOT " + productOff("p", store, day) + " AND NOT EXISTS (SELECT 1 FROM product_recipe ss_r"
            + " WHERE ss_r.product_id = p.product_id AND (" + inventoryStopped("ss_r.inventory_id", store, day) + " OR " + prepStopped("ss_r.prep_id", 0, store, day) + "))";
    }
    /** 飲品（別名 p）是這間店自己售完（點餐頁顯示「售完」）；其他不能賣的是總部下架或材料售完。 */
    public static String productOnlySoldOut(long store, LocalDate day) {
        return productStoreSoldOut("p", store, day);
    }
    /** 加料（別名 t）在這間店現在能不能賣。點餐菜單用。 */
    public static String toppingSellable(long store, LocalDate day) {
        return "NOT " + toppingOff("t", store, day) + " AND NOT " + inventoryStopped("t.inventory_id", store, day)
            + " AND NOT " + prepStopped("t.prep_id", 0, store, day);
    }

    private final JdbcTemplate jdbc;
    private final com.example.drinkshop.service.BusinessDay days;
    public SaleStatusRepository(JdbcTemplate jdbc, com.example.drinkshop.service.BusinessDay days) { this.jdbc = jdbc; this.days = days; }
    /** 這間店今天的營業日（069）：售完期限比這一天。 */
    public LocalDate today(long store) { return days.today(store); }

    /** 讓某一杯飲品在這間店不能賣的材料名稱：停售的原料、停售的半成品、半成品裡 link＝TRUE 的停售材料（含更下層）。 */
    public List<String> stoppedMaterialsOfProduct(long store, long productId) {
        var names = new LinkedHashSet<String>(jdbc.queryForList(
            "SELECT i.name FROM product_recipe r JOIN inventory i ON i.inventory_id = r.inventory_id"
            + " WHERE r.product_id = ? AND " + inventoryOff("i", store, today(store)) + " ORDER BY r.sort_order, r.line_id", String.class, productId));
        for (long prep : jdbc.queryForList("SELECT prep_id FROM product_recipe WHERE product_id = ? AND prep_id IS NOT NULL"
                + " ORDER BY sort_order, line_id", Long.class, productId)) {
            stoppedInPrep(store, prep, 0, names, new HashSet<>());
        }
        return List.copyOf(names);
    }
    /** 讓某一項加料在這間店不能賣的材料名稱。 */
    public List<String> stoppedMaterialsOfTopping(long store, long toppingId) {
        var names = new LinkedHashSet<String>(jdbc.queryForList(
            "SELECT i.name FROM topping t JOIN inventory i ON i.inventory_id = t.inventory_id"
            + " WHERE t.topping_id = ? AND " + inventoryOff("i", store, today(store)), String.class, toppingId));
        for (long prep : jdbc.queryForList("SELECT prep_id FROM topping WHERE topping_id = ? AND prep_id IS NOT NULL", Long.class, toppingId)) {
            stoppedInPrep(store, prep, 0, names, new HashSet<>());
        }
        return List.copyOf(names);
    }
    private void stoppedInPrep(long store, long prepId, int level, Set<String> names, Set<Long> seen) {
        if (!seen.add(prepId)) return;
        names.addAll(jdbc.queryForList("SELECT x.name FROM prep_item x WHERE x.prep_id = ? AND " + prepOff("x", store, today(store)), String.class, prepId));
        names.addAll(jdbc.queryForList(
            "SELECT i.name FROM prep_item_ingredient g JOIN inventory i ON i.inventory_id = g.inventory_id"
            + " WHERE g.prep_id = ? AND g.link = TRUE AND " + inventoryOff("i", store, today(store)) + " ORDER BY g.line_id", String.class, prepId));
        if (level >= MAX_SUB_PREP_LEVELS) return;
        for (long sub : jdbc.queryForList("SELECT sub_prep_id FROM prep_item_ingredient WHERE prep_id = ? AND sub_prep_id IS NOT NULL"
                + " AND link = TRUE ORDER BY line_id", Long.class, prepId)) {
            stoppedInPrep(store, sub, level + 1, names, seen);
        }
    }

    /** 加料在這間店是不是停售（自己停售，不含材料連動）。 */
    public boolean toppingSelfStopped(long store, long toppingId) {
        return !jdbc.queryForList("SELECT 1 FROM topping t WHERE t.topping_id = ? AND " + toppingOff("t", store, today(store)), toppingId).isEmpty();
    }
    /** 飲品在這間店是不是停售（自己停售，不含材料連動）。 */
    public boolean productSelfStopped(long store, long productId) {
        return !jdbc.queryForList("SELECT 1 FROM product p WHERE p.product_id = ? AND " + productOff("p", store, today(store)), productId).isEmpty();
    }
    // 售完管理頁：on_sale 是這間店實際的狀態（總部上架且這間店沒售完）；sold_out_until＝今日售完到哪一天，NULL＝永久或沒售完
    public List<Map<String, Object>> inventories(long store) {
        return jdbc.queryForList("SELECT i.inventory_id, i.name, i.category, CASE WHEN " + inventoryOff("i", store, today(store))
            + " THEN FALSE ELSE TRUE END AS on_sale, " + soldOutUntil(Kind.INVENTORY, "i", store, today(store)) + " AS sold_out_until, i.show_in_sale FROM inventory i ORDER BY i.inventory_id");
    }
    public List<Map<String, Object>> preps(long store) {
        return jdbc.queryForList("SELECT x.prep_id, x.name, x.category, CASE WHEN " + prepOff("x", store, today(store))
            + " THEN FALSE ELSE TRUE END AS on_sale, " + soldOutUntil(Kind.PREP, "x", store, today(store)) + " AS sold_out_until, x.show_in_sale FROM prep_item x ORDER BY x.prep_id");
    }
    public List<Map<String, Object>> prepIngredients() {
        return jdbc.queryForList("SELECT prep_id, inventory_id, sub_prep_id, link FROM prep_item_ingredient ORDER BY prep_id, line_id");
    }
    public List<Map<String, Object>> products(long store) {
        return jdbc.queryForList("SELECT p.product_id, p.name, p.category, CASE WHEN " + productOff("p", store, today(store))
            + " THEN FALSE ELSE TRUE END AS on_sale, " + soldOutUntil(Kind.PRODUCT, "p", store, today(store)) + " AS sold_out_until, p.show_in_sale"
            + " FROM product p ORDER BY p.product_id");
    }
    public List<Map<String, Object>> recipeLines() {
        return jdbc.queryForList("SELECT product_id, inventory_id, prep_id FROM product_recipe ORDER BY product_id, sort_order, line_id");
    }
    public List<Map<String, Object>> toppings(long store) {
        return jdbc.queryForList("SELECT t.topping_id, t.name, CASE WHEN " + toppingOff("t", store, today(store))
            + " THEN FALSE ELSE TRUE END AS on_sale, " + soldOutUntil(Kind.TOPPING, "t", store, today(store)) + " AS sold_out_until, t.show_in_sale, t.inventory_id, t.prep_id FROM topping t ORDER BY t.topping_id");
    }

    /**
     * 這間店的售完／恢復；回傳 0＝找不到。table、key 只用程式內的固定值。
     * until：售完到哪一天（今日售完＝今天）；null＝永久售完。恢復販售時一律清掉。
     */
    public int setOnSale(Kind kind, long store, long id, boolean onSale, LocalDate until) {
        if (!ensure(kind, store, id)) return 0;
        return jdbc.update("UPDATE " + kind.storeTable + " SET on_sale = ?, sold_out_until = ? WHERE store_id = ? AND " + kind.key + " = ?",
            onSale, onSale ? null : until, store, id);
    }

    /** 這間店這一項沒有資料列就先建一列；回傳 false＝主檔找不到這一項。 */
    private boolean ensure(Kind kind, long store, long id) {
        if (jdbc.queryForList("SELECT 1 FROM " + kind.table + " WHERE " + kind.key + " = ?", id).isEmpty()) return false;
        jdbc.update("INSERT INTO " + kind.storeTable + " (store_id, " + kind.key + ") SELECT ?, ? FROM store s WHERE s.store_id = ?"
            + " AND NOT EXISTS (SELECT 1 FROM " + kind.storeTable + " x WHERE x.store_id = ? AND x." + kind.key + " = ?)",
            store, id, store, store, id);
        return true;
    }

    /** 改原料或半成品的分類；只接受 INVENTORY、PREP。回傳改到幾列（0＝找不到）。分類是主檔資料，所有分店共用。 */
    public int setCategory(Kind kind, long id, String category) {
        if (kind != Kind.INVENTORY && kind != Kind.PREP) throw new IllegalArgumentException("只有原料、半成品有分類");
        return jdbc.update("UPDATE " + kind.table + " SET category = ? WHERE " + kind.key + " = ?", category, id);
    }

    public enum Kind {
        INVENTORY("inventory", "store_inventory", "inventory_id", "原料"),
        PREP("prep_item", "store_prep", "prep_id", "半成品"),
        PRODUCT("product", "store_product", "product_id", "飲品"),
        TOPPING("topping", "store_topping", "topping_id", "加料");
        final String table, storeTable, key;
        public final String label;
        Kind(String table, String storeTable, String key, String label) {
            this.table = table; this.storeTable = storeTable; this.key = key; this.label = label;
        }
    }
}
