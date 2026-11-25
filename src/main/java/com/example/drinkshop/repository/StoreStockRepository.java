package com.example.drinkshop.repository;

import com.example.drinkshop.entity.Inventory;
import com.example.drinkshop.exception.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 各店的原料庫存（052，store_inventory）：帳面數量、安全庫存、最近一次盤點回報。
 * 原料主檔（名稱、單位、成本、分類）是總部統一的；這張表沒有資料列的原料＝這間店帳面 0、安全庫存 0。
 */
@Repository
public class StoreStockRepository {
    /** 一間店一項原料的庫存。 */
    public record Stock(BigDecimal bookQty, BigDecimal safetyStock, BigDecimal reportedQty, Long reportedBy,
                        LocalDateTime reportedAt) {
        static final Stock EMPTY = new Stock(BigDecimal.ZERO, BigDecimal.ZERO, null, null, null);
    }

    /** 給 SQL 用：LEFT JOIN 這間店的庫存，別名 si；第一個 ? 是 store_id。原料別名必須是 i。 */
    public static final String JOIN = " LEFT JOIN store_inventory si ON si.inventory_id = i.inventory_id AND si.store_id = ? ";

    private final JdbcTemplate jdbc;
    public StoreStockRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Map<Long, Stock> all(long storeId) {
        var map = new HashMap<Long, Stock>();
        jdbc.query("SELECT * FROM store_inventory WHERE store_id=?", rs -> { map.put(rs.getLong("inventory_id"), row(rs)); }, storeId);
        return map;
    }

    public Stock get(long storeId, long inventoryId) {
        var list = jdbc.query("SELECT * FROM store_inventory WHERE store_id=? AND inventory_id=?", (rs, n) -> row(rs), storeId, inventoryId);
        return list.isEmpty() ? Stock.EMPTY : list.getFirst();
    }

    /** 鎖住這間店這項原料的庫存（沒有資料列就先建一列）；找不到原料 → 404。 */
    public Stock lock(long storeId, long inventoryId) {
        jdbc.update("""
            INSERT INTO store_inventory (store_id, inventory_id)
            SELECT s.store_id, i.inventory_id FROM store s JOIN inventory i ON i.inventory_id = ?
             WHERE s.store_id = ? AND NOT EXISTS
               (SELECT 1 FROM store_inventory x WHERE x.store_id = s.store_id AND x.inventory_id = i.inventory_id)
            """, inventoryId, storeId);
        var list = jdbc.query("SELECT * FROM store_inventory WHERE store_id=? AND inventory_id=? FOR UPDATE",
            (rs, n) -> row(rs), storeId, inventoryId);
        if (list.isEmpty()) throw ApiException.missing("查無指定原料");
        return list.getFirst();
    }

    /** 改帳面數量；呼叫前先 lock。 */
    public void setBookQty(long storeId, long inventoryId, BigDecimal qty) {
        jdbc.update("UPDATE store_inventory SET book_qty=? WHERE store_id=? AND inventory_id=?", qty, storeId, inventoryId);
    }

    /** 記下最近一次盤點回報；呼叫前先 lock。 */
    public void setReported(long storeId, long inventoryId, BigDecimal qty, Long by, LocalDateTime at) {
        jdbc.update("UPDATE store_inventory SET reported_qty=?, reported_by=?, reported_at=? WHERE store_id=? AND inventory_id=?",
            qty, by, at, storeId, inventoryId);
    }

    /** 把這間店的庫存填進原料實體（實體上的庫存欄位不寫回資料庫）。 */
    public Inventory fill(long storeId, Inventory inventory) {
        return fill(inventory, get(storeId, inventory.getInventoryId()));
    }

    public List<Inventory> fill(long storeId, List<Inventory> inventories) {
        var stock = all(storeId);
        for (var inventory : inventories) fill(inventory, stock.getOrDefault(inventory.getInventoryId(), Stock.EMPTY));
        return inventories;
    }

    private static Inventory fill(Inventory inventory, Stock stock) {
        inventory.setBookQty(stock.bookQty());
        inventory.setSafetyStock(stock.safetyStock());
        inventory.setReportedQty(stock.reportedQty());
        inventory.setReportedBy(stock.reportedBy());
        inventory.setReportedAt(stock.reportedAt());
        return inventory;
    }

    private static Stock row(ResultSet rs) throws SQLException {
        var at = rs.getTimestamp("reported_at");
        return new Stock(rs.getBigDecimal("book_qty"), rs.getBigDecimal("safety_stock"), rs.getBigDecimal("reported_qty"),
            (Long) rs.getObject("reported_by", Long.class), at == null ? null : at.toLocalDateTime());
    }
}
