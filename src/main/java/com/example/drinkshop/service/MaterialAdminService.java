package com.example.drinkshop.service;

import com.example.drinkshop.dto.MaterialAdminDtos.*;
import com.example.drinkshop.exception.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

/**
 * 總部原料、半成品主檔管理（只限 HQ）。原料、半成品是總部統一的主檔，每間店共用；各店的帳面、停售另外存在 store_inventory／store_prep。
 * 不提供刪除（配方、盤點、報廢、備料都會指到它）；不用了就封存。
 * 總部只決定封不封存（停售是各店在停售管理頁決定，存在 store_inventory／store_prep）：
 * 使用中＝on_sale、show_in_sale 都 TRUE；封存＝兩個都 FALSE。onSale、showInSale 任一傳 FALSE 就當封存（見 active()）。
 * 半成品可以用半成品做（043），但不能繞圈，也最多 3 層（消耗報表與停售連動只往下追 3 層）。
 */
@Service
public class MaterialAdminService {
    /** 半成品最多幾層（雙Q果 → 熟波霸 → … 算第 1、2、3 層）。 */
    static final int MAX_PREP_DEPTH = 3;

    private static final String INVENTORY_SELECT = """
            SELECT i.inventory_id, i.name, i.category, i.base_unit, i.unit_note, i.unit_size, i.unit_size_unit, i.pack_unit, i.per_pack, i.display_by_pack, i.unit_cost,
                   i.on_sale, i.show_in_sale,
                   (SELECT COUNT(DISTINCT x.prep_id) FROM prep_item_ingredient x WHERE x.inventory_id = i.inventory_id) AS used_preps,
                   (SELECT COUNT(DISTINCT r.product_id) FROM product_recipe r WHERE r.inventory_id = i.inventory_id) AS used_recipes,
                   (SELECT COUNT(*) FROM topping t WHERE t.inventory_id = i.inventory_id) AS used_toppings
            FROM inventory i
            """;
    private static final String PREP_SELECT = """
            SELECT p.prep_id, p.name, p.category, p.unit_note, p.unit_size, p.unit_size_unit, p.steps, p.on_sale, p.show_in_sale,
                   (SELECT COUNT(DISTINCT x.prep_id) FROM prep_item_ingredient x WHERE x.sub_prep_id = p.prep_id) AS used_preps,
                   (SELECT COUNT(DISTINCT r.product_id) FROM product_recipe r WHERE r.prep_id = p.prep_id) AS used_recipes,
                   (SELECT COUNT(*) FROM topping t WHERE t.prep_id = p.prep_id) AS used_toppings
            FROM prep_item p
            """;

    private final JdbcTemplate jdbc;

    public MaterialAdminService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    // ---------------- 原料 ----------------

    @Transactional(readOnly = true)
    public List<InventoryRow> inventories() {
        return jdbc.query(INVENTORY_SELECT + " ORDER BY i.category IS NULL, i.category, i.name", (r, n) -> inventoryRow(r));
    }

    @Transactional(readOnly = true)
    public InventoryRow inventory(long id) {
        var rows = jdbc.query(INVENTORY_SELECT + " WHERE i.inventory_id = ?", (r, n) -> inventoryRow(r), id);
        if (rows.isEmpty()) throw ApiException.missing("查無此原料");
        return rows.get(0);
    }

