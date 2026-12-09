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
 * 進貨申請（065、076）。
 * 流程：店長申請（PENDING）→ 總部核准（APPROVED，可改每項核准數）或退回（REJECTED）
 *       → 總部分批出貨，每批一張出貨單（還有剩下沒出的＝PARTIAL；全部出完＝SHIPPED）
 *       → 店長逐批確認收貨，每批的實收數加進帳面（全部出完、每批都收貨＝RECEIVED）。
 * 總部可以把剩下沒出的量結案（不再出貨）；一批都沒出就結案＝CLOSED。店長在總部處理前可以取消（CANCELLED）。
 * 每一步都先鎖住表頭、檢查目前狀態，兩個人同時按也只會成功一次。
 * 分店：店長只看、只改自己店的；總部看全部，可以篩選分店。
 */
@Service
public class PurchaseService {
    /** 一次最多查幾天。 */
    static final int MAX_RANGE_DAYS = 366;
    private static final Set<String> STATUSES = Set.of("PENDING", "APPROVED", "PARTIAL", "SHIPPED", "RECEIVED", "REJECTED", "CANCELLED", "CLOSED");
    /** 清單用的組合篩選：OPEN 還沒結束的、TO_SHIP 待出貨（含部分出貨）、TO_RECEIVE 有出貨單還沒收貨。 */
    private static final Set<String> GROUP_FILTERS = Set.of("OPEN", "TO_SHIP", "TO_RECEIVE");
    private static final List<String> SHIPPABLE = List.of("APPROVED", "PARTIAL");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String UNCATEGORIZED = "未分類";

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
            if (!ids.add(line.inventoryId())) throw ApiException.bad("同一原料於單張申請單中僅可出現一次");
        var active = new HashSet<Long>();
        for (var item : items()) active.add(item.inventoryId());
        for (var line : req.lines()) {
            if (!active.contains(line.inventoryId())) throw ApiException.bad("原料編號 " + line.inventoryId() + " 不存在或已封存");
        }
        long id = insert("INSERT INTO purchase_request (store_id, status, note, requested_by, requested_at) VALUES (?, 'PENDING', ?, ?, ?)",
                "request_id", store, blank(req.note()), manager.id(), Timestamp.valueOf(now()));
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
        lock(id, store, Set.of("PENDING"), "總部已處理，無法取消");
        jdbc.update("UPDATE purchase_request SET status = 'CANCELLED' WHERE request_id = ?", id);
        return one(id);
    }

    /**
     * 確認收貨（舊版 API）：這張單只有一批待收貨時，照申請單的項目填實收數。
     * 有好幾批待收貨時請用 receiveShipment 逐批確認。
     */
    @Transactional
    public Request receive(long id, Receive req, Staff manager) {
        long store = requireManagerStore(manager);
        lock(id, store, null, null);
        var open = jdbc.queryForList("SELECT shipment_id FROM purchase_shipment WHERE request_id = ? AND status = 'SHIPPED' ORDER BY shipment_id", Long.class, id);
        if (open.isEmpty()) throw ApiException.conflict("總部尚未出貨，或已確認收貨");
        if (open.size() > 1) throw ApiException.conflict("此申請單有多批待收貨，請逐批確認收貨");
        long shipment = open.get(0);
        var byRequestLine = new HashMap<Long, Long>();
        jdbc.query("SELECT shipment_line_id, request_line_id FROM purchase_shipment_line WHERE shipment_id = ?",
                rs -> { byRequestLine.put(rs.getLong("request_line_id"), rs.getLong("shipment_line_id")); }, shipment);
        var lines = new ArrayList<ReceiveShipmentLine>();
        var seen = new HashSet<Long>();
        if (req.lines() != null) for (var line : req.lines()) {
            if (!seen.add(line.lineId())) throw ApiException.bad("同一品項僅可填寫一次");
            Long shipmentLine = byRequestLine.get(line.lineId());
            if (shipmentLine == null) throw ApiException.bad("此批出貨無此品項：" + line.lineId());
            lines.add(new ReceiveShipmentLine(shipmentLine, line.receivedQty()));
        }
        doReceive(id, store, shipment, new ReceiveShipment(req.note(), lines), manager);
        return one(id);
    }

    /** 確認一批收貨：每項實收數（沒給的照這批出貨數），實收數加進帳面。 */
    @Transactional
    public Request receiveShipment(long id, long shipmentId, ReceiveShipment req, Staff manager) {
        long store = requireManagerStore(manager);
        lock(id, store, null, null);
        doReceive(id, store, shipmentId, req, manager);
        return one(id);
    }

    /** 品項進貨紀錄（自己店）：category 空＝全部，「未分類」＝沒有分類的。 */
    @Transactional(readOnly = true)
    public List<HistoryRow> storeHistory(Staff manager, LocalDate from, LocalDate to, String category) {
        long store = requireManagerStore(manager);
        return history(store, null, from, to, category);
    }

    // ---------- 總部 ----------

    @Transactional(readOnly = true)
    public List<Request> hqList(Staff hq, String status, Long storeId, LocalDate from, LocalDate to) {
        requireHq(hq);
        return list(storeId, status, from, to);
    }

    /** 總部還沒處理完的張數（不分日期）：待處理、待出貨（含部分出貨）、待收貨。 */
    @Transactional(readOnly = true)
    public Counts counts(Staff hq) {
        requireHq(hq);
        var map = new HashMap<String, Long>();
        jdbc.query("SELECT status, COUNT(*) AS c FROM purchase_request WHERE status IN ('PENDING','APPROVED','PARTIAL') GROUP BY status",
                rs -> { map.put(rs.getString("status"), rs.getLong("c")); });
        Long toReceive = jdbc.queryForObject("SELECT COUNT(DISTINCT request_id) FROM purchase_shipment WHERE status = 'SHIPPED'", Long.class);
        return new Counts(map.getOrDefault("PENDING", 0L), map.getOrDefault("APPROVED", 0L) + map.getOrDefault("PARTIAL", 0L),
                toReceive == null ? 0 : toReceive);
    }

    /** 核准（PENDING → APPROVED）：每項核准數可以改（0＝這項不出），沒給的照申請數；至少要有一項大於 0。 */
    @Transactional
    public Request approve(long id, Approve req, Staff hq) {
        requireHq(hq);
        lock(id, null, Set.of("PENDING"), "此申請單已處理");
        var given = new HashMap<Long, BigDecimal>();
        if (req.lines() != null) for (var line : req.lines())
            if (given.put(line.lineId(), line.approvedQty()) != null) throw ApiException.bad("同一品項僅可填寫一次");
        var lines = jdbc.queryForList("SELECT line_id, requested_qty FROM purchase_request_line WHERE request_id = ?", id);
        var lineIds = new HashSet<Long>();
        for (var row : lines) lineIds.add(((Number) row.get("line_id")).longValue());
        for (long lineId : given.keySet()) if (!lineIds.contains(lineId)) throw ApiException.bad("此申請單無此品項：" + lineId);
        boolean any = false;
        for (var row : lines) {
            long lineId = ((Number) row.get("line_id")).longValue();
            BigDecimal qty = given.getOrDefault(lineId, (BigDecimal) row.get("requested_qty"));
            if (qty.signum() > 0) any = true;
            jdbc.update("UPDATE purchase_request_line SET approved_qty = ? WHERE line_id = ?", qty, lineId);
        }
        if (!any) throw ApiException.bad("所有品項核准數量皆為 0 時，請改用「退回」");
        jdbc.update("UPDATE purchase_request SET status = 'APPROVED', reviewed_by = ?, reviewed_at = ?, review_note = ? WHERE request_id = ?",
                hq.id(), Timestamp.valueOf(now()), blank(req.note()), id);
        return one(id);
    }

    /** 退回（PENDING → REJECTED），一定要寫原因。 */
    @Transactional
    public Request reject(long id, Reject req, Staff hq) {
        requireHq(hq);
        lock(id, null, Set.of("PENDING"), "此申請單已處理");
        jdbc.update("UPDATE purchase_request SET status = 'REJECTED', reviewed_by = ?, reviewed_at = ?, review_note = ? WHERE request_id = ?",
                hq.id(), Timestamp.valueOf(now()), req.reason().trim(), id);
        return one(id);
    }

    /** 出一批貨（APPROVED／PARTIAL）：每項這次出多少，不能超過剩下的量；req 或 lines 不給＝剩下的全部出。 */
    @Transactional
    public Request ship(long id, Ship req, Staff hq) {
        requireHq(hq);
        lock(id, null, Set.copyOf(SHIPPABLE), "僅已核准且尚未出完之申請單可出貨");
        var lines = req == null || req.lines() == null || req.lines().isEmpty() ? null : req.lines();
        doShip(id, lines, req == null ? null : req.note(), hq);
        return one(id);
    }

    /** 依品項一次出給好幾張申請單：照申請單編號順序各開一張出貨單，全部成功才算。 */
    @Transactional
    public List<Request> shipBatch(BatchShip req, Staff hq) {
        requireHq(hq);
        var byRequest = new TreeMap<Long, List<ShipLine>>();
        var seen = new HashSet<Long>();
        for (var line : req.lines()) {
            if (!seen.add(line.lineId())) throw ApiException.bad("同一品項僅可填寫一次");
            byRequest.computeIfAbsent(line.requestId(), k -> new ArrayList<>()).add(new ShipLine(line.lineId(), line.qty()));
        }
        var out = new ArrayList<Request>();
        for (var e : byRequest.entrySet()) {
            lock(e.getKey(), null, Set.copyOf(SHIPPABLE), "申請單 #" + e.getKey() + " 非待出貨狀態，請重新整理後再試");
            doShip(e.getKey(), e.getValue(), req.note(), hq);
        }
        for (long id : byRequest.keySet()) out.add(one(id));
        return out;
    }

    /** 結案（APPROVED／PARTIAL）：剩下沒出的量不再出貨；已出的照常等店長收貨。 */
    @Transactional
    public Request close(long id, Close req, Staff hq) {
        requireHq(hq);
        lock(id, null, Set.copyOf(SHIPPABLE), "僅已核准且尚未出完之申請單可結案");
        jdbc.update("UPDATE purchase_request SET closed_by = ?, closed_at = ?, close_note = ? WHERE request_id = ?",
                hq.id(), Timestamp.valueOf(now()), req.reason().trim(), id);
        refreshStatus(id);
        return one(id);
    }

    /** 品項進貨紀錄（全部分店）：可依分類、區域、分店篩選。 */
    @Transactional(readOnly = true)
    public List<HistoryRow> hqHistory(Staff hq, LocalDate from, LocalDate to, String category, String region, Long storeId) {
        requireHq(hq);
        return history(storeId, region, from, to, category);
    }

    // ---------- 出貨、收貨 ----------

    /** 表頭已經鎖住。lines 是 null＝每項剩下的全部出。 */
    private void doShip(long id, List<ShipLine> lines, String note, Staff hq) {
        var rows = jdbc.queryForList("""
                SELECT line_id, inventory_id, approved_qty, shipped_qty FROM purchase_request_line
                WHERE request_id = ? ORDER BY inventory_id, line_id""", id);
        var remaining = new LinkedHashMap<Long, BigDecimal>();
        var inventory = new HashMap<Long, Long>();
        for (var row : rows) {
            long lineId = ((Number) row.get("line_id")).longValue();
            remaining.put(lineId, nz((BigDecimal) row.get("approved_qty")).subtract(nz((BigDecimal) row.get("shipped_qty"))));
            inventory.put(lineId, ((Number) row.get("inventory_id")).longValue());
        }
        var qty = new LinkedHashMap<Long, BigDecimal>();
        if (lines == null) {
            for (var e : remaining.entrySet()) if (e.getValue().signum() > 0) qty.put(e.getKey(), e.getValue());
        } else {
            for (var line : lines) {
                if (!remaining.containsKey(line.lineId())) throw ApiException.bad("此申請單無此品項：" + line.lineId());
                if (qty.containsKey(line.lineId())) throw ApiException.bad("同一品項僅可填寫一次");
                if (line.qty().compareTo(remaining.get(line.lineId())) > 0)
                    throw ApiException.bad("出貨數量不可超過剩餘未出貨數量");
                if (line.qty().signum() > 0) qty.put(line.lineId(), line.qty());
            }
        }
        if (qty.isEmpty()) throw ApiException.bad("請至少填寫一項出貨數量");
        long store = jdbc.queryForObject("SELECT store_id FROM purchase_request WHERE request_id = ?", Long.class, id);
        var at = Timestamp.valueOf(now());
        long shipment = insert("""
                INSERT INTO purchase_shipment (request_id, store_id, status, note, shipped_by, shipped_at)
                VALUES (?, ?, 'SHIPPED', ?, ?, ?)""", "shipment_id", id, store, blank(note), hq.id(), at);
        for (var e : qty.entrySet()) {
            jdbc.update("INSERT INTO purchase_shipment_line (shipment_id, request_line_id, inventory_id, shipped_qty) VALUES (?, ?, ?, ?)",
                    shipment, e.getKey(), inventory.get(e.getKey()), e.getValue());
            jdbc.update("UPDATE purchase_request_line SET shipped_qty = COALESCE(shipped_qty, 0) + ? WHERE line_id = ?", e.getValue(), e.getKey());
        }
        // 第一批出貨記在表頭
        jdbc.update("UPDATE purchase_request SET shipped_by = ?, shipped_at = ? WHERE request_id = ? AND shipped_at IS NULL", hq.id(), at, id);
        refreshStatus(id);
    }

    /** 表頭已經鎖住、店別已經檢查。 */
    private void doReceive(long id, long store, long shipmentId, ReceiveShipment req, Staff manager) {
        var head = jdbc.queryForList("SELECT status FROM purchase_shipment WHERE shipment_id = ? AND request_id = ? FOR UPDATE", shipmentId, id);
        if (head.isEmpty()) throw ApiException.missing("查無此批出貨");
        if (!"SHIPPED".equals(head.get(0).get("status"))) throw ApiException.conflict("此批出貨已確認收貨");
        var given = new HashMap<Long, BigDecimal>();
        if (req.lines() != null) for (var line : req.lines())
            if (given.put(line.shipmentLineId(), line.receivedQty()) != null) throw ApiException.bad("同一品項僅可填寫一次");
        // 照原料編號順序處理：加帳面時依序鎖，避免死結
        var lines = jdbc.queryForList("""
                SELECT shipment_line_id, request_line_id, inventory_id, shipped_qty FROM purchase_shipment_line
                WHERE shipment_id = ? ORDER BY inventory_id, shipment_line_id""", shipmentId);
        var lineIds = new HashSet<Long>();
        for (var row : lines) lineIds.add(((Number) row.get("shipment_line_id")).longValue());
        for (long lineId : given.keySet()) if (!lineIds.contains(lineId)) throw ApiException.bad("此批出貨無此品項：" + lineId);
        int seq = jdbc.queryForObject("SELECT COUNT(*) FROM purchase_shipment WHERE request_id = ? AND shipment_id <= ?", Integer.class, id, shipmentId);
        for (var row : lines) {
            long lineId = ((Number) row.get("shipment_line_id")).longValue();
            BigDecimal qty = given.getOrDefault(lineId, (BigDecimal) row.get("shipped_qty"));
            jdbc.update("UPDATE purchase_shipment_line SET received_qty = ? WHERE shipment_line_id = ?", qty, lineId);
            jdbc.update("UPDATE purchase_request_line SET received_qty = COALESCE(received_qty, 0) + ? WHERE line_id = ?",
                    qty, ((Number) row.get("request_line_id")).longValue());
            // 即時帳面（068）：照實收數加進這間店的帳面
            if (qty.signum() > 0)
                ledger.adjust(store, ((Number) row.get("inventory_id")).longValue(), qty, InventoryLedger.Type.PURCHASE_RECEIVE,
                        id, manager.id(), "進貨收貨 #" + id + " 第 " + seq + " 批");
        }
        var at = Timestamp.valueOf(now());
        jdbc.update("UPDATE purchase_shipment SET status = 'RECEIVED', received_by = ?, received_at = ?, receive_note = ? WHERE shipment_id = ?",
                manager.id(), at, blank(req.note()), shipmentId);
        refreshStatus(id);
        if ("RECEIVED".equals(jdbc.queryForObject("SELECT status FROM purchase_request WHERE request_id = ?", String.class, id)))
            jdbc.update("UPDATE purchase_request SET received_by = ?, received_at = ?, receive_note = ? WHERE request_id = ?",
                    manager.id(), at, blank(req.note()), id);
    }

    /** 依出貨、收貨、結案的情況重算表頭狀態（只在已核准之後的階段用）。 */
    private void refreshStatus(long id) {
        boolean closed = jdbc.queryForObject("SELECT COUNT(*) FROM purchase_request WHERE request_id = ? AND closed_at IS NOT NULL", Integer.class, id) > 0;
        BigDecimal remaining = jdbc.queryForObject("""
                SELECT COALESCE(SUM(COALESCE(approved_qty, 0) - COALESCE(shipped_qty, 0)), 0) FROM purchase_request_line WHERE request_id = ?""",
                BigDecimal.class, id);
        int shipments = jdbc.queryForObject("SELECT COUNT(*) FROM purchase_shipment WHERE request_id = ?", Integer.class, id);
        int open = jdbc.queryForObject("SELECT COUNT(*) FROM purchase_shipment WHERE request_id = ? AND status = 'SHIPPED'", Integer.class, id);
        String status;
        if (closed || remaining.signum() <= 0) status = shipments == 0 ? "CLOSED" : open > 0 ? "SHIPPED" : "RECEIVED";
        else status = shipments == 0 ? "APPROVED" : "PARTIAL";
        jdbc.update("UPDATE purchase_request SET status = ? WHERE request_id = ?", status, id);
    }

    // ---------- 品項進貨紀錄 ----------

    private List<HistoryRow> history(Long store, String region, LocalDate from, LocalDate to, String category) {
        LocalDate end = to != null ? to : LocalDate.now(clock);
        LocalDate start = from != null ? from : end.minusDays(29);
        if (start.isAfter(end)) throw ApiException.bad("開始日期不能晚於結束日期");
        if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_RANGE_DAYS) throw ApiException.bad("一次最多查詢 " + MAX_RANGE_DAYS + " 天");
        String reg = region == null || region.isBlank() ? null : region.trim();
        if (reg != null && !StoreRegion.REGIONS.contains(reg)) throw ApiException.bad("無此區域：" + reg);
        String cat = category == null || category.isBlank() ? null : category.trim();
        var a = Timestamp.valueOf(start.atStartOfDay());
        var b = Timestamp.valueOf(end.plusDays(1).atStartOfDay());
        String storeCond = store == null ? "" : " AND s.store_id = " + store.longValue();

        record Key(long inventoryId, long storeId) {}
        var shipped = new HashMap<Key, BigDecimal[]>();
        jdbc.query("""
                SELECT sl.inventory_id, s.store_id, SUM(sl.shipped_qty) AS q, COUNT(DISTINCT s.shipment_id) AS n
                FROM purchase_shipment_line sl JOIN purchase_shipment s ON s.shipment_id = sl.shipment_id
                WHERE s.shipped_at >= ? AND s.shipped_at < ?""" + storeCond + " GROUP BY sl.inventory_id, s.store_id", rs -> {
            shipped.put(new Key(rs.getLong("inventory_id"), rs.getLong("store_id")),
                    new BigDecimal[] { rs.getBigDecimal("q"), BigDecimal.valueOf(rs.getLong("n")) });
        }, a, b);
        var received = new HashMap<Key, BigDecimal[]>();
        jdbc.query("""
                SELECT sl.inventory_id, s.store_id, SUM(COALESCE(sl.received_qty, 0)) AS r, SUM(sl.shipped_qty) AS q
                FROM purchase_shipment_line sl JOIN purchase_shipment s ON s.shipment_id = sl.shipment_id
                WHERE s.status = 'RECEIVED' AND s.received_at >= ? AND s.received_at < ?""" + storeCond + " GROUP BY sl.inventory_id, s.store_id", rs -> {
            received.put(new Key(rs.getLong("inventory_id"), rs.getLong("store_id")),
                    new BigDecimal[] { rs.getBigDecimal("r"), rs.getBigDecimal("q") });
        }, a, b);
        var keys = new HashSet<Key>(shipped.keySet()); keys.addAll(received.keySet());
        if (keys.isEmpty()) return List.of();

        record Inv(String name, String category, String baseUnit, String packUnit, BigDecimal perPack) {}
        record St(String code, String name, String city) {}
        var invs = new HashMap<Long, Inv>();
        jdbc.query("SELECT inventory_id, name, category, base_unit, pack_unit, per_pack FROM inventory", rs -> {
            invs.put(rs.getLong("inventory_id"), new Inv(rs.getString("name"), rs.getString("category"), rs.getString("base_unit"),
                    rs.getString("pack_unit"), rs.getBigDecimal("per_pack")));
        });
        var sts = new HashMap<Long, St>();
        jdbc.query("SELECT store_id, code, name, city FROM store", rs -> {
            sts.put(rs.getLong("store_id"), new St(rs.getString("code"), rs.getString("name"), rs.getString("city")));
        });

        var out = new ArrayList<HistoryRow>();
        for (var k : keys) {
            var inv = invs.get(k.inventoryId());
            var st = sts.get(k.storeId());
            if (inv == null || st == null) continue;
            if (cat != null && !cat.equals(inv.category() == null ? UNCATEGORIZED : inv.category())) continue;
            String storeRegion = StoreRegion.regionOf(st.city());
            if (reg != null && !reg.equals(storeRegion)) continue;
            var s = shipped.get(k);
            var r = received.get(k);
            BigDecimal shippedQty = s == null ? BigDecimal.ZERO : s[0];
            long count = s == null ? 0 : s[1].longValue();
            BigDecimal receivedQty = r == null ? BigDecimal.ZERO : r[0];
            BigDecimal shortQty = r == null ? BigDecimal.ZERO : r[1].subtract(r[0]);
            out.add(new HistoryRow(k.inventoryId(), inv.name(), inv.category(), inv.baseUnit(), inv.packUnit(), inv.perPack(),
                    k.storeId(), st.code(), st.name(), storeRegion, shippedQty, count, receivedQty, shortQty));
        }
        out.sort(Comparator.comparing((HistoryRow h) -> h.category() == null ? 1 : 0)
                .thenComparing(h -> h.category() == null ? "" : h.category())
                .thenComparingLong(HistoryRow::inventoryId)
                .thenComparingInt(h -> StoreRegion.regionOrder(h.storeRegion()))
                .thenComparing(HistoryRow::storeCode));
        return out;
    }

    // ---------- 內部 ----------

    private long requireManagerStore(Staff staff) {
        if (!"MANAGER".equals(staff.level())) throw ApiException.forbidden("僅限店長申請進貨");
        return stores.of(staff).id();
    }

    private static void requireHq(Staff staff) {
        if (!"HQ".equals(staff.level())) throw ApiException.forbidden("僅限總部處理進貨申請");
    }

    /** 鎖住表頭並檢查狀態（expected 是 null＝不檢查）；store 不是 null 時只能動自己店的（別間店的當作找不到）。 */
    private void lock(long id, Long store, Set<String> expected, String wrongStatus) {
        var rows = jdbc.queryForList("SELECT store_id, status FROM purchase_request WHERE request_id = ? FOR UPDATE", id);
        if (rows.isEmpty() || (store != null && ((Number) rows.get(0).get("store_id")).longValue() != store))
            throw ApiException.missing("查無此進貨申請");
        if (expected != null && !expected.contains((String) rows.get(0).get("status"))) throw ApiException.conflict(wrongStatus);
    }

    private List<Request> list(Long store, String status, LocalDate from, LocalDate to) {
        var where = new StringBuilder(" WHERE 1=1");
        var args = new ArrayList<Object>();
        if (store != null) { where.append(" AND r.store_id = ?"); args.add(store); }
        String s = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (s != null) {
            switch (s) {
                case "OPEN" -> where.append(" AND r.status IN ('PENDING', 'APPROVED', 'PARTIAL', 'SHIPPED')");
                case "TO_SHIP" -> where.append(" AND r.status IN ('APPROVED', 'PARTIAL')");
                case "TO_RECEIVE" -> where.append(" AND EXISTS (SELECT 1 FROM purchase_shipment x WHERE x.request_id = r.request_id AND x.status = 'SHIPPED')");
                default -> {
                    if (!STATUSES.contains(s)) {
                        var all = new TreeSet<>(STATUSES); all.addAll(GROUP_FILTERS);
                        throw ApiException.bad("狀態僅限 " + String.join("、", all));
                    }
                    where.append(" AND r.status = ?"); args.add(s);
                }
            }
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
        if (list.isEmpty()) throw ApiException.missing("查無此進貨申請");
        return list.get(0);
    }

    private List<Request> requests(String where, Object[] args) {
        var heads = jdbc.queryForList("""
                SELECT r.*, st.code AS store_code, st.name AS store_name, st.city AS store_city,
                       a.name AS requested_name, b.name AS reviewed_name, c.name AS shipped_name, d.name AS received_name,
                       e.name AS closed_name
                FROM purchase_request r
                JOIN store st ON st.store_id = r.store_id
                JOIN staff_account a ON a.staff_id = r.requested_by
                LEFT JOIN staff_account b ON b.staff_id = r.reviewed_by
                LEFT JOIN staff_account c ON c.staff_id = r.shipped_by
                LEFT JOIN staff_account d ON d.staff_id = r.received_by
                LEFT JOIN staff_account e ON e.staff_id = r.closed_by
                """ + where, args);
        if (heads.isEmpty()) return List.of();
        var ids = heads.stream().map(h -> ((Number) h.get("request_id")).longValue()).toList();
        var shippable = new HashSet<Long>();
        for (var h : heads)
            if (SHIPPABLE.contains((String) h.get("status")) && h.get("closed_at") == null) shippable.add(((Number) h.get("request_id")).longValue());
        String in = String.join(",", Collections.nCopies(ids.size(), "?"));
        var lines = new HashMap<Long, List<Line>>();
        jdbc.query("""
                SELECT l.*, i.name, i.category, i.base_unit, i.pack_unit, i.per_pack FROM purchase_request_line l
                JOIN inventory i ON i.inventory_id = l.inventory_id
                WHERE l.request_id IN (""" + in + ") ORDER BY l.line_id", rs -> {
            long requestId = rs.getLong("request_id");
            BigDecimal approved = rs.getBigDecimal("approved_qty");
            BigDecimal shippedQty = rs.getBigDecimal("shipped_qty");
            BigDecimal remaining = shippable.contains(requestId) ? nz(approved).subtract(nz(shippedQty)).max(BigDecimal.ZERO) : BigDecimal.ZERO;
            lines.computeIfAbsent(requestId, k -> new ArrayList<>()).add(new Line(rs.getLong("line_id"),
                    rs.getLong("inventory_id"), rs.getString("name"), rs.getString("category"), rs.getString("base_unit"), rs.getString("pack_unit"),
                    rs.getBigDecimal("per_pack"), rs.getBigDecimal("requested_qty"), approved, shippedQty,
                    rs.getBigDecimal("received_qty"), remaining));
        }, ids.toArray());
        var shipmentLines = new HashMap<Long, List<ShipmentLine>>();
        jdbc.query("""
                SELECT sl.*, i.name, i.base_unit, i.pack_unit, i.per_pack FROM purchase_shipment_line sl
                JOIN purchase_shipment s ON s.shipment_id = sl.shipment_id
                JOIN inventory i ON i.inventory_id = sl.inventory_id
                WHERE s.request_id IN (""" + in + ") ORDER BY sl.shipment_line_id", rs -> {
            shipmentLines.computeIfAbsent(rs.getLong("shipment_id"), k -> new ArrayList<>()).add(new ShipmentLine(
                    rs.getLong("shipment_line_id"), rs.getLong("request_line_id"), rs.getLong("inventory_id"), rs.getString("name"),
                    rs.getString("base_unit"), rs.getString("pack_unit"), rs.getBigDecimal("per_pack"),
                    rs.getBigDecimal("shipped_qty"), rs.getBigDecimal("received_qty")));
        }, ids.toArray());
        var shipments = new HashMap<Long, List<Shipment>>();
        jdbc.query("""
                SELECT s.*, a.name AS shipped_name, b.name AS received_name FROM purchase_shipment s
                JOIN staff_account a ON a.staff_id = s.shipped_by
                LEFT JOIN staff_account b ON b.staff_id = s.received_by
                WHERE s.request_id IN (""" + in + ") ORDER BY s.shipment_id", rs -> {
            var list = shipments.computeIfAbsent(rs.getLong("request_id"), k -> new ArrayList<>());
            long shipmentId = rs.getLong("shipment_id");
            list.add(new Shipment(shipmentId, list.size() + 1, rs.getString("status"), rs.getString("note"),
                    rs.getString("shipped_name"), time(rs.getTimestamp("shipped_at")),
                    rs.getString("received_name"), time(rs.getTimestamp("received_at")), rs.getString("receive_note"),
                    List.copyOf(shipmentLines.getOrDefault(shipmentId, List.of()))));
        }, ids.toArray());
        var out = new ArrayList<Request>();
        for (var h : heads) {
            long id = ((Number) h.get("request_id")).longValue();
            String city = (String) h.get("store_city");
            out.add(new Request(id, ((Number) h.get("store_id")).longValue(), (String) h.get("store_code"), (String) h.get("store_name"),
                    city, StoreRegion.regionOf(city),
                    (String) h.get("status"), (String) h.get("note"),
                    (String) h.get("requested_name"), time(h.get("requested_at")),
                    (String) h.get("reviewed_name"), time(h.get("reviewed_at")), (String) h.get("review_note"),
                    (String) h.get("shipped_name"), time(h.get("shipped_at")),
                    (String) h.get("received_name"), time(h.get("received_at")), (String) h.get("receive_note"),
                    (String) h.get("closed_name"), time(h.get("closed_at")), (String) h.get("close_note"),
                    List.copyOf(lines.getOrDefault(id, List.of())), List.copyOf(shipments.getOrDefault(id, List.of()))));
        }
        return out;
    }

    private long insert(String sql, String key, Object... args) {
        var holder = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(sql, new String[] { key });
            for (int i = 0; i < args.length; i++) {
                if (args[i] == null) ps.setNull(i + 1, java.sql.Types.VARCHAR); // 只有備註會是空的
                else ps.setObject(i + 1, args[i]);
            }
            return ps;
        }, holder);
        return Objects.requireNonNull(holder.getKey()).longValue();
    }

    private LocalDateTime now() { return LocalDateTime.now(clock).withNano(0); }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }

    private static String time(Object v) {
        if (v == null) return null;
        if (v instanceof Timestamp t) return t.toLocalDateTime().format(TIME);
        if (v instanceof LocalDateTime t) return t.format(TIME);
        return v.toString();
    }

    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
