package com.example.drinkshop.service;

import com.example.drinkshop.dto.PurchaseDtos.*;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 進貨申請（065）。
 * 流程：店長申請（PENDING）→ 總部核准（APPROVED，可改每項核准數）或退回（REJECTED）→ 總部出貨（SHIPPED）
 *       → 店長確認收貨（RECEIVED，記下每項實收數）。店長在總部處理前可以取消（CANCELLED）。
 * 每一步都先鎖住表頭、檢查目前狀態，兩個人同時按也只會成功一次。
 * 即時帳面（068）：店長確認收貨時，照每項實收數加進這間店的帳面（並記帳面異動）。
 * 分店：店長只看、只改自己店的；總部看全部，可以篩選分店。
 */
@Service
public class PurchaseService {
    /** 一次最多查幾天。 */
    static final int MAX_RANGE_DAYS = 366;
    private static final Set<String> STATUSES = Set.of("PENDING", "APPROVED", "SHIPPED", "RECEIVED", "REJECTED", "CANCELLED");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final CurrentStore stores;
    private final InventoryLedger ledger;

    public PurchaseService(JdbcTemplate jdbc, Clock clock, CurrentStore stores, InventoryLedger ledger) {
        this.jdbc = jdbc; this.clock = clock; this.stores = stores; this.ledger = ledger;
    }

    // ---------- 共用 ----------

    /** 可以申請的原料：總部使用中的（封存的不列）。 */
    @Transactional(readOnly = true)
    public List<Item> items() {
        return jdbc.query("""
                SELECT inventory_id, name, category, base_unit, pack_unit, per_pack FROM inventory
                WHERE on_sale = TRUE AND show_in_sale = TRUE ORDER BY category IS NULL, category, inventory_id
                """, (r, n) -> new Item(r.getLong("inventory_id"), r.getString("name"), r.getString("category"),
                r.getString("base_unit"), r.getString("pack_unit"), r.getBigDecimal("per_pack")));
    }

    // ---------- 店長 ----------

