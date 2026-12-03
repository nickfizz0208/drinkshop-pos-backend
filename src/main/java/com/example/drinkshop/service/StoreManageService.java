package com.example.drinkshop.service;

import com.example.drinkshop.dto.StoreManageDtos.*;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 店長的店面管理（069）：只管自己的店。
 * - 自動關店時間：時間到了系統關班、在班的人打卡下班（DailyShiftService.closeScheduledShifts）。
 * - 員工帳號：只能新增店員（STAFF）；店員可以改姓名、停用／恢復、重設密碼（以前的新進帳號可以改成店員）。
 *   POS 前台、後台共用帳號是總部建分店時一起建的（071），店長只能重設密碼。店長、總部帳號由總部管。
 * 每個動作都記在分店修改紀錄（store_audit_log，總部的分店管理看得到），不記密碼。
 */
@Service
public class StoreManageService {
    /** 店長管得到的等級（列表會列出來的）。 */
    static final List<String> MANAGED = List.of("TRAINEE", "STAFF", "POS", "POS_BACK");
    /** 店長能設定的等級。 */
    static final Map<String, String> SETTABLE = new LinkedHashMap<>();
    static {
        SETTABLE.put("STAFF", "店員");
    }
    private static final Map<String, String> LABELS = Map.of("TRAINEE", "新進", "STAFF", "店員", "POS", "POS 前台", "POS_BACK", "POS 後台");
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JdbcTemplate jdbc;
    private final CurrentStore stores;
    private final PasswordEncoder passwords;
    private final Clock clock;

    public StoreManageService(JdbcTemplate jdbc, CurrentStore stores, PasswordEncoder passwords, Clock clock) {
        this.jdbc = jdbc; this.stores = stores; this.passwords = passwords; this.clock = clock;
    }

    // ---------- 自動關店時間 ----------

    @Transactional(readOnly = true)
    public Settings settings(Staff manager) {
        long store = storeOf(manager);
        return jdbc.queryForObject("SELECT store_id, code, name, auto_close_time FROM store WHERE store_id = ?", (r, n) -> {
            var t = r.getTime("auto_close_time");
            return new Settings(r.getLong("store_id"), r.getString("code"), r.getString("name"), t == null ? null : t.toLocalTime().format(HM));
        }, store);
    }

    @Transactional
    public Settings saveSettings(Staff manager, SaveSettings req) {
        long store = storeOf(manager);
        var old = settings(manager);
        String after = req.autoCloseTime();
        if (!Objects.equals(old.autoCloseTime(), after)) {
            jdbc.update("UPDATE store SET auto_close_time = ? WHERE store_id = ?", java.sql.Time.valueOf(LocalTime.parse(after)), store);
            log(store, "結算時間：" + text(old.autoCloseTime()) + " → " + text(after), manager);
        }
        return settings(manager);
    }

    private static String text(String time) { return time == null ? "未設定" : time; }

    // ---------- 員工帳號 ----------

    @Transactional(readOnly = true)
    public List<StaffRow> staff(Staff manager) {
        long store = storeOf(manager);
        return jdbc.query("""
                SELECT staff_id, username, name, level, active, clock_pin_hash IS NOT NULL AS pin_set, created_at FROM staff_account
                WHERE store_id = ? AND level IN ('TRAINEE', 'STAFF', 'POS', 'POS_BACK')
                ORDER BY active DESC, CASE level WHEN 'POS' THEN 0 WHEN 'POS_BACK' THEN 1 ELSE 2 END, staff_id
                """, (r, n) -> {
            Timestamp at = r.getTimestamp("created_at");
            return new StaffRow(r.getLong("staff_id"), r.getString("username"), r.getString("name"), r.getString("level"),
                    r.getBoolean("active"), r.getBoolean("pin_set"), at == null ? null : at.toLocalDateTime().format(AT));
        }, store);
    }

    @Transactional
    public StaffRow create(Staff manager, CreateStaff req) {
        long store = storeOf(manager);
        requireStoreActive(store);
        String username = req.username().trim();
        String name = req.name().trim();
        String level = settable(req.level());
        checkPassword(req.password(), username);
        if (count("SELECT COUNT(*) FROM staff_account WHERE LOWER(username) = ?", username.toLowerCase(Locale.ROOT)) > 0)
            throw ApiException.conflict("帳號「" + username + "」已經有人使用");
        try {
            jdbc.update("INSERT INTO staff_account (store_id, username, password_hash, name, level, active, created_at) VALUES (?, ?, ?, ?, ?, TRUE, ?)",
                    store, username, passwords.encode(req.password()), name, level, Timestamp.valueOf(LocalDateTime.now(clock)));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("帳號「" + username + "」已經有人使用");
        }
        long id = jdbc.queryForObject("SELECT staff_id FROM staff_account WHERE username = ?", Long.class, username);
        log(store, "新增員工帳號：" + username + "（" + name + "，" + LABELS.get(level) + "）", manager);
        return one(store, id);
    }

