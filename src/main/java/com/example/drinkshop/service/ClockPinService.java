package com.example.drinkshop.service;

import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 打卡密碼（064）：防止別人幫忙打卡。
 * - 員工用自己的個人帳號登入後設定（要再輸入一次登入密碼），4～6 位數字，不能是 0000、1234 這種一猜就中的。
 * - 在 POS 機打卡上下班時要輸入；連續錯 MAX_FAILED 次鎖 LOCK_MINUTES 分鐘。
 * - 店長只能把員工的打卡密碼清掉（員工忘記時），不能替別人設定；清掉會留在打卡修改紀錄。
 * 密碼用 BCrypt 存，跟登入密碼一樣；舊的 pin_hash 欄位是以前取消訂單用的，跟這個無關。
 */
@Service
public class ClockPinService {
    static final int MAX_FAILED = 5;
    static final int LOCK_MINUTES = 5;

    private final PosRepository pos;
    private final PasswordEncoder passwords;
    private final Clock clock;

    public ClockPinService(PosRepository pos, PasswordEncoder passwords, Clock clock) {
        this.pos = pos; this.passwords = passwords; this.clock = clock;
    }

    /** 檢查結果：ok＝密碼正確；不對時 message 是給員工看的原因。 */
    public record Check(boolean ok, HttpStatus status, String message) {}

    /**
     * 檢查打卡密碼。用獨立的交易（REQUIRES_NEW）：密碼錯時外面的打卡會失敗回滾，但「錯幾次」要留下來，才擋得住一直猜。
     * 呼叫的地方照 Check 決定要不要擋。要從別的 bean 呼叫（同一個 class 裡自己呼叫不會開新交易）。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Check check(long staffId, String pin) {
        var rows = pos.rows("SELECT clock_pin_hash, clock_pin_failed, clock_pin_locked_until FROM staff_account WHERE staff_id=? FOR UPDATE", staffId);
        if (rows.isEmpty()) return new Check(false, HttpStatus.BAD_REQUEST, "查無此員工");
        var row = rows.getFirst();
        String hash = (String) row.get("clock_pin_hash");
        if (hash == null)
            return new Check(false, HttpStatus.CONFLICT, "尚未設定打卡密碼：請以本人帳號登入，至「打卡」頁設定後再打卡");
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime lockedUntil = dateTime(row.get("clock_pin_locked_until"));
        if (lockedUntil != null && lockedUntil.isAfter(now)) {
            long minutes = Math.max(1, (Duration.between(now, lockedUntil).getSeconds() + 59) / 60);
            return new Check(false, HttpStatus.TOO_MANY_REQUESTS, "打卡密碼錯誤次數過多，請於 " + minutes + " 分鐘後再試，或洽店長協助");
        }
        if (pin != null && passwords.matches(pin, hash)) {
            pos.update("UPDATE staff_account SET clock_pin_failed=0, clock_pin_locked_until=NULL WHERE staff_id=?", staffId);
            return new Check(true, HttpStatus.OK, "");
        }
        int failed = ((Number) row.get("clock_pin_failed")).intValue() + 1;
        if (failed >= MAX_FAILED) {
            pos.update("UPDATE staff_account SET clock_pin_failed=0, clock_pin_locked_until=? WHERE staff_id=?",
                now.plusMinutes(LOCK_MINUTES), staffId);
            return new Check(false, HttpStatus.TOO_MANY_REQUESTS, "打卡密碼錯誤次數過多，已鎖定 " + LOCK_MINUTES + " 分鐘");
        }
        pos.update("UPDATE staff_account SET clock_pin_failed=? WHERE staff_id=?", failed, staffId);
        return new Check(false, HttpStatus.BAD_REQUEST, "打卡密碼錯誤，尚可嘗試 " + (MAX_FAILED - failed) + " 次");
    }

    /** 員工設定自己的打卡密碼：個人帳號、要再輸入登入密碼。 */
    @Transactional
    public void setOwn(Staff me, String password, String pin) {
        if ("POS".equals(me.level()) || "POS_BACK".equals(me.level()) || "HQ".equals(me.level()))
            throw ApiException.forbidden("請以員工本人帳號設定打卡密碼");
        if (password == null || !passwords.matches(password, me.passwordHash()))
            throw ApiException.bad("登入密碼不正確");
        validate(pin);
        pos.update("UPDATE staff_account SET clock_pin_hash=?, clock_pin_failed=0, clock_pin_locked_until=NULL WHERE staff_id=?",
            passwords.encode(pin), me.id());
    }

    /** 自己有沒有設定打卡密碼。 */
    public boolean isSet(long staffId) {
        var rows = pos.rows("SELECT clock_pin_hash FROM staff_account WHERE staff_id=?", staffId);
        return !rows.isEmpty() && rows.getFirst().get("clock_pin_hash") != null;
    }

    /** 店長重設（清掉）員工的打卡密碼；修改紀錄由 ShiftStaffService 寫。 */
    @Transactional
    public void clear(long staffId) {
        pos.update("UPDATE staff_account SET clock_pin_hash=NULL, clock_pin_failed=0, clock_pin_locked_until=NULL WHERE staff_id=?", staffId);
    }

    /** 4～6 位數字；不能全部同一個數字，也不能是連號（1234、987654）。 */
    static void validate(String pin) {
        if (pin == null || !pin.matches("[0-9]{4,6}")) throw ApiException.bad("打卡密碼須為 4～6 位數字");
        boolean same = pin.chars().distinct().count() == 1;
        boolean up = true, down = true;
        for (int i = 1; i < pin.length(); i++) {
            int d = pin.charAt(i) - pin.charAt(i - 1);
            if (d != 1) up = false;
            if (d != -1) down = false;
        }
        if (same || up || down) throw ApiException.bad("打卡密碼過於簡單（例如 0000、1234），請更換");
    }

    private static LocalDateTime dateTime(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDateTime t) return t;
        if (value instanceof Timestamp t) return t.toLocalDateTime();
        return LocalDateTime.parse(value.toString().replace(' ', 'T'));
    }
}
