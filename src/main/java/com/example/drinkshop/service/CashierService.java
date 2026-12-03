package com.example.drinkshop.service;

import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * POS 前台的收銀員（070）：這間店今天目前是誰在收銀。
 * - 只能選目前在班的人（今天或昨天打卡上班、還沒下班），要輸入本人的打卡密碼（錯 5 次鎖 5 分鐘，跟打卡一樣）。
 * - 換人就直接改；收銀員打卡下班（或關班時被打卡下班）後就算沒有收銀員。
 * - POS 前台結帳時把當下的收銀員記在訂單上（pos_order.cashier_staff_id）。
 */
@Service
@Transactional
public class CashierService {
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    public record Person(long staffId, String name) {}
    /** cashier：目前的收銀員（沒有就是 null）；since：從幾點開始；onDuty：可以選的人（目前在班）。 */
    public record State(boolean shiftOpen, Person cashier, String since, List<Person> onDuty) {}

    private final PosRepository repo;
    private final ClockPinService pins;
    private final CurrentStore stores;
    /** 營業日（069）：店長設的結算時間是一天的分界。 */
    @org.springframework.beans.factory.annotation.Autowired
    private BusinessDay days;
    private final Clock clock;

    public CashierService(PosRepository repo, ClockPinService pins, CurrentStore stores, Clock clock) {
        this.repo = repo; this.pins = pins; this.stores = stores; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public State state() {
        long store = stores.id();
        LocalDate date = days.today(store);
        var shift = repo.rows("SELECT status, cashier_staff_id, cashier_since FROM daily_shift WHERE store_id=? AND business_date=?", store, date);
        boolean open = !shift.isEmpty() && "OPEN".equals(shift.getFirst().get("status"));
        var onDuty = onDuty(store, date);
        Person cashier = null; String since = null;
        if (open && shift.getFirst().get("cashier_staff_id") != null) {
            long id = PosRepository.number(shift.getFirst(), "cashier_staff_id");
            cashier = onDuty.stream().filter(p -> p.staffId() == id).findFirst().orElse(null);
            Object at = shift.getFirst().get("cashier_since");
            if (cashier != null && at != null) since = toTime(at).format(HM);
        }
        return new State(open, cashier, since, onDuty);
    }

    /** 換收銀員：要開班中、這個人在班、打卡密碼對。 */
    public State set(long staffId, String pin) {
        long store = stores.id();
        LocalDate date = days.today(store);
        var shift = repo.rows("SELECT status FROM daily_shift WHERE store_id=? AND business_date=? FOR UPDATE", store, date);
        if (shift.isEmpty() || !"OPEN".equals(shift.getFirst().get("status"))) throw ApiException.conflict("還沒開班或已經關班，不能設定收銀員");
        if (onDuty(store, date).stream().noneMatch(p -> p.staffId() == staffId))
            throw ApiException.conflict("這位員工目前不在班，請先到 POS 後台打卡上班");
        // 打卡密碼走 ClockPinService 的獨立交易：錯的次數要留下來
        var result = pins.check(staffId, pin);
        if (!result.ok()) throw new ApiException(result.status(), result.message());
        repo.update("UPDATE daily_shift SET cashier_staff_id=?, cashier_since=? WHERE store_id=? AND business_date=?",
                staffId, Timestamp.valueOf(LocalDateTime.now(clock).withNano(0)), store, date);
        return state();
    }

    /** 結帳時用：這間店這天目前的收銀員（不在班了就是 null）。呼叫前請先鎖班次。 */
    @Transactional(readOnly = true)
    public Long current(long store, LocalDate date) {
        var rows = repo.rows("""
                SELECT d.cashier_staff_id FROM daily_shift d
                WHERE d.store_id=? AND d.business_date=? AND d.cashier_staff_id IS NOT NULL AND EXISTS (
                  SELECT 1 FROM shift_staff s WHERE s.store_id=d.store_id AND s.staff_id=d.cashier_staff_id
                    AND s.business_date >= ? AND s.clock_out_at IS NULL AND s.clock_out_source IS NULL)""",
                store, date, date.minusDays(1));
        return rows.isEmpty() ? null : PosRepository.number(rows.getFirst(), "cashier_staff_id");
    }

    private List<Person> onDuty(long store, LocalDate date) {
        return repo.rows("""
                SELECT DISTINCT a.staff_id, a.name FROM shift_staff s JOIN staff_account a ON a.staff_id = s.staff_id
                WHERE s.store_id=? AND s.business_date >= ? AND s.clock_out_at IS NULL AND s.clock_out_source IS NULL
                  AND a.active = TRUE ORDER BY a.name""", store, date.minusDays(1)).stream()
                .map(r -> new Person(PosRepository.number(r, "staff_id"), (String) r.get("name"))).toList();
    }

    private static LocalDateTime toTime(Object v) {
        if (v instanceof LocalDateTime t) return t;
        if (v instanceof Timestamp t) return t.toLocalDateTime();
        return LocalDateTime.parse(v.toString().replace(' ', 'T'));
    }
}
