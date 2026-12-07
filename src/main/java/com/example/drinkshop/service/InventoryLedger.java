package com.example.drinkshop.service;

import com.example.drinkshop.repository.StoreStockRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 即時帳面（068）：所有會改這間店帳面（store_inventory.book_qty）的動作都走這裡，
 * 鎖住那一列、改帳面、寫一筆 inventory_movement（變動前後、類型、來源單號、誰、什麼時候）。
 * - 取料扣、取料作廢加回、進貨收貨照實收數加、盤點校正成實點、手動校正／扣除。
 *   報廢只有勾「從倉庫拿」的才扣（074）；已經取料拿出來的報廢不扣（取料時扣過了）。
 * - 帳面可以扣成負數（實際拿的比帳面多＝帳面不足），不擋第一線；店長補收貨或盤點後會恢復。
 * - 一定要在呼叫端的交易裡用；同一筆交易要改好幾項時，請依原料編號由小到大呼叫，避免死結。
 */
@Service
public class InventoryLedger {
    public enum Type {
        WITHDRAW("取料"), WITHDRAW_VOID("取料作廢"), PURCHASE_RECEIVE("進貨收貨"),
        COUNT("盤點校正"), MANUAL_SET("手動校正"), MANUAL_DEDUCT("手動扣除"), WASTAGE("報廢（倉庫）");
        public final String label;
        Type(String label) { this.label = label; }
    }

    /** 一筆帳面異動（給店長看）。 */
    public record Movement(long movementId, long inventoryId, String inventoryName, String baseUnit, String packUnit,
                           BigDecimal perPack, String type, String typeLabel, BigDecimal qtyChange, BigDecimal bookBefore,
                           BigDecimal bookAfter, Long refId, String staffName, String at, String note) {}

    /** 一次最多回傳幾筆（全店查一整季可能很多）。 */
    public static final int MAX_ROWS = 1000;
    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JdbcTemplate jdbc;
    private final StoreStockRepository stock;
    private final Clock clock;

    public InventoryLedger(JdbcTemplate jdbc, StoreStockRepository stock, Clock clock) {
        this.jdbc = jdbc; this.stock = stock; this.clock = clock;
    }

    /** 帳面加減 change（負數＝扣），可以扣成負數。回傳異動後的帳面。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public BigDecimal adjust(long store, long inventoryId, BigDecimal change, Type type, Long refId, long staffId, String note) {
        BigDecimal before = stock.lock(store, inventoryId).bookQty();
        return write(store, inventoryId, before, before.add(change), type, refId, staffId, note);
    }

    /** 帳面直接校正成 target（盤點、手動校正）。回傳異動後的帳面。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public BigDecimal set(long store, long inventoryId, BigDecimal target, Type type, Long refId, long staffId, String note) {
        BigDecimal before = stock.lock(store, inventoryId).bookQty();
        return write(store, inventoryId, before, target, type, refId, staffId, note);
    }

    /** 這間店在期間內的帳面異動，新的在前；inventoryId、type 是 null 就不篩。最多 MAX_ROWS 筆。 */
    @Transactional(readOnly = true)
    public List<Movement> history(long store, Long inventoryId, Type type, LocalDate from, LocalDate to) {
        var args = new java.util.ArrayList<Object>(List.of(store, Timestamp.valueOf(from.atStartOfDay()), Timestamp.valueOf(to.plusDays(1).atStartOfDay())));
        String where = "";
        if (inventoryId != null) { where += " AND m.inventory_id = ?"; args.add(inventoryId); }
        if (type != null) { where += " AND m.movement_type = ?"; args.add(type.name()); }
        return jdbc.query("""
                SELECT m.*, s.name AS staff_name, i.name AS inventory_name, i.base_unit, i.pack_unit, i.per_pack
                FROM inventory_movement m
                JOIN staff_account s ON s.staff_id = m.staff_id
                JOIN inventory i ON i.inventory_id = m.inventory_id
                WHERE m.store_id = ? AND m.created_at >= ? AND m.created_at < ?""" + where + """

                ORDER BY m.created_at DESC, m.movement_id DESC""" + " LIMIT " + MAX_ROWS, (rs, n) -> {
            String t = rs.getString("movement_type");
            return new Movement(rs.getLong("movement_id"), rs.getLong("inventory_id"), rs.getString("inventory_name"),
                    rs.getString("base_unit"), rs.getString("pack_unit"), rs.getBigDecimal("per_pack"),
                    t, Type.valueOf(t).label, rs.getBigDecimal("qty_change"),
                    rs.getBigDecimal("book_before"), rs.getBigDecimal("book_after"), (Long) rs.getObject("ref_id", Long.class),
                    rs.getString("staff_name"), rs.getTimestamp("created_at").toLocalDateTime().format(AT), rs.getString("note"));
        }, args.toArray());
    }

    private BigDecimal write(long store, long inventoryId, BigDecimal before, BigDecimal after, Type type, Long refId,
                             long staffId, String note) {
        before = before.setScale(2, RoundingMode.HALF_UP);
        after = after.setScale(2, RoundingMode.HALF_UP);
        if (before.compareTo(after) == 0) return after; // 沒有變動就不記
        stock.setBookQty(store, inventoryId, after);
        jdbc.update("""
                INSERT INTO inventory_movement (store_id, inventory_id, movement_type, qty_change, book_before, book_after,
                                                ref_id, staff_id, created_at, note)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                store, inventoryId, type.name(), after.subtract(before), before, after, refId, staffId,
                Timestamp.valueOf(LocalDateTime.now(clock)), note == null ? null : cut(note));
        return after;
    }

    private static String cut(String s) { return s.length() > 100 ? s.substring(0, 100) : s; }
}
