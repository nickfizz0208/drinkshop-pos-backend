package com.example.drinkshop.service;

import com.example.drinkshop.dto.WithdrawalDtos.*;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 取料登記（067）：員工從倉庫拿原物料時，在 POS 後台登記「誰、拿了什麼、多少」。
 * - POS 後台（共用帳號）登記時一定要選拿的人（在職員工本人）；店長用自己的帳號登記，沒選就是自己。
 * - 登記錯了用「作廢」（寫原因、留紀錄，不刪除）：POS 後台只能作廢今天的；店長可以作廢自己店任何一天的。
 * - 即時帳面（068）：登記就扣這間店的帳面，作廢就加回去；帳面不夠照樣登記，扣成負數＝帳面不足，給店長處理。
 * 分店：只看、只登記自己店的。
 */
@Service
public class WithdrawalService {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final CurrentStore stores;
    /** 營業日（069）：店長設的結算時間是一天的分界。 */
    @org.springframework.beans.factory.annotation.Autowired
    private BusinessDay days;
    private final InventoryLedger ledger;

    public WithdrawalService(JdbcTemplate jdbc, Clock clock, CurrentStore stores, InventoryLedger ledger) {
        this.jdbc = jdbc; this.clock = clock; this.stores = stores; this.ledger = ledger;
    }

    /** 可以登記的原料：總部使用中的（封存的不列）。 */
    @Transactional(readOnly = true)
    public List<Item> items() {
        return jdbc.query("""
                SELECT inventory_id, name, category, base_unit, pack_unit, per_pack FROM inventory
                WHERE on_sale = TRUE AND show_in_sale = TRUE ORDER BY category IS NULL, category, inventory_id
                """, (r, n) -> new Item(r.getLong("inventory_id"), r.getString("name"), r.getString("category"),
                r.getString("base_unit"), r.getString("pack_unit"), r.getBigDecimal("per_pack")));
    }

    /** 某一天（沒給＝今天）這間店的取料紀錄，新的在前。 */
    @Transactional(readOnly = true)
    public List<Row> list(Staff actor, LocalDate date) {
        long store = storeOf(actor);
        LocalDate day = date != null ? date : today();
        return rows(" WHERE w.store_id = ? AND w.business_date = ? ORDER BY w.taken_at DESC, w.withdrawal_id DESC", store, day);
    }

    @Transactional
    public List<Row> create(Staff actor, Create req) {
        long store = storeOf(actor);
        // 取料只能在 POS 後台登記；店長帳號只能查看、作廢
        if (!"POS_BACK".equals(actor.level())) throw ApiException.forbidden("取料須於 POS 後台登記");
        long takenBy = takenBy(actor, req.staffId(), store);
        var ids = new HashSet<Long>();
        for (var line : req.lines()) if (!ids.add(line.inventoryId())) throw ApiException.bad("同一原料單次僅可填寫一次");
        var active = new HashSet<Long>();
        for (var item : items()) active.add(item.inventoryId());
        for (var line : req.lines())
            if (!active.contains(line.inventoryId())) throw ApiException.bad("原料編號 " + line.inventoryId() + " 不存在或已封存");
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        LocalDate businessDate = days.today(store);
        String note = blank(req.note());
        var created = new ArrayList<Long>();
        var byItem = new TreeMap<Long, Long>(); // 原料編號 → 取料編號；扣帳面時照原料編號順序鎖，避免死結
        for (var line : req.lines()) {
            var holder = new org.springframework.jdbc.support.GeneratedKeyHolder();
            jdbc.update(con -> {
                var ps = con.prepareStatement("""
                        INSERT INTO material_withdrawal (store_id, business_date, inventory_id, qty, taken_by, recorded_by, taken_at, note)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)""", new String[] { "withdrawal_id" });
                ps.setLong(1, store); ps.setObject(2, businessDate); ps.setLong(3, line.inventoryId()); ps.setBigDecimal(4, line.qty());
                ps.setLong(5, takenBy); ps.setLong(6, actor.id()); ps.setTimestamp(7, Timestamp.valueOf(now)); ps.setString(8, note);
                return ps;
            }, holder);
            long id = Objects.requireNonNull(holder.getKey()).longValue();
            created.add(id);
            byItem.put(line.inventoryId(), id);
        }
        String takenName = jdbc.queryForObject("SELECT name FROM staff_account WHERE staff_id = ?", String.class, takenBy);
        var qtyOf = new HashMap<Long, java.math.BigDecimal>();
        for (var line : req.lines()) qtyOf.put(line.inventoryId(), line.qty());
        for (var e : byItem.entrySet())
            ledger.adjust(store, e.getKey(), qtyOf.get(e.getKey()).negate(), InventoryLedger.Type.WITHDRAW, e.getValue(),
                    actor.id(), "取料：" + takenName);
        String in = String.join(",", Collections.nCopies(created.size(), "?"));
        return rows(" WHERE w.withdrawal_id IN (" + in + ") ORDER BY w.withdrawal_id", created.toArray());
    }

