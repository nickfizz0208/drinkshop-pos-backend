package com.example.drinkshop.service;

import com.example.drinkshop.dto.StoreAdminDtos.*;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 總部分店管理（055）：新增、修改、停用／重新啟用分店，每一次異動寫一筆 store_audit_log。
 * 分店不能刪除（底下有訂單、日結、會員）；代碼建立後不能改（新訂單編號以代碼開頭）。
 */
@Service
public class StoreAdminService {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String SELECT = """
            SELECT s.store_id, s.code, s.name, s.city, s.address, s.phone, s.lat, s.lng, s.active, s.created_at, s.updated_at,
                   (SELECT COUNT(*) FROM staff_account a WHERE a.store_id = s.store_id AND a.active = TRUE) AS staff_count,
                   (SELECT d.status FROM daily_shift d WHERE d.store_id = s.store_id AND d.business_date = ?) AS today_shift
            FROM store s
            """;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public StoreAdminService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** 全部分店，依區域、縣市、store_id 排序（和報表的分店選單一樣）。 */
    @Transactional(readOnly = true)
    public List<StoreRow> list() {
        List<StoreRow> rows = jdbc.query(SELECT, (r, n) -> row(r), LocalDate.now(clock));
        List<StoreRow> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparingInt((StoreRow s) -> StoreRegion.regionOrder(s.region()))
                .thenComparingInt(s -> StoreRegion.cityOrder(s.city()))
                .thenComparingLong(StoreRow::storeId));
        return sorted;
    }

    @Transactional(readOnly = true)
    public StoreDetail detail(long storeId) {
        return new StoreDetail(one(storeId), logs(storeId));
    }

    public List<CityOption> cities() {
        return StoreRegion.CITIES.stream().map(c -> new CityOption(c, StoreRegion.regionOf(c))).toList();
    }

    @Transactional
    public StoreDetail create(CreateRequest req, Staff actor) {
        String code = req.code().trim().toUpperCase(Locale.ROOT);
        String name = req.name().trim();
        String city = city(req.city());
        requireBothOrNone(req.lat(), req.lng());
        if (count("SELECT COUNT(*) FROM store WHERE code = ?", code) > 0) throw ApiException.conflict("代碼 " + code + " 已經有分店使用");
        if (count("SELECT COUNT(*) FROM store WHERE name = ?", name) > 0) throw ApiException.conflict("已經有分店叫「" + name + "」");
        try {
            jdbc.update("INSERT INTO store (code, name, city, address, phone, lat, lng, active) VALUES (?, ?, ?, ?, ?, ?, ?, TRUE)",
                    code, name, city, blank(req.address()), blank(req.phone()), req.lat(), req.lng());
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("代碼或名稱已經有分店使用");
        }
        long id = jdbc.queryForObject("SELECT store_id FROM store WHERE code = ?", Long.class, code);
        log(id, "CREATE", "新增分店 " + code + " " + name + "（" + city + "）", actor);
        return detail(id);
    }

    @Transactional
    public StoreDetail update(long storeId, UpdateRequest req, Staff actor) {
        StoreRow old = one(storeId);
        String name = req.name().trim();
        String city = city(req.city());
        String address = blank(req.address());
        String phone = blank(req.phone());
        requireBothOrNone(req.lat(), req.lng());
        if (!name.equals(old.name()) && count("SELECT COUNT(*) FROM store WHERE name = ? AND store_id <> ?", name, storeId) > 0)
            throw ApiException.conflict("已經有分店叫「" + name + "」");

        List<String> changes = new ArrayList<>();
        diff(changes, "名稱", old.name(), name);
        diff(changes, "縣市", old.city(), city);
        diff(changes, "地址", old.address(), address);
        diff(changes, "電話", old.phone(), phone);
        diff(changes, "座標", coords(old.lat(), old.lng()), coords(req.lat(), req.lng()));
        if (changes.isEmpty()) return detail(storeId);

        try {
            jdbc.update("UPDATE store SET name = ?, city = ?, address = ?, phone = ?, lat = ?, lng = ?, updated_at = ? WHERE store_id = ?",
                    name, city, address, phone, req.lat(), req.lng(), Timestamp.valueOf(LocalDateTime.now(clock)), storeId);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("已經有分店叫「" + name + "」");
        }
        log(storeId, "UPDATE", String.join("；", changes), actor);
        return detail(storeId);
    }

    /** 停用或重新啟用。停用要寫原因；已經是那個狀態就不動、不記錄。 */
    @Transactional
    public StoreDetail setActive(long storeId, ActiveRequest req, Staff actor) {
        StoreRow old = one(storeId);
        boolean active = req.active();
        String reason = blank(req.reason());
        if (old.active() == active) return detail(storeId);
        if (!active && reason == null) throw ApiException.bad("停用分店請寫原因");
        jdbc.update("UPDATE store SET active = ?, updated_at = ? WHERE store_id = ?",
                active, Timestamp.valueOf(LocalDateTime.now(clock)), storeId);
        log(storeId, active ? "ACTIVATE" : "DEACTIVATE", reason, actor);
        return detail(storeId);
    }

    // ---- 內部 ----

    private StoreRow one(long storeId) {
        List<StoreRow> rows = jdbc.query(SELECT + " WHERE s.store_id = ?", (r, n) -> row(r), LocalDate.now(clock), storeId);
        if (rows.isEmpty()) throw ApiException.missing("找不到這間分店");
        return rows.get(0);
    }

    private List<AuditLog> logs(long storeId) {
        return jdbc.query("""
                SELECT log_id, action, detail, staff_name, created_at FROM store_audit_log
                WHERE store_id = ? ORDER BY created_at DESC, log_id DESC LIMIT 100
                """, (r, n) -> new AuditLog(r.getLong("log_id"), r.getString("action"), r.getString("detail"),
                r.getString("staff_name"), time(r.getTimestamp("created_at"))), storeId);
    }

    private void log(long storeId, String action, String detail, Staff actor) {
        String text = detail == null ? null : (detail.length() > 1000 ? detail.substring(0, 1000) : detail);
        jdbc.update("INSERT INTO store_audit_log (store_id, action, detail, staff_id, staff_name, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                storeId, action, text, actor == null ? null : actor.id(), actor == null ? null : actor.name(),
                Timestamp.valueOf(LocalDateTime.now(clock)));
    }

    private static StoreRow row(java.sql.ResultSet r) throws java.sql.SQLException {
        String city = StoreRegion.normalizeCity(r.getString("city"));
        return new StoreRow(r.getLong("store_id"), r.getString("code"), r.getString("name"), city, StoreRegion.regionOf(city),
                r.getString("address"), r.getString("phone"), r.getBigDecimal("lat"), r.getBigDecimal("lng"),
                r.getBoolean("active"), r.getInt("staff_count"), r.getString("today_shift"),
                time(r.getTimestamp("created_at")), time(r.getTimestamp("updated_at")));
    }

    private static String city(String raw) {
        String city = StoreRegion.normalizeCity(raw);
        if (city == null || !StoreRegion.CITIES.contains(city)) throw ApiException.bad("請從清單選擇縣市");
        return city;
    }

    private static void requireBothOrNone(BigDecimal lat, BigDecimal lng) {
        if ((lat == null) != (lng == null)) throw ApiException.bad("緯度、經度要一起填，或一起留空");
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String coords(BigDecimal lat, BigDecimal lng) {
        return lat == null || lng == null ? null : lat.stripTrailingZeros().toPlainString() + ", " + lng.stripTrailingZeros().toPlainString();
    }

    private static void diff(List<String> changes, String label, String before, String after) {
        if (!Objects.equals(before, after))
            changes.add(label + "：" + (before == null ? "（空）" : before) + " → " + (after == null ? "（空）" : after));
    }

    private static String time(Timestamp t) {
        return t == null ? null : t.toLocalDateTime().format(TIME);
    }
}