    @Transactional
    public InventoryRow createInventory(InventoryRequest req) {
        Inv v = validate(req);
        if (count("SELECT COUNT(*) FROM inventory WHERE name = ?", v.name) > 0) throw ApiException.conflict("原料名稱「" + v.name + "」已存在");
        try {
            jdbc.update("""
                    INSERT INTO inventory (name, category, base_unit, unit_note, unit_size, unit_size_unit, pack_unit, per_pack, display_by_pack, unit_cost, on_sale, show_in_sale)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, v.name, v.category, v.baseUnit, v.unitNote, v.unitSize, v.unitSizeUnit, v.packUnit, v.perPack, v.displayByPack, v.unitCost,
                    active(req.onSale(), req.showInSale()), active(req.onSale(), req.showInSale()));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("原料名稱「" + v.name + "」已存在");
        }
        return inventory(jdbc.queryForObject("SELECT inventory_id FROM inventory WHERE name = ?", Long.class, v.name));
    }

    @Transactional
    public InventoryRow updateInventory(long id, InventoryRequest req) {
        lockInventory(id);
        Inv v = validate(req);
        if (count("SELECT COUNT(*) FROM inventory WHERE name = ? AND inventory_id <> ?", v.name, id) > 0)
            throw ApiException.conflict("原料名稱「" + v.name + "」已存在");
        try {
            jdbc.update("""
                    UPDATE inventory SET name = ?, category = ?, base_unit = ?, unit_note = ?, unit_size = ?, unit_size_unit = ?, pack_unit = ?, per_pack = ?, display_by_pack = ?,
                           unit_cost = ?, on_sale = ?, show_in_sale = ?
                    WHERE inventory_id = ?
                    """, v.name, v.category, v.baseUnit, v.unitNote, v.unitSize, v.unitSizeUnit, v.packUnit, v.perPack, v.displayByPack, v.unitCost,
                    active(req.onSale(), req.showInSale()), active(req.onSale(), req.showInSale()), id);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("原料名稱「" + v.name + "」已存在");
        }
        return inventory(id);
    }

    private record Inv(String name, String category, String baseUnit, String unitNote, BigDecimal unitSize, String unitSizeUnit,
                       String packUnit, BigDecimal perPack,
                       boolean displayByPack, BigDecimal unitCost) { }

    private static Inv validate(InventoryRequest req) {
        String packUnit = blank(req.packUnit());
        BigDecimal perPack = req.perPack();
        if ((packUnit == null) != (perPack == null)) throw ApiException.bad("包裝單位與每包數量須同時填寫或同時留空");
        boolean byPack = bool(req.displayByPack(), false);
        if (byPack && packUnit == null) throw ApiException.bad("如需以包裝單位顯示，請先填寫包裝單位與每包數量");
        String sizeUnit = sizeUnit(req.unitSize(), req.unitSizeUnit());
        return new Inv(req.name().trim(), blank(req.category()), req.baseUnit().trim(), blank(req.unitNote()), req.unitSize(), sizeUnit,
                packUnit, perPack, byPack, req.unitCost());
    }

    private void lockInventory(long id) {
        if (jdbc.queryForList("SELECT inventory_id FROM inventory WHERE inventory_id = ? FOR UPDATE", id).isEmpty())
            throw ApiException.missing("查無此原料");
    }

    private static InventoryRow inventoryRow(java.sql.ResultSet r) throws java.sql.SQLException {
        return new InventoryRow(r.getLong("inventory_id"), r.getString("name"), r.getString("category"), r.getString("base_unit"),
                r.getString("unit_note"), r.getBigDecimal("unit_size"), r.getString("unit_size_unit"), r.getString("pack_unit"), r.getBigDecimal("per_pack"), r.getBoolean("display_by_pack"), r.getBigDecimal("unit_cost"),
                r.getBoolean("on_sale"), r.getBoolean("show_in_sale"),
                r.getInt("used_preps"), r.getInt("used_recipes"), r.getInt("used_toppings"));
    }

    // ---------------- 半成品 ----------------

    @Transactional(readOnly = true)
    public List<PrepRow> preps() {
        Map<Long, List<PrepLine>> lines = allLines();
        return jdbc.query(PREP_SELECT + " ORDER BY p.category IS NULL, p.category, p.name",
                (r, n) -> prepRow(r, lines.getOrDefault(r.getLong("prep_id"), List.of())));
    }

    @Transactional(readOnly = true)
    public PrepRow prep(long id) {
        Map<Long, List<PrepLine>> lines = allLines();
        var rows = jdbc.query(PREP_SELECT + " WHERE p.prep_id = ?", (r, n) -> prepRow(r, lines.getOrDefault(id, List.of())), id);
        if (rows.isEmpty()) throw ApiException.missing("查無此半成品");
        return rows.get(0);
    }

    @Transactional
    public PrepRow createPrep(PrepRequest req) {
        String name = req.name().trim();
        if (count("SELECT COUNT(*) FROM prep_item WHERE name = ?", name) > 0) throw ApiException.conflict("半成品名稱「" + name + "」已存在");
        List<PrepLineRequest> lines = normalizeLines(null, req.ingredients());
        checkGraph(null, lines);
        try {
            String sizeUnit = sizeUnit(req.unitSize(), req.unitSizeUnit());
            jdbc.update("INSERT INTO prep_item (name, category, unit_note, unit_size, unit_size_unit, steps, on_sale, show_in_sale) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    name, blank(req.category()), blank(req.unitNote()), req.unitSize(), sizeUnit, blank(req.steps()), active(req.onSale(), req.showInSale()), active(req.onSale(), req.showInSale()));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("半成品名稱「" + name + "」已存在");
        }
        long id = jdbc.queryForObject("SELECT prep_id FROM prep_item WHERE name = ?", Long.class, name);
        writeLines(id, lines);
        return prep(id);
    }

    @Transactional
    public PrepRow updatePrep(long id, PrepRequest req) {
        if (jdbc.queryForList("SELECT prep_id FROM prep_item WHERE prep_id = ? FOR UPDATE", id).isEmpty())
            throw ApiException.missing("查無此半成品");
        String name = req.name().trim();
        if (count("SELECT COUNT(*) FROM prep_item WHERE name = ? AND prep_id <> ?", name, id) > 0)
            throw ApiException.conflict("半成品名稱「" + name + "」已存在");
        List<PrepLineRequest> lines = normalizeLines(id, req.ingredients());
        checkGraph(id, lines);
        try {
            String sizeUnit = sizeUnit(req.unitSize(), req.unitSizeUnit());
            jdbc.update("UPDATE prep_item SET name = ?, category = ?, unit_note = ?, unit_size = ?, unit_size_unit = ?, steps = ?, on_sale = ?, show_in_sale = ? WHERE prep_id = ?",
                    name, blank(req.category()), blank(req.unitNote()), req.unitSize(), sizeUnit, blank(req.steps()), active(req.onSale(), req.showInSale()), active(req.onSale(), req.showInSale()), id);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("半成品名稱「" + name + "」已存在");
        }
        jdbc.update("DELETE FROM prep_item_ingredient WHERE prep_id = ?", id);
        writeLines(id, lines);
        return prep(id);
    }

    /** 檢查每一列：原料、半成品擇一、存在、不重複、不是自己。 */
    private List<PrepLineRequest> normalizeLines(Long selfId, List<PrepLineRequest> input) {
        List<PrepLineRequest> lines = input == null ? List.of() : input;
        Set<Long> inv = new HashSet<>(), sub = new HashSet<>();
        for (PrepLineRequest l : lines) {
            if (l == null) throw ApiException.bad("材料清單含有空白列");
            if ((l.inventoryId() == null) == (l.subPrepId() == null)) throw ApiException.bad("每項材料須選擇一項原料或半成品");
            if (l.inventoryId() != null) {
                if (!inv.add(l.inventoryId())) throw ApiException.bad("同一原料不可重複列出");
                if (count("SELECT COUNT(*) FROM inventory WHERE inventory_id = ?", l.inventoryId()) == 0) throw ApiException.bad("查無材料中的原料");
            } else {
                if (Objects.equals(l.subPrepId(), selfId)) throw ApiException.bad("半成品不可以自身作為材料");
                if (!sub.add(l.subPrepId())) throw ApiException.bad("同一半成品不可重複列出");
                if (count("SELECT COUNT(*) FROM prep_item WHERE prep_id = ?", l.subPrepId()) == 0) throw ApiException.bad("查無材料中的半成品");
            }
        }
        return lines;
    }

    /**
     * 用改完的材料清單檢查整張「半成品用半成品」的關係：不能繞圈，任何半成品往下都不能超過 MAX_PREP_DEPTH 層。
     * 新增時 selfId 是 null，用 -1 代表還沒存的這個半成品。
     */
    private void checkGraph(Long selfId, List<PrepLineRequest> lines) {
        long self = selfId == null ? -1L : selfId;
        Map<Long, Set<Long>> children = new HashMap<>();
        Map<Long, String> names = new HashMap<>();
        jdbc.query("SELECT prep_id, name FROM prep_item", (org.springframework.jdbc.core.RowCallbackHandler) r -> names.put(r.getLong(1), r.getString(2)));
        jdbc.query("SELECT prep_id, sub_prep_id FROM prep_item_ingredient WHERE sub_prep_id IS NOT NULL",
                (org.springframework.jdbc.core.RowCallbackHandler) r -> {
                    if (r.getLong(1) != self) children.computeIfAbsent(r.getLong(1), k -> new HashSet<>()).add(r.getLong(2));
                });
        Set<Long> mine = new HashSet<>();
        for (PrepLineRequest l : lines) if (l.subPrepId() != null) mine.add(l.subPrepId());
        children.put(self, mine);
        names.putIfAbsent(self, "這個半成品");

        Map<Long, Integer> depth = new HashMap<>();
        for (Long node : children.keySet()) depthOf(node, children, depth, new LinkedHashSet<>(), names);
        for (var e : depth.entrySet()) {
            if (e.getValue() > MAX_PREP_DEPTH) {
                throw ApiException.bad("半成品最多 " + MAX_PREP_DEPTH + " 層（半成品以半成品製作），「"
                        + names.getOrDefault(e.getKey(), "?") + "」將變為 " + e.getValue() + " 層");
            }
        }
    }

    private int depthOf(long node, Map<Long, Set<Long>> children, Map<Long, Integer> memo, LinkedHashSet<Long> path, Map<Long, String> names) {
        Integer known = memo.get(node);
        if (known != null) return known;
        if (!path.add(node)) {
            List<String> loop = new ArrayList<>();
            boolean on = false;
            for (Long p : path) { if (p == node) on = true; if (on) loop.add(names.getOrDefault(p, "?")); }
            loop.add(names.getOrDefault(node, "?"));
            throw ApiException.bad("半成品不可形成循環引用：" + String.join(" → ", loop));
        }
        int max = 0;
        for (Long c : children.getOrDefault(node, Set.of())) max = Math.max(max, depthOf(c, children, memo, path, names));
        path.remove(node);
        memo.put(node, max + 1);
        return max + 1;
    }

    private void writeLines(long prepId, List<PrepLineRequest> lines) {
        for (PrepLineRequest l : lines) {
            jdbc.update("INSERT INTO prep_item_ingredient (prep_id, inventory_id, sub_prep_id, qty, link) VALUES (?, ?, ?, ?, ?)",
                    prepId, l.inventoryId(), l.subPrepId(), l.qty(), bool(l.link(), true));
        }
    }

    private Map<Long, List<PrepLine>> allLines() {
        Map<Long, List<PrepLine>> map = new HashMap<>();
        jdbc.query("""
                SELECT x.prep_id, x.inventory_id, x.sub_prep_id, x.qty, x.link,
                       COALESCE(i.name, s.name) AS name, CASE WHEN x.inventory_id IS NOT NULL THEN i.base_unit ELSE '份' END AS unit
                FROM prep_item_ingredient x
                LEFT JOIN inventory i ON i.inventory_id = x.inventory_id
                LEFT JOIN prep_item s ON s.prep_id = x.sub_prep_id
                ORDER BY x.prep_id, x.line_id
                """, (org.springframework.jdbc.core.RowCallbackHandler) r -> map.computeIfAbsent(r.getLong("prep_id"), k -> new ArrayList<>())
                .add(new PrepLine((Long) r.getObject("inventory_id", Long.class), (Long) r.getObject("sub_prep_id", Long.class),
                        r.getString("name"), r.getString("unit"), r.getBigDecimal("qty"), r.getBoolean("link"))));
        return map;
    }

    private static PrepRow prepRow(java.sql.ResultSet r, List<PrepLine> lines) throws java.sql.SQLException {
        return new PrepRow(r.getLong("prep_id"), r.getString("name"), r.getString("category"), r.getString("unit_note"),
                r.getBigDecimal("unit_size"), r.getString("unit_size_unit"),
                r.getString("steps"), r.getBoolean("on_sale"), r.getBoolean("show_in_sale"), lines,
                r.getInt("used_preps"), r.getInt("used_recipes"), r.getInt("used_toppings"));
    }

    // ---------------- 共用 ----------------

    @Transactional(readOnly = true)
    public Categories categories() {
        return new Categories(
                jdbc.queryForList("SELECT DISTINCT category FROM inventory WHERE category IS NOT NULL ORDER BY category", String.class),
                jdbc.queryForList("SELECT DISTINCT category FROM prep_item WHERE category IS NOT NULL ORDER BY category", String.class));
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private static boolean bool(Boolean b, boolean fallback) { return b == null ? fallback : b; }

    /** 每單位大小的單位：g 或 ml，跟大小一起填或一起留空。 */
    static String sizeUnit(BigDecimal size, String unit) {
        String u = blank(unit);
        if (size == null && u == null) return null;
        if (size == null || u == null) throw ApiException.bad("每單位大小須填寫數值與單位（公克或毫升）");
        if (!u.equals("g") && !u.equals("ml")) throw ApiException.bad("每單位大小的單位僅限公克（g）或毫升（ml）");
        return u;
    }

    /** 使用中（TRUE）或封存（FALSE）：onSale、showInSale 任一是 FALSE 就是封存，兩個欄位存一樣的值。 */
    static boolean active(Boolean onSale, Boolean showInSale) { return bool(showInSale, true) && bool(onSale, true); }
}