    @Transactional
    public Request create(Create req, Staff manager) {
        long store = requireManagerStore(manager);
        var ids = new HashSet<Long>();
        for (var line : req.lines())
            if (!ids.add(line.inventoryId())) throw ApiException.bad("同一項原料在一張申請單只能出現一次");
        var active = new HashSet<Long>();
        for (var item : items()) active.add(item.inventoryId());
        for (var line : req.lines()) {
            if (!active.contains(line.inventoryId())) throw ApiException.bad("原料編號 " + line.inventoryId() + " 不存在或已封存");
        }
        var holder = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO purchase_request (store_id, status, note, requested_by, requested_at) VALUES (?, 'PENDING', ?, ?, ?)",
                    new String[] { "request_id" });
            ps.setLong(1, store); ps.setString(2, blank(req.note())); ps.setLong(3, manager.id());
            ps.setTimestamp(4, Timestamp.valueOf(now()));
            return ps;
        }, holder);
        long id = Objects.requireNonNull(holder.getKey()).longValue();
        for (var line : req.lines())
            jdbc.update("INSERT INTO purchase_request_line (request_id, inventory_id, requested_qty) VALUES (?, ?, ?)",
                    id, line.inventoryId(), line.qty());
        return one(id);
    }

    /** 自己店的申請單。status 空＝全部；from／to 都沒給＝最近 30 天（有指定狀態時不限日期）。 */
    @Transactional(readOnly = true)
    public List<Request> storeList(Staff manager, String status, LocalDate from, LocalDate to) {
        long store = requireManagerStore(manager);
        return list(store, status, from, to);
    }

    /** 店長取消：只有總部還沒處理（PENDING）的才能取消。 */
    @Transactional
    public Request cancel(long id, Staff manager) {
        long store = requireManagerStore(manager);
        lock(id, store, "PENDING", "總部已經處理，不能取消");
        jdbc.update("UPDATE purchase_request SET status = 'CANCELLED' WHERE request_id = ?", id);
        return one(id);
    }

    /** 店長確認收貨（SHIPPED → RECEIVED）：每項實收數，沒給的照核准數；實收數加進帳面。 */
    @Transactional
    public Request receive(long id, Receive req, Staff manager) {
        long store = requireManagerStore(manager);
        lock(id, store, "SHIPPED", "總部還沒出貨，或已經確認收貨了");
        var given = new HashMap<Long, BigDecimal>();
        if (req.lines() != null) for (var line : req.lines())
            if (given.put(line.lineId(), line.receivedQty()) != null) throw ApiException.bad("同一項只能填一次");
        // 照原料編號順序處理：加帳面時依序鎖，避免死結
        var lines = jdbc.queryForList("SELECT line_id, inventory_id, approved_qty FROM purchase_request_line WHERE request_id = ? ORDER BY inventory_id, line_id", id);
        var lineIds = new HashSet<Long>();
        for (var row : lines) lineIds.add(((Number) row.get("line_id")).longValue());
        for (long lineId : given.keySet()) if (!lineIds.contains(lineId)) throw ApiException.bad("這張申請單沒有這一項：" + lineId);
        for (var row : lines) {
            long lineId = ((Number) row.get("line_id")).longValue();
            BigDecimal qty = given.getOrDefault(lineId, (BigDecimal) row.get("approved_qty"));
            if (qty == null) qty = BigDecimal.ZERO;
            jdbc.update("UPDATE purchase_request_line SET received_qty = ? WHERE line_id = ?", qty, lineId);
            // 即時帳面（068）：照實收數加進這間店的帳面
            if (qty.signum() > 0)
                ledger.adjust(store, ((Number) row.get("inventory_id")).longValue(), qty, InventoryLedger.Type.PURCHASE_RECEIVE,
                        id, manager.id(), "進貨收貨 #" + id);
        }
        jdbc.update("UPDATE purchase_request SET status = 'RECEIVED', received_by = ?, received_at = ?, receive_note = ? WHERE request_id = ?",
                manager.id(), Timestamp.valueOf(now()), blank(req.note()), id);
        return one(id);
    }

    // ---------- 總部 ----------

    @Transactional(readOnly = true)
    public List<Request> hqList(Staff hq, String status, Long storeId, LocalDate from, LocalDate to) {
        requireHq(hq);
        return list(storeId, status, from, to);
    }

    /** 總部還沒處理完的張數（不分日期）。 */
    @Transactional(readOnly = true)
    public Counts counts(Staff hq) {
        requireHq(hq);
        var map = new HashMap<String, Long>();
        jdbc.query("SELECT status, COUNT(*) AS c FROM purchase_request WHERE status IN ('PENDING','APPROVED','SHIPPED') GROUP BY status",
                rs -> { map.put(rs.getString("status"), rs.getLong("c")); });
        return new Counts(map.getOrDefault("PENDING", 0L), map.getOrDefault("APPROVED", 0L), map.getOrDefault("SHIPPED", 0L));
    }

    /** 核准（PENDING → APPROVED）：每項核准數可以改（0＝這項不出），沒給的照申請數；至少要有一項大於 0。 */
    @Transactional
    public Request approve(long id, Approve req, Staff hq) {
        requireHq(hq);
        lock(id, null, "PENDING", "這張申請單已經處理過了");
        var given = new HashMap<Long, BigDecimal>();
        if (req.lines() != null) for (var line : req.lines())
            if (given.put(line.lineId(), line.approvedQty()) != null) throw ApiException.bad("同一項只能填一次");
        var lines = jdbc.queryForList("SELECT line_id, requested_qty FROM purchase_request_line WHERE request_id = ?", id);
        var lineIds = new HashSet<Long>();
        for (var row : lines) lineIds.add(((Number) row.get("line_id")).longValue());
        for (long lineId : given.keySet()) if (!lineIds.contains(lineId)) throw ApiException.bad("這張申請單沒有這一項：" + lineId);
        boolean any = false;
        for (var row : lines) {
            long lineId = ((Number) row.get("line_id")).longValue();
            BigDecimal qty = given.getOrDefault(lineId, (BigDecimal) row.get("requested_qty"));
            if (qty.signum() > 0) any = true;
            jdbc.update("UPDATE purchase_request_line SET approved_qty = ? WHERE line_id = ?", qty, lineId);
        }
        if (!any) throw ApiException.bad("每一項都核准 0 的話，請改用「退回」");
        jdbc.update("UPDATE purchase_request SET status = 'APPROVED', reviewed_by = ?, reviewed_at = ?, review_note = ? WHERE request_id = ?",
                hq.id(), Timestamp.valueOf(now()), blank(req.note()), id);
        return one(id);
    }

    /** 退回（PENDING → REJECTED），一定要寫原因。 */
    @Transactional
    public Request reject(long id, Reject req, Staff hq) {
        requireHq(hq);
        lock(id, null, "PENDING", "這張申請單已經處理過了");
        jdbc.update("UPDATE purchase_request SET status = 'REJECTED', reviewed_by = ?, reviewed_at = ?, review_note = ? WHERE request_id = ?",
                hq.id(), Timestamp.valueOf(now()), req.reason().trim(), id);
        return one(id);
    }

    /** 出貨（APPROVED → SHIPPED）。 */
    @Transactional
    public Request ship(long id, Staff hq) {
        requireHq(hq);
        lock(id, null, "APPROVED", "只有已核准的申請單可以出貨");
        jdbc.update("UPDATE purchase_request SET status = 'SHIPPED', shipped_by = ?, shipped_at = ? WHERE request_id = ?",
                hq.id(), Timestamp.valueOf(now()), id);
        return one(id);
    }

    // ---------- 內部 ----------

    private long requireManagerStore(Staff staff) {
        if (!"MANAGER".equals(staff.level())) throw ApiException.forbidden("只有店長可以申請進貨");
        return stores.of(staff).id();
    }

    private static void requireHq(Staff staff) {
        if (!"HQ".equals(staff.level())) throw ApiException.forbidden("只有總部可以處理進貨申請");
    }

    /** 鎖住表頭並檢查狀態；store 不是 null 時只能動自己店的（別間店的當作找不到）。 */
    private void lock(long id, Long store, String expected, String wrongStatus) {
        var rows = jdbc.queryForList("SELECT store_id, status FROM purchase_request WHERE request_id = ? FOR UPDATE", id);
        if (rows.isEmpty() || (store != null && ((Number) rows.get(0).get("store_id")).longValue() != store))
            throw ApiException.missing("找不到這張進貨申請");
        if (!expected.equals(rows.get(0).get("status"))) throw ApiException.conflict(wrongStatus);
    }

    private List<Request> list(Long store, String status, LocalDate from, LocalDate to) {
        var where = new StringBuilder(" WHERE 1=1");
        var args = new ArrayList<Object>();
        if (store != null) { where.append(" AND r.store_id = ?"); args.add(store); }
        String s = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (s != null) {
            if (!STATUSES.contains(s)) throw ApiException.bad("狀態只能是 " + String.join("、", new TreeSet<>(STATUSES)));
            where.append(" AND r.status = ?"); args.add(s);
        }
        if (from != null || to != null || s == null) {
            LocalDate end = to != null ? to : LocalDate.now(clock);
            LocalDate start = from != null ? from : end.minusDays(29);
            if (start.isAfter(end)) throw ApiException.bad("開始日期不能晚於結束日期");
            if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_RANGE_DAYS) throw ApiException.bad("一次最多查詢 " + MAX_RANGE_DAYS + " 天");
            where.append(" AND r.requested_at >= ? AND r.requested_at < ?");
            args.add(Timestamp.valueOf(start.atStartOfDay())); args.add(Timestamp.valueOf(end.plusDays(1).atStartOfDay()));
        }
        return requests(where + " ORDER BY r.requested_at DESC, r.request_id DESC LIMIT 500", args.toArray());
    }

    private Request one(long id) {
        var list = requests(" WHERE r.request_id = ?", new Object[] { id });
        if (list.isEmpty()) throw ApiException.missing("找不到這張進貨申請");
        return list.get(0);
    }

    private List<Request> requests(String where, Object[] args) {
        var heads = jdbc.queryForList("""
                SELECT r.*, st.code AS store_code, st.name AS store_name,
                       a.name AS requested_name, b.name AS reviewed_name, c.name AS shipped_name, d.name AS received_name
                FROM purchase_request r
                JOIN store st ON st.store_id = r.store_id
                JOIN staff_account a ON a.staff_id = r.requested_by
                LEFT JOIN staff_account b ON b.staff_id = r.reviewed_by
                LEFT JOIN staff_account c ON c.staff_id = r.shipped_by
                LEFT JOIN staff_account d ON d.staff_id = r.received_by
                """ + where, args);
        if (heads.isEmpty()) return List.of();
        var ids = heads.stream().map(h -> ((Number) h.get("request_id")).longValue()).toList();
        var lines = new HashMap<Long, List<Line>>();
        String in = String.join(",", Collections.nCopies(ids.size(), "?"));
        jdbc.query("""
                SELECT l.*, i.name, i.base_unit, i.pack_unit, i.per_pack FROM purchase_request_line l
                JOIN inventory i ON i.inventory_id = l.inventory_id
                WHERE l.request_id IN (""" + in + ") ORDER BY l.line_id", rs -> {
            lines.computeIfAbsent(rs.getLong("request_id"), k -> new ArrayList<>()).add(new Line(rs.getLong("line_id"),
                    rs.getLong("inventory_id"), rs.getString("name"), rs.getString("base_unit"), rs.getString("pack_unit"),
                    rs.getBigDecimal("per_pack"), rs.getBigDecimal("requested_qty"), rs.getBigDecimal("approved_qty"),
                    rs.getBigDecimal("received_qty")));
        }, ids.toArray());
        var out = new ArrayList<Request>();
        for (var h : heads) {
            long id = ((Number) h.get("request_id")).longValue();
            out.add(new Request(id, ((Number) h.get("store_id")).longValue(), (String) h.get("store_code"), (String) h.get("store_name"),
                    (String) h.get("status"), (String) h.get("note"),
                    (String) h.get("requested_name"), time(h.get("requested_at")),
                    (String) h.get("reviewed_name"), time(h.get("reviewed_at")), (String) h.get("review_note"),
                    (String) h.get("shipped_name"), time(h.get("shipped_at")),
                    (String) h.get("received_name"), time(h.get("received_at")), (String) h.get("receive_note"),
                    List.copyOf(lines.getOrDefault(id, List.of()))));
        }
        return out;
    }

    private LocalDateTime now() { return LocalDateTime.now(clock).withNano(0); }

    private static String time(Object v) {
        if (v == null) return null;
        if (v instanceof Timestamp t) return t.toLocalDateTime().format(TIME);
        if (v instanceof LocalDateTime t) return t.format(TIME);
        return v.toString();
    }

    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
