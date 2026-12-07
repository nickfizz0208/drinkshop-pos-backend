package com.example.drinkshop.service;

import com.example.drinkshop.dto.HqMenuDtos.*;
import com.example.drinkshop.dto.OrderRequests;
import com.example.drinkshop.exception.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * 總部加料主檔與點餐衝突規則（只限 HQ）。
 * 加料不提供刪除（訂單明細會指到它），不用了就封存；停售是各店在停售管理頁決定。
 * 衝突規則寫進 conflict_rule，點餐時前端 menu-rules.ts 先套、送單時 RuleService 再擋一次；
 * 這裡只寫 RuleService 一定看得懂的新格式，並先驗證，避免一條壞規則讓每一筆點餐都失敗。
 */
@Service
public class HqMenuService {
    static final Set<String> TYPES = Set.of("FORBID", "MUTEX", "MAX_COUNT", "AUTO_ADJUST");
    private static final Set<String> TEMP_ICE = names(OrderRequests.TempIce.values());
    private static final Set<String> SUGAR = names(OrderRequests.Sugar.values());

    private final JdbcTemplate jdbc;
    private final RuleService rules;
    private final ObjectMapper json;

    public HqMenuService(JdbcTemplate jdbc, RuleService rules, ObjectMapper json) {
        this.jdbc = jdbc;
        this.rules = rules;
        this.json = json;
    }

    // ---------------- 加料 ----------------

    private static final String TOPPING_SELECT = """
            SELECT t.topping_id, t.name, t.price, t.inventory_id, t.prep_id, COALESCE(i.name, p.name) AS material_name,
                   CASE WHEN t.prep_id IS NOT NULL THEN '份' ELSE i.base_unit END AS material_unit, t.material_qty, t.liquid_deduct,
                   t.max_qty, t.free, t.on_sale, t.show_in_sale
            FROM topping t
            LEFT JOIN inventory i ON i.inventory_id = t.inventory_id
            LEFT JOIN prep_item p ON p.prep_id = t.prep_id
            """;

    @Transactional(readOnly = true)
    public List<ToppingRow> toppings() {
        return jdbc.query(TOPPING_SELECT + " ORDER BY t.topping_id", (r, n) -> toppingRow(r));
    }

    @Transactional(readOnly = true)
    public ToppingRow topping(long id) {
        var rows = jdbc.query(TOPPING_SELECT + " WHERE t.topping_id = ?", (r, n) -> toppingRow(r), id);
        if (rows.isEmpty()) throw ApiException.missing("查無此加料");
        return rows.get(0);
    }

