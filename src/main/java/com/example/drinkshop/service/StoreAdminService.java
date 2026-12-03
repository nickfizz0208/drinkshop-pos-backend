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
    private final HereService here;
    private final org.springframework.security.crypto.password.PasswordEncoder passwords;

    public StoreAdminService(JdbcTemplate jdbc, Clock clock, HereService here,
                             org.springframework.security.crypto.password.PasswordEncoder passwords) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.here = here;
        this.passwords = passwords;
    }

    /**
     * 總部替分店新增店長帳號（等級 MANAGER、屬於這間店）。帳號不分大小寫不能重複；停用的分店不能新增。
     * 密碼用 BCrypt 存；會在分店修改紀錄記下「新增店長帳號」（不記密碼）。
     */
    @Transactional
    public StoreDetail createManager(long storeId, CreateManagerRequest req, Staff actor) {
        StoreRow store = one(storeId);
        if (!store.active()) throw ApiException.conflict("這間分店已停用，請先重新啟用再新增帳號");
        String username = req.username().trim();
        String name = req.name().trim();
        String password = req.password();
        if (!password.matches(".*[A-Za-z].*") || !password.matches(".*[0-9].*"))
            throw ApiException.bad("密碼要同時有英文和數字");
        if (password.toLowerCase(Locale.ROOT).contains(username.toLowerCase(Locale.ROOT)))
            throw ApiException.bad("密碼不能包含帳號");
        if (count("SELECT COUNT(*) FROM staff_account WHERE LOWER(username) = ?", username.toLowerCase(Locale.ROOT)) > 0)
            throw ApiException.conflict("帳號「" + username + "」已經有人使用");
        try {
            jdbc.update("INSERT INTO staff_account (store_id, username, password_hash, name, level, active) VALUES (?, ?, ?, ?, 'MANAGER', TRUE)",
                    storeId, username, passwords.encode(password), name);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("帳號「" + username + "」已經有人使用");
        }
        log(storeId, "UPDATE", "新增店長帳號：" + username + "（" + name + "）", actor);
        return detail(storeId);
    }

    /**
     * 停用或重新啟用這間店的店長帳號。停用要寫原因；停用後馬上不能登入，已經登入的也會立刻失效（每次請求都檢查）。
     * 已經是那個狀態就不動、不記錄。停用的分店不能重新啟用帳號。
     */
    @Transactional
    public StoreDetail setManagerActive(long storeId, long staffId, ManagerActiveRequest req, Staff actor) {
        StoreRow store = one(storeId);
        var rows = jdbc.queryForList("SELECT username, name, active FROM staff_account WHERE staff_id = ? AND store_id = ? AND level = 'MANAGER'",
                staffId, storeId);
        if (rows.isEmpty()) throw ApiException.missing("這間分店沒有這個店長帳號");
        var row = rows.get(0);
        boolean active = req.active();
        boolean now = Boolean.TRUE.equals(row.get("active")) || (row.get("active") instanceof Number n && n.intValue() == 1);
        if (now == active) return detail(storeId);
        String reason = blank(req.reason());
        if (!active && reason == null) throw ApiException.bad("停用帳號請寫原因");
        if (active && !store.active()) throw ApiException.conflict("這間分店已停用，請先重新啟用分店");
        jdbc.update("UPDATE staff_account SET active = ? WHERE staff_id = ?", active, staffId);
        String who = row.get("username") + "（" + row.get("name") + "）";
        log(storeId, "UPDATE", (active ? "重新啟用店長帳號：" + who : "停用店長帳號：" + who + "；原因：" + reason), actor);
        return detail(storeId);
    }

    private List<ManagerRow> managers(long storeId) {
        return jdbc.query("""
                SELECT staff_id, username, name, active, created_at FROM staff_account
                WHERE store_id = ? AND level = 'MANAGER' ORDER BY active DESC, staff_id
                """, (r, n) -> new ManagerRow(r.getLong("staff_id"), r.getString("username"), r.getString("name"),
                r.getBoolean("active"), time(r.getTimestamp("created_at"))), storeId);
    }

    /**
     * 外送起點座標：
     * - 有給 lat／lng（總部在地圖上微調過）→ 照給的存。
     * - 沒給、沒有地址 → 空的（外送用系統預設起點）。
     * - 沒給、地址和縣市都沒改、原本有座標 → 沿用原本的（不會蓋掉之前微調過的位置）。
     * - 其他（新地址）→ 後端用 HERE 依「縣市＋地址」自動找座標；找不到或地圖服務不能用就留空，不擋儲存。
     */
    private BigDecimal[] coordsFor(String city, String address, BigDecimal lat, BigDecimal lng, StoreRow old) {
        if (lat != null && lng != null) return new BigDecimal[] { lat, lng };
        if (address == null) return new BigDecimal[] { null, null };
        if (old != null && address.equals(old.address()) && city.equals(old.city()) && old.lat() != null && old.lng() != null)
            return new BigDecimal[] { old.lat(), old.lng() };
        try {
            var geo = here.geocode(geocodeQuery(city, address));
            return new BigDecimal[] { geo.lat(), geo.lng() };
        } catch (RuntimeException notFound) {
            return new BigDecimal[] { null, null };
        }
    }

    /** 地址裡沒有縣市就補在前面，HERE 比較找得準（台、臺都算同一個）。 */
    public static String geocodeQuery(String city, String address) {
        if (city == null || city.isBlank()) return address;
        String norm = address.replace('台', '臺');
        return norm.contains(city.replace('台', '臺')) ? address : city + address;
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
        return new StoreDetail(one(storeId), logs(storeId), managers(storeId));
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
        var xy = coordsFor(city, blank(req.address()), req.lat(), req.lng(), null);
        if (count("SELECT COUNT(*) FROM store WHERE code = ?", code) > 0) throw ApiException.conflict("代碼 " + code + " 已經有分店使用");
        if (count("SELECT COUNT(*) FROM store WHERE name = ?", name) > 0) throw ApiException.conflict("已經有分店叫「" + name + "」");
        // POS 前台、後台共用帳號跟著分店一起建（071）
        String front = posUsername(code, "pos"), back = posUsername(code, "back");
        String posPassword = req.posPassword();
        if (!posPassword.matches(".*[A-Za-z].*") || !posPassword.matches(".*[0-9].*")) throw ApiException.bad("POS 密碼要同時有英文和數字");
        for (String u : List.of(front, back)) {
            if (posPassword.toLowerCase(Locale.ROOT).contains(u)) throw ApiException.bad("POS 密碼不能包含帳號");
            if (count("SELECT COUNT(*) FROM staff_account WHERE LOWER(username) = ?", u) > 0)
                throw ApiException.conflict("帳號「" + u + "」已經有人使用，請換一個分店代碼");
        }
        try {
            jdbc.update("INSERT INTO store (code, name, city, address, phone, lat, lng, active) VALUES (?, ?, ?, ?, ?, ?, ?, TRUE)",
                    code, name, city, blank(req.address()), blank(req.phone()), xy[0], xy[1]);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("代碼或名稱已經有分店使用");
        }
        long id = jdbc.queryForObject("SELECT store_id FROM store WHERE code = ?", Long.class, code);
        String hash = passwords.encode(posPassword);
        jdbc.update("INSERT INTO staff_account (store_id, username, password_hash, name, level, active) VALUES (?, ?, ?, ?, 'POS', TRUE)",
                id, front, hash, name + " POS 前台");
        jdbc.update("INSERT INTO staff_account (store_id, username, password_hash, name, level, active) VALUES (?, ?, ?, ?, 'POS_BACK', TRUE)",
                id, back, hash, name + " POS 後台");
        log(id, "CREATE", "新增分店 " + code + " " + name + "（" + city + "）；POS 帳號：" + front + "（前台）、" + back + "（後台）", actor);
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
        var xy = coordsFor(city, address, req.lat(), req.lng(), old);
        if (!name.equals(old.name()) && count("SELECT COUNT(*) FROM store WHERE name = ? AND store_id <> ?", name, storeId) > 0)
            throw ApiException.conflict("已經有分店叫「" + name + "」");

        List<String> changes = new ArrayList<>();
        diff(changes, "名稱", old.name(), name);
        diff(changes, "縣市", old.city(), city);
        diff(changes, "地址", old.address(), address);
        diff(changes, "電話", old.phone(), phone);
        diff(changes, "座標", coords(old.lat(), old.lng()), coords(xy[0], xy[1]));
        if (changes.isEmpty()) return detail(storeId);

        try {
            jdbc.update("UPDATE store SET name = ?, city = ?, address = ?, phone = ?, lat = ?, lng = ?, updated_at = ? WHERE store_id = ?",
                    name, city, address, phone, xy[0], xy[1], Timestamp.valueOf(LocalDateTime.now(clock)), storeId);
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

    /** POS 共用帳號的帳號名稱：分店代碼小寫＋_pos／_back（071）。 */
    static String posUsername(String code, String suffix) { return code.toLowerCase(Locale.ROOT) + "_" + suffix; }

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
