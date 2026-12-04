package com.example.drinkshop.repository;

import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import java.util.*;

/**
 * 資料庫存取層：JdbcTemplate 執行 SQL，結果以 Map 的欄位名稱取值。
 * 這版使用 Spring JDBC，沒有 JPA Entity 自動建表；規則與交易流程在 Service。
 * SQL 的 ? 配合 args 傳值，不把使用者輸入直接拼入 SQL。
 */
@Repository
public class PosRepository {
    private final JdbcTemplate jdbc;
    public PosRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    /** 讀發票的品項快照（072）用。 */
    @org.springframework.beans.factory.annotation.Autowired
    private com.fasterxml.jackson.databind.ObjectMapper json;

    // rows 查多筆；one 查一筆且找不到就回 404；update 用於新增／修改／刪除。
    public List<Map<String,Object>> rows(String sql, Object... args) { return jdbc.queryForList(sql, args); }
    public Map<String,Object> one(String sql, Object... args) {
        var rows = rows(sql, args);
        if (rows.isEmpty()) throw ApiException.missing("找不到指定資料");
        return rows.getFirst();
    }
    public int update(String sql, Object... args) { return jdbc.update(sql, args); }
    // 新增資料後取回資料庫自動編號，供訂單明細與加料建立關聯。
    public long insert(String keyColumn, String sql, Object... args) {
        var holder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, new String[]{keyColumn});
            for (int i=0; i<args.length; i++) statement.setObject(i+1, args[i]);
            return statement;
        }, holder);
        return Objects.requireNonNull(holder.getKey()).longValue();
    }
    public Optional<Staff> staff(String username) {
        return jdbc.query("SELECT * FROM staff_account WHERE username=?", (r,n) ->
            new Staff(r.getLong("staff_id"),r.getString("username"),r.getString("password_hash"),
                r.getString("name"),r.getString("level"),r.getString("pin_hash"),r.getBoolean("active"),
                (Long) r.getObject("store_id", Long.class)), username)
            .stream().findFirst();
    }
    public Map<String,Object> product(long id) { return one("SELECT * FROM product WHERE product_id=?", id); }
    public Map<String,Object> topping(long id) { return one("SELECT * FROM topping WHERE topping_id=?", id); }
    public List<Map<String,Object>> rules() { return rows("SELECT * FROM conflict_rule WHERE enabled=TRUE ORDER BY rule_id"); }
    public Map<String,Object> order(long id) { return one("SELECT * FROM pos_order WHERE order_id=?", id); }
    public List<Map<String,Object>> items(long orderId) {
        // kind（073）：DRINK 飲料、GOODS 非飲料商品（購物袋等）；舊資料、已刪除的商品當作飲料
        return rows("SELECT oi.*, COALESCE((SELECT p.kind FROM product p WHERE p.product_id=oi.product_id),'DRINK') AS kind"
            + " FROM order_item oi WHERE oi.order_id=? ORDER BY oi.item_id", orderId);
    }
    // 組成「訂單主檔 → 多筆明細 → 每筆多種加料」；移除內部快照與檔案路徑。
    public Map<String,Object> detail(long id) {
        var order = new LinkedHashMap<>(order(id));
        order.remove("request_hash");
        // 收銀員（070）的名字
        Object cashier = order.get("cashier_staff_id");
        order.put("cashier_name", cashier == null ? null
            : jdbc.queryForList("SELECT name FROM staff_account WHERE staff_id=?", String.class, ((Number) cashier).longValue()).stream().findFirst().orElse(null));
        var items = items(id);
        for (var item : items) {
            item.remove("deducted_inventory_json");
            item.remove("photo_path");
            item.put("photo_url", hasPhoto(id, number(item,"item_id"))
                ? "/api/orders/"+id+"/items/"+item.get("item_id")+"/photo" : null);
            item.put("toppings", rows("SELECT order_topping_id,topping_id,topping_name,qty,free_qty,price_at_order FROM order_item_topping WHERE item_id=? ORDER BY topping_id",item.get("item_id")));
            item.put("options", rows("SELECT order_option_id,option_id,option_name,qty FROM order_item_option WHERE item_id=? ORDER BY order_option_id",item.get("item_id")));
        }
        order.put("items", items);
        // 模擬電子發票（072）：這張訂單所有的發票，新的在前；第一張 status＝ISSUED 的就是目前有效的那張
        var invoices = rows("SELECT * FROM invoice WHERE order_id=? ORDER BY invoice_id DESC", id);
        for (var invoice : invoices) invoice.put("items_json", readJson(invoice.get("items_json")));
        order.put("invoices", invoices);
        return order;
    }
    /** JSON 欄位：驅動可能回字串或位元組，H2 可能外面再包一層字串（同 RuleService.parse）。 */
    private Object readJson(Object value) {
        if (value == null) return null;
        try {
            String text = value instanceof byte[] bytes ? new String(bytes, java.nio.charset.StandardCharsets.UTF_8) : value.toString();
            var node = json.readTree(text);
            return node.isTextual() ? json.readTree(node.asText()) : node;
        } catch (Exception ex) { throw ApiException.conflict("資料庫中的發票品項格式錯誤"); }
    }
    /**
     * 製作區畫面（071）：這間店這一天最近 limit 張訂單，每張帶明細、加料、客製選項。
     * 不用 detail() 一張一張查：固定 4 次查詢，平板每幾秒重抓一次也不會拖慢資料庫。
     */
    public List<Map<String,Object>> board(long storeId, java.time.LocalDate date, int limit) {
        var orders = rows("""
            SELECT order_id,pickup_no,source,status,payment_status,note,created_at,updated_at
            FROM pos_order WHERE store_id=? AND business_date=? ORDER BY order_id DESC LIMIT ?
            """, storeId, date, limit);
        if (orders.isEmpty()) return orders;
        var ids = orders.stream().map(o -> o.get("order_id")).toList();
        String in = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        // 製作區只看飲料：非飲料商品（073，購物袋等）不列
        var items = rows("SELECT item_id,order_id,product_name,size,temp_ice,sugar,qty,status,note FROM order_item WHERE order_id IN ("+in+")"
            + " AND NOT EXISTS (SELECT 1 FROM product kp WHERE kp.product_id = order_item.product_id AND kp.kind = 'GOODS') ORDER BY item_id", ids.toArray());
        var toppings = rows("""
            SELECT t.item_id,t.topping_name,t.qty FROM order_item_topping t JOIN order_item i ON i.item_id=t.item_id
            WHERE i.order_id IN (%s) ORDER BY t.topping_id
            """.formatted(in), ids.toArray());
        var options = rows("""
            SELECT o.item_id,o.option_name,o.qty FROM order_item_option o JOIN order_item i ON i.item_id=o.item_id
            WHERE i.order_id IN (%s) ORDER BY o.order_option_id
            """.formatted(in), ids.toArray());
        // 各表的編號欄位型別可能不同（Integer／Long），一律轉成 long 當鍵才對得上
        var itemsByOrder = new LinkedHashMap<Long, List<Map<String,Object>>>();
        var byItem = new LinkedHashMap<Long, Map<String,Object>>();
        for (var item : items) {
            item.put("toppings", new java.util.ArrayList<Map<String,Object>>());
            item.put("options", new java.util.ArrayList<Map<String,Object>>());
            byItem.put(number(item,"item_id"), item);
            itemsByOrder.computeIfAbsent(number(item,"order_id"), k -> new java.util.ArrayList<>()).add(item);
        }
        for (var t : toppings) addTo(byItem.get(number(t,"item_id")), "toppings", t);
        for (var o : options) addTo(byItem.get(number(o,"item_id")), "options", o);
        for (var order : orders) order.put("items", itemsByOrder.getOrDefault(number(order,"order_id"), List.of()));
        return orders;
    }
    @SuppressWarnings("unchecked")
    private static void addTo(Map<String,Object> item, String key, Map<String,Object> row) {
        if (item == null) return;
        row.remove("item_id");
        ((List<Map<String,Object>>) item.get(key)).add(row);
    }
    public boolean hasPhoto(long orderId, long itemId) {
        return one("SELECT photo_path FROM order_item WHERE order_id=? AND item_id=?", orderId,itemId).get("photo_path") != null;
    }
    public static long number(Map<String,Object> row, String key) { return ((Number)row.get(key)).longValue(); }
    public static int integer(Map<String,Object> row, String key) { return ((Number)row.get(key)).intValue(); }
    public static boolean flag(Map<String,Object> row, String key) {
        Object v=row.get(key); return Boolean.TRUE.equals(v) || (v instanceof Number n && n.intValue()!=0);
    }
}