    @Transactional
    public ToppingRow createTopping(ToppingRequest req) {
        String name = req.name().trim();
        checkMaterial(req);
        if (count("SELECT COUNT(*) FROM topping WHERE name = ?", name) > 0) throw ApiException.conflict("加料名稱「" + name + "」已存在");
        boolean active = MaterialAdminService.active(req.onSale(), req.showInSale());
        try {
            jdbc.update("""
                    INSERT INTO topping (name, price, inventory_id, prep_id, material_qty, liquid_deduct, max_qty, free, on_sale, show_in_sale)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, name, req.price(), req.inventoryId(), req.prepId(), materialQty(req), liquidDeduct(req), req.maxQty(), Boolean.TRUE.equals(req.free()), active, active);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("加料名稱「" + name + "」已存在");
        }
        return topping(jdbc.queryForObject("SELECT topping_id FROM topping WHERE name = ?", Long.class, name));
    }

    @Transactional
    public ToppingRow updateTopping(long id, ToppingRequest req) {
        if (jdbc.queryForList("SELECT topping_id FROM topping WHERE topping_id = ? FOR UPDATE", id).isEmpty())
            throw ApiException.missing("查無此加料");
        String name = req.name().trim();
        checkMaterial(req);
        if (count("SELECT COUNT(*) FROM topping WHERE name = ? AND topping_id <> ?", name, id) > 0)
            throw ApiException.conflict("加料名稱「" + name + "」已存在");
        boolean active = MaterialAdminService.active(req.onSale(), req.showInSale());
        try {
            jdbc.update("""
                    UPDATE topping SET name = ?, price = ?, inventory_id = ?, prep_id = ?, material_qty = ?, liquid_deduct = ?, max_qty = ?, free = ?,
                           on_sale = ?, show_in_sale = ?
                    WHERE topping_id = ?
                    """, name, req.price(), req.inventoryId(), req.prepId(), materialQty(req), liquidDeduct(req), req.maxQty(), Boolean.TRUE.equals(req.free()), active, active, id);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("加料名稱「" + name + "」已存在");
        }
        return topping(id);
    }

    /** 每份用量：沒填就是 1（跟舊資料一樣）。 */
    private static java.math.BigDecimal materialQty(ToppingRequest req) {
        return req.materialQty() == null ? java.math.BigDecimal.ONE : req.materialQty();
    }

    /** 每份扣液體：沒填就是 0（不扣）。 */
    private static java.math.BigDecimal liquidDeduct(ToppingRequest req) {
        return req.liquidDeduct() == null ? java.math.BigDecimal.ZERO : req.liquidDeduct();
    }

    /** 用料：原料、半成品擇一，而且要存在。 */
    private void checkMaterial(ToppingRequest req) {
        if ((req.inventoryId() == null) == (req.prepId() == null)) throw ApiException.bad("請選擇一項原料或半成品作為用料");
        if (req.inventoryId() != null && count("SELECT COUNT(*) FROM inventory WHERE inventory_id = ?", req.inventoryId()) == 0)
            throw ApiException.bad("查無所選原料");
        if (req.prepId() != null && count("SELECT COUNT(*) FROM prep_item WHERE prep_id = ?", req.prepId()) == 0)
            throw ApiException.bad("查無所選半成品");
    }

    private static ToppingRow toppingRow(java.sql.ResultSet r) throws java.sql.SQLException {
        long inv = r.getLong("inventory_id");
        Long inventoryId = r.wasNull() ? null : inv;
        long prep = r.getLong("prep_id");
        Long prepId = r.wasNull() ? null : prep;
        return new ToppingRow(r.getLong("topping_id"), r.getString("name"), r.getBigDecimal("price"), inventoryId, prepId,
                r.getString("material_name"), r.getString("material_unit"), r.getBigDecimal("material_qty"), r.getBigDecimal("liquid_deduct"), r.getInt("max_qty"), r.getBoolean("free"), r.getBoolean("on_sale"), r.getBoolean("show_in_sale"));
    }

    // ---------------- 飲品使用中／封存 ----------------

    /** 跟原料、半成品一樣：使用中＝on_sale、show_in_sale 都 TRUE；封存＝都 FALSE。各店的停售、售完另外存在 store_product。 */
    @Transactional
    public ProductStateRow setProductActive(long productId, boolean active) {
        if (jdbc.update("UPDATE product SET on_sale = ?, show_in_sale = ? WHERE product_id = ?", active, active, productId) == 0)
            throw ApiException.missing("查無此飲品");
        return new ProductStateRow(productId, !active);
    }

    // ---------------- 飲品售價 ----------------

    @Transactional(readOnly = true)
    public ProductPricesRow productPrices(long productId) {
        var rows = jdbc.queryForList("SELECT product_id, name, kind, price_m, price_l, price_bottle, main FROM product WHERE product_id = ?", productId);
        if (rows.isEmpty()) throw ApiException.missing("查無此飲品");
        var r = rows.getFirst();
        Object main = r.get("main");
        return new ProductPricesRow(productId, (String) r.get("name"), String.valueOf(r.get("kind")),
            price(r.get("price_m")), price(r.get("price_l")), price(r.get("price_bottle")),
            main instanceof Boolean bool ? bool : main instanceof Number n && n.intValue() != 0);
    }

    // ---------------- 客製選項（041、075） ----------------

    @Transactional(readOnly = true)
    public List<OptionRow> options() {
        return jdbc.query("SELECT * FROM custom_option ORDER BY sort_order, option_id", (r, n) -> {
            String sizes = r.getString("sizes");
            return new OptionRow(r.getLong("option_id"), r.getString("name"),
                r.getBigDecimal("price_delta").stripTrailingZeros().setScale(0, java.math.RoundingMode.HALF_UP),
                r.getInt("max_qty"), sizes == null || sizes.isBlank() ? List.of() : List.of(sizes.split(",")),
                r.getString("option_group"), r.getInt("sort_order"), r.getBoolean("active"));
        });
    }

    @Transactional
    public OptionRow createOption(OptionRequest req) {
        String name = req.name().trim();
        if (jdbc.queryForObject("SELECT COUNT(*) FROM custom_option WHERE name = ?", Integer.class, name) > 0)
            throw ApiException.conflict("客製選項名稱「" + name + "」已存在");
        Integer max = jdbc.queryForObject("SELECT COALESCE(MAX(sort_order), 0) FROM custom_option", Integer.class);
        jdbc.update("INSERT INTO custom_option (name, max_qty, sort_order, active, price_delta, sizes, option_group) VALUES (?, ?, ?, ?, ?, ?, ?)",
            name, req.maxQty(), req.sortOrder() != null ? req.sortOrder() : (max == null ? 0 : max) + 1,
            req.active() == null || req.active(), req.priceDelta(), sizes(req.sizes()), group(req.group()));
        long id = jdbc.queryForObject("SELECT option_id FROM custom_option WHERE name = ?", Long.class, name);
        return option(id);
    }

    @Transactional
    public OptionRow updateOption(long optionId, OptionRequest req) {
        var old = option(optionId);
        String name = req.name().trim();
        if (jdbc.queryForObject("SELECT COUNT(*) FROM custom_option WHERE name = ? AND option_id <> ?", Integer.class, name, optionId) > 0)
            throw ApiException.conflict("客製選項名稱「" + name + "」已存在");
        // 改價格差只影響之後的新訂單（舊訂單存了當時的 price_at_order）
        jdbc.update("UPDATE custom_option SET name = ?, max_qty = ?, sort_order = ?, active = ?, price_delta = ?, sizes = ?, option_group = ? WHERE option_id = ?",
            name, req.maxQty(), req.sortOrder() != null ? req.sortOrder() : old.sortOrder(),
            req.active() == null ? old.active() : req.active(), req.priceDelta(), sizes(req.sizes()), group(req.group()), optionId);
        return option(optionId);
    }

    private OptionRow option(long optionId) {
        return options().stream().filter(o -> o.optionId() == optionId).findFirst()
            .orElseThrow(() -> ApiException.missing("查無此客製選項"));
    }
    /** 容量照 M、L、BOTTLE 的順序存成逗號分隔；全選或沒選都存 NULL（＝都能選）。 */
    private static String sizes(List<String> sizes) {
        if (sizes == null) return null;
        var picked = java.util.stream.Stream.of("M", "L", "BOTTLE").filter(sizes::contains).toList();
        return picked.isEmpty() || picked.size() == 3 ? null : String.join(",", picked);
    }
    private static String group(String group) { return group == null || group.isBlank() ? null : group.trim(); }

    /** 分類主打（046）：設定這杯飲品可不可以當組合底。 */
    @Transactional
    public ProductPricesRow setProductMain(long productId, ProductMain request) {
        if (jdbc.update("UPDATE product SET main = ? WHERE product_id = ?", request.main(), productId) == 0)
            throw ApiException.missing("查無此飲品");
        return productPrices(productId);
    }

    /** 改售價：只影響之後的新訂單（舊訂單存的是當時的售價）。三個都空＝這杯飲品沒有任何容量可以賣，擋下。 */
    @Transactional
    public ProductPricesRow setProductPrices(long productId, ProductPrices request) {
        if (request.priceM() == null && request.priceL() == null && request.priceBottle() == null)
            throw ApiException.bad("至少須設定一種容量的售價（中杯、大杯或瓶裝）");
        // 非飲料商品（073）：購物袋依限塑規定不得免費提供，售價至少 1 元
        var kind = jdbc.queryForList("SELECT kind FROM product WHERE product_id = ?", String.class, productId);
        if (!kind.isEmpty() && "GOODS".equals(kind.getFirst())) {
            for (var p : new java.math.BigDecimal[]{request.priceM(), request.priceL(), request.priceBottle()})
                if (p != null && p.signum() <= 0) throw ApiException.bad("商品（例如購物袋）不得免費提供，售價至少 1 元");
        }
        if (jdbc.update("UPDATE product SET price_m = ?, price_l = ?, price_bottle = ? WHERE product_id = ?",
                request.priceM(), request.priceL(), request.priceBottle(), productId) == 0)
            throw ApiException.missing("查無此飲品");
        return productPrices(productId);
    }

    /** 資料庫的 DECIMAL(10,2) 轉成整數元顯示（150.00 → 150）；空的照舊是 null。 */
    private static java.math.BigDecimal price(Object value) {
        if (value == null) return null;
        return new java.math.BigDecimal(value.toString()).stripTrailingZeros().setScale(0, java.math.RoundingMode.HALF_UP);
    }

    // ---------------- 冰量表（060） ----------------

    private static final java.math.BigDecimal MAX_LIQUID = new java.math.BigDecimal("99999999.999");

    @Transactional(readOnly = true)
    public LiquidSettings liquidSettings() {
        Map<String, java.math.BigDecimal> amounts = new LinkedHashMap<>();
        for (var r : jdbc.queryForList("SELECT setting_key, amount FROM liquid_setting")) {
            String key = r.get("setting_key").toString();
            if (TEMP_ICE.contains(key)) amounts.put(key, (java.math.BigDecimal) r.get("amount"));
        }
        return new LiquidSettings(amounts);
    }

    /** 整張表換掉：沒給或 null 的冰量刪掉（回到照配方份數）。 */
    @Transactional
    public LiquidSettings saveLiquidSettings(LiquidSettings req) {
        Map<String, java.math.BigDecimal> amounts = req.amounts() == null ? Map.of() : req.amounts();
        for (var e : amounts.entrySet()) {
            if (!TEMP_ICE.contains(e.getKey())) throw ApiException.bad("不支援的溫度冰量：" + e.getKey());
            checkAmount(e.getValue(), "液體總量");
        }
        jdbc.update("DELETE FROM liquid_setting");
        for (var e : amounts.entrySet())
            if (e.getValue() != null) jdbc.update("INSERT INTO liquid_setting (setting_key, amount) VALUES (?, ?)", e.getKey(), e.getValue());
        return liquidSettings();
    }

    private static void checkAmount(java.math.BigDecimal v, String label) {
        if (v == null) return;
        if (v.signum() < 0) throw ApiException.bad(label + "不可為負數");
        if (v.stripTrailingZeros().scale() > 3) throw ApiException.bad(label + "最多小數 3 位");
        if (v.compareTo(MAX_LIQUID) > 0) throw ApiException.bad(label + "超出上限");
    }

    /** 設定一杯飲品哪些配方材料隨冰量：清單裡的設成 TRUE，其他的設成 FALSE。清單裡的材料要在這杯的配方裡。 */
    @Transactional
    public void setProductLiquid(long productId, ProductLiquid req) {
        if (count("SELECT COUNT(*) FROM product WHERE product_id = ?", productId) == 0) throw ApiException.missing("查無此飲品");
        jdbc.update("UPDATE product_recipe SET liquid = FALSE WHERE product_id = ?", productId);
        for (var line : req.materials()) {
            String column = switch (line.kind()) {
                case "PREP" -> "prep_id";
                case "INVENTORY" -> "inventory_id";
                default -> throw ApiException.bad("不支援的材料種類");
            };
            if (jdbc.update("UPDATE product_recipe SET liquid = TRUE WHERE product_id = ? AND " + column + " = ?", productId, line.id()) == 0)
                throw ApiException.bad("隨冰量材料不在此飲品的配方中");
        }
    }

    // ---------------- 衝突規則 ----------------

    @Transactional(readOnly = true)
    public RuleList ruleList() {
        List<RuleRow> list = jdbc.query("SELECT * FROM conflict_rule ORDER BY rule_id", (r, n) -> ruleRow(
                r.getLong("rule_id"), r.getString("rule_type"), r.getObject("condition_json"), r.getObject("action_json"),
                r.getString("message"), r.getBoolean("enabled")));
        List<Option> toppings = jdbc.query("SELECT topping_id, name FROM topping ORDER BY topping_id",
                (r, n) -> new Option(r.getLong(1), r.getString(2)));
        return new RuleList(list, productCategories(), toppings);
    }

    @Transactional
    public RuleRow createRule(RuleRequest req) {
        Built b = build(req);
        jdbc.update("INSERT INTO conflict_rule (rule_type, condition_json, action_json, message, enabled) VALUES (?, ?, ?, ?, ?)",
                b.type, b.condition, b.action, req.message().trim(), req.enabled() == null || req.enabled());
        Long id = jdbc.queryForObject("SELECT MAX(rule_id) FROM conflict_rule", Long.class);
        return rule(id);
    }

    @Transactional
    public RuleRow updateRule(long id, RuleRequest req) {
        lockRule(id);
        Built b = build(req);
        jdbc.update("UPDATE conflict_rule SET rule_type = ?, condition_json = ?, action_json = ?, message = ?, enabled = ? WHERE rule_id = ?",
                b.type, b.condition, b.action, req.message().trim(), req.enabled() == null || req.enabled(), id);
        return rule(id);
    }

    @Transactional
    public RuleRow setRuleEnabled(long id, boolean enabled) {
        lockRule(id);
        jdbc.update("UPDATE conflict_rule SET enabled = ? WHERE rule_id = ?", enabled, id);
        return rule(id);
    }

    /** 規則沒有被別的資料指到，可以真的刪掉。 */
    @Transactional
    public void deleteRule(long id) {
        lockRule(id);
        jdbc.update("DELETE FROM conflict_rule WHERE rule_id = ?", id);
    }

    private RuleRow rule(long id) {
        var rows = jdbc.query("SELECT * FROM conflict_rule WHERE rule_id = ?", (r, n) -> ruleRow(
                r.getLong("rule_id"), r.getString("rule_type"), r.getObject("condition_json"), r.getObject("action_json"),
                r.getString("message"), r.getBoolean("enabled")), id);
        if (rows.isEmpty()) throw ApiException.missing("查無此規則");
        return rows.get(0);
    }

    private void lockRule(long id) {
        if (jdbc.queryForList("SELECT rule_id FROM conflict_rule WHERE rule_id = ? FOR UPDATE", id).isEmpty())
            throw ApiException.missing("查無此規則");
    }

    private record Built(String type, String condition, String action) { }

    /** 把表單欄位組成 RuleService 看得懂的 JSON；格式或內容不對就擋下來。 */
    private Built build(RuleRequest req) {
        String type = req.type().trim();
        if (!TYPES.contains(type)) throw ApiException.bad("不支援的規則類型");

        ObjectNode condition = json.createObjectNode();
        String category = req.category() == null || req.category().isBlank() ? null : req.category().trim();
        if (category != null) {
            if (!productCategories().contains(category)) throw ApiException.bad("查無飲品分類「" + category + "」");
            condition.put("category", category);
        }
        List<String> temps = req.tempIceIn() == null ? List.of() : req.tempIceIn().stream().map(String::trim).distinct().toList();
        for (String t : temps) if (!TEMP_ICE.contains(t)) throw ApiException.bad("不支援的溫度冰量：" + t);
        if (!temps.isEmpty()) condition.putArray("tempIceIn").addAll(temps.stream().map(json.getNodeFactory()::textNode).toList());
        if (condition.isEmpty()) condition.put("always", true);

        ObjectNode action = json.createObjectNode();
        List<Long> toppings = req.toppingIds() == null ? List.of() : req.toppingIds().stream().distinct().toList();
        switch (type) {
            case "FORBID" -> {
                if (toppings.isEmpty()) throw ApiException.bad("請選擇禁止加入的加料");
                checkToppings(toppings);
                toppings.forEach(action.putArray("forbidToppingIds")::add);
            }
            case "MUTEX" -> {
                if (toppings.size() < 2) throw ApiException.bad("互斥規則至少須選擇 2 種加料");
                checkToppings(toppings);
                toppings.forEach(action.putArray("toppingIds")::add);
            }
            case "MAX_COUNT" -> {
                Integer max = req.maxDistinct();
                if (max == null || max < 1 || max > OrderRequests.MAX_TOPPINGS_PER_CUP)
                    throw ApiException.bad("加料種類上限須為 1 至 " + OrderRequests.MAX_TOPPINGS_PER_CUP);
                action.put("field", "toppingIds");
                action.put("maxDistinct", max);
            }
            case "AUTO_ADJUST" -> {
                String temp = blank(req.setTempIce()), sugar = blank(req.setSugar());
                if (temp == null && sugar == null) throw ApiException.bad("請選擇要固定的溫度冰量或甜度");
                if (temp != null && !TEMP_ICE.contains(temp)) throw ApiException.bad("不支援的溫度冰量：" + temp);
                if (sugar != null && !SUGAR.contains(sugar)) throw ApiException.bad("不支援的甜度：" + sugar);
                if (temp != null && !temps.isEmpty() && !temps.contains(temp))
                    throw ApiException.bad("固定的溫度冰量不在套用條件內，套用後將不符合條件，請重新選擇");
                ObjectNode set = action.putObject("set");
                var lock = action.putArray("lockFields");
                if (temp != null) { set.put("tempIce", temp); lock.add("tempIce"); }
                if (sugar != null) { set.put("sugar", sugar); lock.add("sugar"); }
            }
            default -> throw ApiException.bad("不支援的規則類型");
        }
        return new Built(type, rules.write(condition), rules.write(action));
    }

    private void checkToppings(List<Long> ids) {
        for (Long id : ids)
            if (count("SELECT COUNT(*) FROM topping WHERE topping_id = ?", id) == 0) throw ApiException.bad("查無所選加料");
    }

    /** 讀出規則；能用表單表示的拆成欄位，舊格式（手寫 SQL 的寫法）標成不能編輯，附上原始內容。 */
    private RuleRow ruleRow(long id, String type, Object conditionValue, Object actionValue, String message, boolean enabled) {
        JsonNode condition, action;
        try {
            condition = rules.parse(conditionValue);
            action = rules.parse(actionValue);
        } catch (ApiException e) {
            return new RuleRow(id, type, null, List.of(), List.of(), null, null, null, message, enabled, false, "（規則內容格式錯誤）");
        }
        String category = null;
        List<String> temps = new ArrayList<>();
        boolean ok = condition.isObject() && !condition.isEmpty();
        for (var it = condition.fields(); ok && it.hasNext(); ) {
            var f = it.next();
            switch (f.getKey()) {
                case "always" -> ok = f.getValue().asBoolean();
                case "category" -> category = f.getValue().asText();
                case "tempIceIn" -> {
                    ok = f.getValue().isArray();
                    for (var v : f.getValue()) { ok &= TEMP_ICE.contains(v.asText()); temps.add(v.asText()); }
                }
                default -> ok = false;
            }
        }
        List<Long> toppings = new ArrayList<>();
        Integer max = null;
        String setTemp = null, setSugar = null;
        if (ok) switch (type) {
            case "FORBID", "MUTEX" -> {
                String key = type.equals("FORBID") ? "forbidToppingIds" : "toppingIds";
                ok = action.size() == 1 && action.path(key).isArray();
                for (var v : action.path(key)) { ok &= v.canConvertToLong(); toppings.add(v.asLong()); }
            }
            case "MAX_COUNT" -> {
                ok = action.size() == 2 && "toppingIds".equals(action.path("field").asText()) && action.path("maxDistinct").canConvertToInt();
                if (ok) max = action.get("maxDistinct").asInt();
            }
            case "AUTO_ADJUST" -> {
                JsonNode set = action.path("set");
                ok = set.isObject() && !set.isEmpty();
                for (var it = set.fields(); ok && it.hasNext(); ) {
                    var f = it.next();
                    switch (f.getKey()) {
                        case "tempIce" -> { setTemp = f.getValue().asText(); ok = TEMP_ICE.contains(setTemp); }
                        case "sugar" -> { setSugar = f.getValue().asText(); ok = SUGAR.contains(setSugar); }
                        default -> ok = false;
                    }
                }
                for (var it = action.fieldNames(); ok && it.hasNext(); ) { String k = it.next(); ok = k.equals("set") || k.equals("lockFields"); }
            }
            default -> ok = false;
        }
        if (!ok) return new RuleRow(id, type, null, List.of(), List.of(), null, null, null, message, enabled, false,
                "條件 " + condition + "，動作 " + action);
        return new RuleRow(id, type, category, temps, toppings, max, setTemp, setSugar, message, enabled, true, null);
    }

    private List<String> productCategories() {
        return jdbc.queryForList("SELECT DISTINCT category FROM product WHERE category IS NOT NULL ORDER BY category", String.class);
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private static Set<String> names(Enum<?>[] values) {
        Set<String> set = new HashSet<>();
        for (Enum<?> v : values) set.add(v.name());
        return Set.copyOf(set);
    }
}