    @Transactional
    public StaffRow update(Staff manager, long staffId, UpdateStaff req) {
        long store = storeOf(manager);
        var old = lock(store, staffId);
        String name = req.name().trim();
        if (isShared(old.level())) throw ApiException.forbidden("POS 帳號只能重設密碼");
        String level = settable(req.level());
        var changes = new ArrayList<String>();
        if (!name.equals(old.name())) changes.add("姓名 " + old.name() + " → " + name);
        if (!level.equals(old.level())) changes.add("等級 " + LABELS.get(old.level()) + " → " + LABELS.get(level));
        if (changes.isEmpty()) return old;
        jdbc.update("UPDATE staff_account SET name = ?, level = ? WHERE staff_id = ?", name, level, staffId);
        log(store, "修改員工帳號 " + old.username() + "：" + String.join("、", changes), manager);
        return one(store, staffId);
    }

    /** 停用要寫原因；停用後馬上不能登入，已經登入的也立刻失效（每次請求都重新檢查帳號）。 */
    @Transactional
    public StaffRow setActive(Staff manager, long staffId, SetActive req) {
        long store = storeOf(manager);
        var old = lock(store, staffId);
        if (isShared(old.level())) throw ApiException.forbidden("POS 帳號只能重設密碼");
        boolean active = req.active();
        if (old.active() == active) return old;
        String reason = req.reason() == null || req.reason().isBlank() ? null : req.reason().trim();
        if (!active && reason == null) throw ApiException.bad("停用帳號請寫原因");
        if (active) {
            requireStoreActive(store);
            if ("TRAINEE".equals(old.level())) throw ApiException.bad("新進帳號請先改成店員再恢復");
        }
        jdbc.update("UPDATE staff_account SET active = ? WHERE staff_id = ?", active, staffId);
        String who = old.username() + "（" + old.name() + "）";
        log(store, active ? "恢復員工帳號：" + who : "停用員工帳號：" + who + "；原因：" + reason, manager);
        return one(store, staffId);
    }

    @Transactional
    public StaffRow resetPassword(Staff manager, long staffId, ResetPassword req) {
        long store = storeOf(manager);
        var old = lock(store, staffId);
        checkPassword(req.password(), old.username());
        jdbc.update("UPDATE staff_account SET password_hash = ? WHERE staff_id = ?", passwords.encode(req.password()), staffId);
        log(store, "重設員工登入密碼：" + old.username() + "（" + old.name() + "）", manager);
        return old;
    }

    // ---------- 內部 ----------

    private long storeOf(Staff actor) {
        if (!"MANAGER".equals(actor.level())) throw ApiException.forbidden("店面管理只限店長");
        return stores.of(actor).id();
    }

    private void requireStoreActive(long store) {
        if (count("SELECT COUNT(*) FROM store WHERE store_id = ? AND active = TRUE", store) == 0)
            throw ApiException.conflict("這間分店已停用");
    }

    private static String settable(String level) {
        String l = level == null ? "" : level.trim().toUpperCase(Locale.ROOT);
        if (!SETTABLE.containsKey(l)) throw ApiException.bad("只能新增店員帳號（POS 帳號由總部建分店時一起建立）");
        return l;
    }

    private static boolean isShared(String level) { return "POS".equals(level) || "POS_BACK".equals(level); }

    private static void checkPassword(String password, String username) {
        if (!password.matches(".*[A-Za-z].*") || !password.matches(".*[0-9].*")) throw ApiException.bad("密碼要同時有英文和數字");
        if (password.toLowerCase(Locale.ROOT).contains(username.toLowerCase(Locale.ROOT))) throw ApiException.bad("密碼不能包含帳號");
    }

    /** 鎖住這間店店長管得到的這個帳號；別間店、店長、總部帳號都當作找不到。 */
    private StaffRow lock(long store, long staffId) {
        var ids = jdbc.queryForList("SELECT staff_id FROM staff_account WHERE staff_id = ? AND store_id = ? AND level IN ('TRAINEE', 'STAFF', 'POS', 'POS_BACK') FOR UPDATE",
                Long.class, staffId, store);
        if (ids.isEmpty()) throw ApiException.missing("這間店沒有這個員工帳號");
        return one(store, staffId);
    }

    private StaffRow one(long store, long staffId) {
        return staff0(store).stream().filter(r -> r.staffId() == staffId).findFirst()
                .orElseThrow(() -> ApiException.missing("這間店沒有這個員工帳號"));
    }

    private List<StaffRow> staff0(long store) {
        return jdbc.query("""
                SELECT staff_id, username, name, level, active, clock_pin_hash IS NOT NULL AS pin_set, created_at FROM staff_account
                WHERE store_id = ? AND level IN ('TRAINEE', 'STAFF', 'POS', 'POS_BACK')""", (r, n) -> {
            Timestamp at = r.getTimestamp("created_at");
            return new StaffRow(r.getLong("staff_id"), r.getString("username"), r.getString("name"), r.getString("level"),
                    r.getBoolean("active"), r.getBoolean("pin_set"), at == null ? null : at.toLocalDateTime().format(AT));
        }, store);
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private void log(long store, String detail, Staff actor) {
        jdbc.update("INSERT INTO store_audit_log (store_id, action, detail, staff_id, staff_name, created_at) VALUES (?, 'UPDATE', ?, ?, ?, ?)",
                store, detail.length() > 1000 ? detail.substring(0, 1000) : detail, actor.id(), actor.name(),
                Timestamp.valueOf(LocalDateTime.now(clock)));
    }
}