    /** 作廢（不刪除）：POS 後台只能作廢今天的，店長可以作廢任何一天；已經作廢的不能再作廢。 */
    @Transactional
    public Row voidRow(Staff actor, long id, String reason) {
        long store = storeOf(actor);
        var found = jdbc.queryForList("SELECT business_date, voided_at, inventory_id, qty FROM material_withdrawal WHERE withdrawal_id = ? AND store_id = ? FOR UPDATE",
                id, store);
        if (found.isEmpty()) throw ApiException.missing("查無此筆取料紀錄");
        if (found.get(0).get("voided_at") != null) throw ApiException.conflict("此筆紀錄已作廢");
        LocalDate day = date(found.get(0).get("business_date"));
        if (!"MANAGER".equals(actor.level()) && !today().equals(day)) throw ApiException.forbidden("僅可作廢今日紀錄，先前紀錄請洽店長");
        jdbc.update("UPDATE material_withdrawal SET voided_by = ?, voided_at = ?, void_reason = ? WHERE withdrawal_id = ?",
                actor.id(), Timestamp.valueOf(LocalDateTime.now(clock).withNano(0)), reason.trim(), id);
        ledger.adjust(store, ((Number) found.get(0).get("inventory_id")).longValue(),
                new java.math.BigDecimal(found.get(0).get("qty").toString()), InventoryLedger.Type.WITHDRAW_VOID, id,
                actor.id(), "取料作廢：" + reason.trim());
        return rows(" WHERE w.withdrawal_id = ?", id).get(0);
    }

    // ---------- 內部 ----------

    /** 只有 POS 後台、店長可以用（SecurityConfig 也擋）；兩種都要有分店。登記只限 POS 後台（create 再擋）。 */
    private long storeOf(Staff actor) {
        if (!"POS_BACK".equals(actor.level()) && !"MANAGER".equals(actor.level()))
            throw ApiException.forbidden("取料登記僅限 POS 後台或店長");
        return stores.of(actor).id();
    }

    /** 拿的人：一定要選，要是這間店的在職員工本人（店長也可以，不能是共用帳號）。 */
    private long takenBy(Staff actor, Long picked, long store) {
        if (picked == null) throw ApiException.bad("請選擇領取員工");
        if (jdbc.queryForList("SELECT 1 FROM staff_account WHERE staff_id = ? AND store_id = ? AND active = TRUE AND level NOT IN ('POS', 'POS_BACK', 'HQ')",
                picked, store).isEmpty())
            throw ApiException.bad("領取人員須為本分店在職員工");
        return picked;
    }

    private List<Row> rows(String where, Object... args) {
        return jdbc.query("""
                SELECT w.*, i.name, i.base_unit, i.pack_unit, i.per_pack,
                       t.name AS taken_name, r.name AS recorded_name, v.name AS voided_name
                FROM material_withdrawal w
                JOIN inventory i ON i.inventory_id = w.inventory_id
                JOIN staff_account t ON t.staff_id = w.taken_by
                JOIN staff_account r ON r.staff_id = w.recorded_by
                LEFT JOIN staff_account v ON v.staff_id = w.voided_by
                """ + where, (rs, n) -> new Row(rs.getLong("withdrawal_id"), date(rs.getObject("business_date")).toString(),
                rs.getLong("inventory_id"), rs.getString("name"), rs.getString("base_unit"), rs.getString("pack_unit"),
                rs.getBigDecimal("per_pack"), rs.getBigDecimal("qty"), rs.getLong("taken_by"), rs.getString("taken_name"),
                rs.getString("recorded_name"), time(rs.getTimestamp("taken_at")), rs.getString("note"),
                rs.getTimestamp("voided_at") != null, rs.getString("voided_name"), time(rs.getTimestamp("voided_at")),
                rs.getString("void_reason")), args);
    }

    private LocalDate today() { return days.today(stores.id()); }

    private static LocalDate date(Object v) {
        if (v instanceof java.sql.Date d) return d.toLocalDate();
        if (v instanceof LocalDate d) return d;
        return LocalDate.parse(v.toString().substring(0, 10));
    }

    private static String time(Timestamp t) { return t == null ? null : t.toLocalDateTime().format(TIME); }

    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
