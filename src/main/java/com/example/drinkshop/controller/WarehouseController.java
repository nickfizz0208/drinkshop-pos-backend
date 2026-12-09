package com.example.drinkshop.controller;

import com.example.drinkshop.service.CurrentStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 倉庫・庫存總覽（068）：店長看自己店每項原料現在的帳面、安全庫存、申請中／在途的進貨、最近 7 天取料量、上次盤點。
 * 只限店長（SecurityConfig）。封存的原料不列（只有總部的主檔頁看得到）。
 */
@RestController
@RequestMapping("/api/warehouse")
public class WarehouseController {
    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** pendingQty：進貨申請中（總部還沒處理）；inTransitQty：總部已核准或已出貨、還沒收貨（核准數）。
     *  withdrawn7d：最近 7 天（含今天）取料量，作廢的不算。數量都是基本單位。 */
    public record StockRow(long inventoryId, String name, String category, String baseUnit, String packUnit, BigDecimal perPack,
                           boolean displayByPack, boolean archived, BigDecimal bookQty, BigDecimal safetyStock,
                           BigDecimal pendingQty, BigDecimal inTransitQty, BigDecimal withdrawn7d, String lastCountedAt) {}

    private final JdbcTemplate jdbc;
    private final CurrentStore stores;
    private final Clock clock;

    public WarehouseController(JdbcTemplate jdbc, CurrentStore stores, Clock clock) {
        this.jdbc = jdbc; this.stores = stores; this.clock = clock;
    }

    @GetMapping("/stock")
    @Transactional(readOnly = true)
    public List<StockRow> stock() {
        long store = stores.id();
        var pending = sums("""
                SELECT l.inventory_id, SUM(l.requested_qty) AS q FROM purchase_request_line l
                JOIN purchase_request r ON r.request_id = l.request_id
                WHERE r.store_id = ? AND r.status = 'PENDING' GROUP BY l.inventory_id""", store);
        // 在途（076）＝已核准還沒出的（結案的不算）＋已出貨還沒收貨的那幾批
        var transit = sums("""
                SELECT l.inventory_id, SUM(COALESCE(l.approved_qty, 0) - COALESCE(l.shipped_qty, 0)) AS q FROM purchase_request_line l
                JOIN purchase_request r ON r.request_id = l.request_id
                WHERE r.store_id = ? AND r.status IN ('APPROVED', 'PARTIAL') AND r.closed_at IS NULL GROUP BY l.inventory_id""", store);
        sums("""
                SELECT sl.inventory_id, SUM(sl.shipped_qty) AS q FROM purchase_shipment_line sl
                JOIN purchase_shipment s ON s.shipment_id = sl.shipment_id
                WHERE s.store_id = ? AND s.status = 'SHIPPED' GROUP BY sl.inventory_id""", store)
                .forEach((k, v) -> transit.merge(k, v, BigDecimal::add));
        var withdrawn = sums("""
                SELECT inventory_id, SUM(qty) AS q FROM material_withdrawal
                WHERE store_id = ? AND voided_at IS NULL AND business_date >= ? GROUP BY inventory_id""",
                store, LocalDateTime.now(clock).toLocalDate().minusDays(6));
        var counted = new HashMap<Long, String>();
        jdbc.query("""
                SELECT l.inventory_id, MAX(c.counted_at) AS at FROM inventory_count_line l
                JOIN inventory_count c ON c.count_id = l.count_id WHERE c.store_id = ? GROUP BY l.inventory_id""",
                rs -> { Timestamp t = rs.getTimestamp("at"); if (t != null) counted.put(rs.getLong("inventory_id"), t.toLocalDateTime().format(AT)); },
                store);
        var out = new ArrayList<StockRow>();
        for (Map<String, Object> r : jdbc.queryForList("""
                SELECT i.*, COALESCE(si.book_qty, 0) AS store_book_qty, COALESCE(si.safety_stock, 0) AS store_safety_stock
                FROM inventory i LEFT JOIN store_inventory si ON si.inventory_id = i.inventory_id AND si.store_id = ?
                WHERE i.on_sale = TRUE
                ORDER BY i.category IS NULL, i.category, i.inventory_id""", store)) {
            long id = ((Number) r.get("inventory_id")).longValue();
            out.add(new StockRow(id, (String) r.get("name"), (String) r.get("category"), (String) r.get("base_unit"),
                    (String) r.get("pack_unit"), decimal(r.get("per_pack")),
                    r.containsKey("display_by_pack") && Boolean.TRUE.equals(bool(r.get("display_by_pack"))),
                    !Boolean.TRUE.equals(bool(r.get("on_sale"))),
                    decimal(r.get("store_book_qty")), decimal(r.get("store_safety_stock")),
                    pending.getOrDefault(id, BigDecimal.ZERO), transit.getOrDefault(id, BigDecimal.ZERO),
                    withdrawn.getOrDefault(id, BigDecimal.ZERO), counted.get(id)));
        }
        return out;
    }

    private Map<Long, BigDecimal> sums(String sql, Object... args) {
        var map = new HashMap<Long, BigDecimal>();
        jdbc.query(sql, rs -> { map.put(rs.getLong("inventory_id"), rs.getBigDecimal("q")); }, args);
        return map;
    }

    private static BigDecimal decimal(Object v) { return v == null ? null : new BigDecimal(v.toString()); }

    private static Boolean bool(Object v) {
        if (v == null) return null;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.intValue() != 0;
        return Boolean.parseBoolean(v.toString());
    }
}
