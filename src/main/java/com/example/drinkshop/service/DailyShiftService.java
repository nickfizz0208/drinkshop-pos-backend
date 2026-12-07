package com.example.drinkshop.service;

import com.example.drinkshop.dto.ShiftClosingSummaryResponse;
import com.example.drinkshop.entity.DailyShift;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.DailyShiftRepository;
import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.repository.ShiftStaffRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.*;
import java.util.LinkedHashMap;

/** 日結分開記錄銷售、收退款與原料損耗；原料成本不代表錢櫃支出。 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class DailyShiftService {
    public static final String AUTO_CLOSE_REASON = "系統逾午夜自動收班";
    /** 店長設定的自動關店時間到了，由系統關班（069）。 */
    public static final String AUTO_CLOSE_TIMED_REASON = "系統定時自動關店";
    private final DailyShiftRepository shifts;
    private final PosRepository repo;
    private final WastageService wastage;
    private final RuleService json;
    private final Clock clock;
    private final ShiftStaffRepository shiftStaffRepo;
    /** 營業日（069）。 */
    @org.springframework.beans.factory.annotation.Autowired
    private BusinessDay days;

    public DailyShiftService(DailyShiftRepository shifts, PosRepository repo, WastageService wastage,
                             RuleService json, Clock clock, ShiftStaffRepository shiftStaffRepo) {
        this.shifts = shifts; this.repo = repo; this.wastage = wastage; this.json = json; this.clock = clock;
        this.shiftStaffRepo = shiftStaffRepo;
    }

    /** 每間店每天各自開班（052）。 */
    public DailyShift openShift(long storeId, LocalDate date, Long staffId, BigDecimal pettyCash, String rolesJson) {
        if (shifts.existsByStoreIdAndBusinessDate(storeId, date)) throw ApiException.conflict("今日已開班，不可重複開班");
        var roles = json.parse(rolesJson == null ? "[]" : rolesJson);
        if (!roles.isArray()) throw ApiException.bad("排班內容必須是 JSON 陣列");
        DailyShift shift = new DailyShift();
        shift.setStoreId(storeId); shift.setBusinessDate(date); shift.setStatus("OPEN"); shift.setOpenedBy(staffId);
        shift.setOpenedAt(LocalDateTime.now(clock)); shift.setPettyCash(Money.checked(pettyCash));
        shift.setRolesJson(json.write(roles));
        return shifts.saveAndFlush(shift);
    }

    public ShiftClosingSummaryResponse closeShift(long storeId, LocalDate date, Long staffId, BigDecimal countedCash, String diffReason) {
        return closeShift(storeId, date, staffId, countedCash, diffReason, false);
    }

    public ShiftClosingSummaryResponse closeShiftFromPos(long storeId, LocalDate date, Long staffId, BigDecimal countedCash, String diffReason) {
        return closeShift(storeId, date, staffId, countedCash, diffReason, true);
    }

    private ShiftClosingSummaryResponse closeShift(long storeId, LocalDate date, Long staffId, BigDecimal countedCash,
                                                   String diffReason, boolean requireOnDuty) {
        // 與 POS 建單、退款和原料報廢共用同一把班次鎖；等待中的交易醒來後要再確認 OPEN。
        var rows = repo.rows("SELECT * FROM daily_shift WHERE store_id=? AND business_date=? FOR UPDATE", storeId, date);
        if (rows.isEmpty()) throw ApiException.conflict("今日尚未開班，無法關班");
        if (!"OPEN".equals(rows.getFirst().get("status"))) throw ApiException.conflict("今日已關班，不可重複關班");
        if (requireOnDuty && !shiftStaffRepo.existsByStoreIdAndBusinessDateAndStaffIdAndClockOutAtIsNullAndClockOutSourceIsNull(storeId, date, staffId))
            throw ApiException.conflict("所選關班人員目前不在班，請選擇在班人員，或先完成上班打卡");
        var shift = shifts.findByStoreIdAndBusinessDate(storeId, date).orElseThrow();
        var sales = repo.one("""
            SELECT COALESCE(SUM(i.qty*i.unit_price),0) AS revenue,
                COALESCE(SUM(CASE WHEN NOT EXISTS (SELECT 1 FROM product kp WHERE kp.product_id = i.product_id AND kp.kind = 'GOODS') THEN i.qty ELSE 0 END),0) AS cups
            FROM order_item i JOIN pos_order o ON o.order_id=i.order_id
            WHERE o.store_id=? AND o.business_date=? AND i.status NOT IN ('CANCELLED','WASTED')
            """, storeId, date);
        BigDecimal revenue = new BigDecimal(sales.get("revenue").toString());
        int cups = PosRepository.integer(sales, "cups");
        var receipts = new LinkedHashMap<String,BigDecimal>();
        // paid_amount 已扣原找零；再減退款，不能再加品項售價或把非現金付款算進錢櫃。
        for (var row : repo.rows("""
            SELECT payment, SUM(paid_amount-refunded_amount) AS net
            FROM pos_order WHERE store_id=? AND business_date=? AND payment IS NOT NULL GROUP BY payment
            """, storeId, date)) receipts.put(row.get("payment").toString(), new BigDecimal(row.get("net").toString()));
        BigDecimal expected = shift.getPettyCash().add(receipts.getOrDefault("CASH", Money.ZERO));
        BigDecimal counted = Money.checked(countedCash);
        BigDecimal difference = counted.subtract(expected);
        if (difference.signum()!=0 && (diffReason==null || diffReason.isBlank()))
            throw ApiException.bad("現金" + (difference.signum()<0 ? "短少" : "溢收") + " $"
                + difference.abs().stripTrailingZeros().toPlainString()
                + "（應有 $" + expected.stripTrailingZeros().toPlainString() + "），請填寫差異原因");
        var waste = wastage.getDailyWastageSummary(storeId, date);
        LocalDateTime closedAt = LocalDateTime.now(clock);
        shift.setStatus("CLOSED"); shift.setCups(cups); shift.setExpectedCash(expected);
        shift.setCountedCash(counted); shift.setDiffReason(diffReason); shift.setClosedBy(staffId);
        shift.setClosedAt(closedAt); shift.setRevenueByPayment(json.write(receipts));
        if (shift.getRevenueByPayment() == null) shift.setRevenueByPayment("{}");
        shifts.saveAndFlush(shift);

        // 關班時強制所有在班人員打卡下班
        for (var onDutyStaff : shiftStaffRepo.findByStoreIdAndBusinessDateAndClockOutAtIsNullAndClockOutSourceIsNull(storeId, date)) {
            onDutyStaff.setClockOutAt(closedAt);
            onDutyStaff.setClockOutSource("AUTO_SHIFT_CLOSE");
            shiftStaffRepo.save(onDutyStaff);
        }
        shiftStaffRepo.flush();

        return new ShiftClosingSummaryResponse(date, "CLOSED", shift.getPettyCash(), revenue,
            waste.totalWastageCost(), expected, counted, difference, cups, diffReason,
            waste.costComplete(), waste.rawWastageEnabled());
    }

    /**
     * 處理逾期未關班的歷史班次（如超過午夜 12 點未收班）：
     * 自動結算並收班。個人工時由排班補登程序處理。所有分店一起處理，每一筆照自己的分店算（052）。
     * 有設自動關店時間的分店（069）交給 closeScheduledShifts；只有「時間到之後才重新開班」的那天照舊在這裡收。
     */
    public int closeOverdueShifts(LocalDate today) {
        // 有設結算時間、而且已經過了結算時間的分店，「今天」的班也算逾期，所以多查一天，再照各店的營業日判斷
        var overdue = shifts.findByBusinessDateBeforeAndStatus(today.plusDays(1), "OPEN");
        int count = 0;
        for (var shift : overdue) {
            LocalDate date = shift.getBusinessDate();
            long storeId = shift.getStoreId();
            if (!date.isBefore(days.today(storeId))) continue;
            var timed = repo.rows("SELECT s.auto_close_time, d.reopened_at FROM store s JOIN daily_shift d ON d.store_id = s.store_id"
                + " WHERE s.store_id=? AND d.business_date=?", storeId, date);
            LocalDateTime closedAt = date.atTime(23, 59, 59);
            if (!timed.isEmpty() && timed.getFirst().get("auto_close_time") != null) {
                LocalDateTime closeAt = autoCloseAt(date, time(timed.getFirst().get("auto_close_time")));
                closedAt = closeAt;
                LocalDateTime reopened = dateTime(timed.getFirst().get("reopened_at"));
                // 有結算時間的一定自動關店，交給 closeScheduledShifts（結算時間過了才重開的除外）
                if (reopened == null || reopened.isBefore(closeAt)) continue;
                if (reopened != null && !reopened.isBefore(closeAt)) closedAt = LocalDateTime.now(clock).withNano(0);
            }
            if (systemClose(storeId, date, closedAt, AUTO_CLOSE_REASON, false)) count++;
        }
        return count;
    }

    /**
     * 定時結算（069）：有設結算時間（auto_close_time）的分店，時間到了還沒關班就由系統關班（現金待清點），
     * 並把還在班的人打卡下班（下班時間記成結算時間）。結算時間也是營業日的分界（BusinessDay）。
     * 時間到之後才重新開班的那天不再自動關（要人關，或隔天由 closeOverdueShifts 收）。
     */
    public int closeScheduledShifts(LocalDateTime now) {
        int count = 0;
        for (var r : repo.rows("""
                SELECT d.store_id, d.business_date, d.reopened_at, s.auto_close_time FROM daily_shift d
                JOIN store s ON s.store_id = d.store_id
                WHERE d.status = 'OPEN' AND s.active = TRUE AND s.auto_close_time IS NOT NULL AND d.business_date <= ?
                ORDER BY d.store_id, d.business_date""", now.toLocalDate())) {
            LocalDate date = localDate(r.get("business_date"));
            LocalDateTime closeAt = autoCloseAt(date, time(r.get("auto_close_time")));
            if (now.isBefore(closeAt)) continue;
            LocalDateTime reopened = dateTime(r.get("reopened_at"));
            if (reopened != null && !reopened.isBefore(closeAt)) continue;
            if (systemClose(PosRepository.number(r, "store_id"), date, closeAt, AUTO_CLOSE_TIMED_REASON, true)) count++;
        }
        return count;
    }

    /** 這個營業日的結算時間點（見 BusinessDay：中午以前的時間是隔天早上結算）。 */
    public static LocalDateTime autoCloseAt(LocalDate businessDate, LocalTime time) {
        return BusinessDay.settleAt(businessDate, time);
    }

    /** 這是系統關班的原因（午夜或定時；後面可能接著店長補記的清點）。 */
    public static boolean isSystemClose(String reason) {
        return reason != null && (reason.startsWith(AUTO_CLOSE_REASON) || reason.startsWith(AUTO_CLOSE_TIMED_REASON));
    }

    /** 系統關班：照目前的訂單算營收與應有現金，實點、關班人留空（待店長清點）。clockOut：在班的人一起打卡下班。 */
    private boolean systemClose(long storeId, LocalDate date, LocalDateTime closedAt, String reason, boolean clockOut) {
        var locked = repo.rows("SELECT status FROM daily_shift WHERE store_id=? AND business_date=? FOR UPDATE", storeId, date);
        if (locked.isEmpty() || !"OPEN".equals(locked.getFirst().get("status"))) return false;
        var shift = shifts.findByStoreIdAndBusinessDate(storeId, date).orElseThrow();
        var sales = repo.one("""
            SELECT COALESCE(SUM(i.qty*i.unit_price),0) AS revenue,
                COALESCE(SUM(CASE WHEN NOT EXISTS (SELECT 1 FROM product kp WHERE kp.product_id = i.product_id AND kp.kind = 'GOODS') THEN i.qty ELSE 0 END),0) AS cups
            FROM order_item i JOIN pos_order o ON o.order_id=i.order_id
            WHERE o.store_id=? AND o.business_date=? AND i.status NOT IN ('CANCELLED','WASTED')
            """, storeId, date);
        int cups = PosRepository.integer(sales, "cups");
        var receipts = new LinkedHashMap<String, BigDecimal>();
        for (var row : repo.rows("""
            SELECT payment, SUM(paid_amount-refunded_amount) AS net
            FROM pos_order WHERE store_id=? AND business_date=? AND payment IS NOT NULL GROUP BY payment
            """, storeId, date)) {
            receipts.put(row.get("payment").toString(), new BigDecimal(row.get("net").toString()));
        }
        BigDecimal expected = shift.getPettyCash().add(receipts.getOrDefault("CASH", Money.ZERO));
        shift.setStatus("CLOSED");
        shift.setCups(cups);
        shift.setExpectedCash(expected);
        shift.setCountedCash(null);
        shift.setDiffReason(reason);
        shift.setClosedBy(null);
        shift.setClosedAt(closedAt);
        shift.setRevenueByPayment(json.write(receipts));
        if (shift.getRevenueByPayment() == null) shift.setRevenueByPayment("{}");
        shifts.saveAndFlush(shift);
        if (clockOut) {
            for (var onDuty : shiftStaffRepo.findByStoreIdAndBusinessDateAndClockOutAtIsNullAndClockOutSourceIsNull(storeId, date)) {
                // 關店後才打卡上班的（伺服器停機補關時可能發生），下班時間不能早於上班
                LocalDateTime out = onDuty.getClockInAt() != null && onDuty.getClockInAt().isAfter(closedAt) ? onDuty.getClockInAt() : closedAt;
                onDuty.setClockOutAt(out);
                onDuty.setClockOutSource("AUTO_SHIFT_CLOSE");
                shiftStaffRepo.save(onDuty);
            }
            shiftStaffRepo.flush();
        }
        return true;
    }

    private static LocalTime time(Object v) {
        if (v instanceof LocalTime t) return t;
        if (v instanceof java.sql.Time t) return t.toLocalTime();
        return LocalTime.parse(v.toString());
    }
    private static LocalDate localDate(Object v) {
        if (v instanceof LocalDate d) return d;
        if (v instanceof java.sql.Date d) return d.toLocalDate();
        return LocalDate.parse(v.toString().substring(0, 10));
    }
    private static LocalDateTime dateTime(Object v) {
        if (v == null) return null;
        if (v instanceof LocalDateTime t) return t;
        if (v instanceof java.sql.Timestamp t) return t.toLocalDateTime();
        return LocalDateTime.parse(v.toString().replace(' ', 'T'));
    }

    /**
     * 重新開班（取消關班、接續營業）
     * 清掉關班結果（關班人員、時間、杯數、應有／清點現金、差異原因、各付款方式營收），
     * 開班人員、開班時間與零用金維持原本的。之後再關班會重新計算整天的營收與現金。
     */
    public DailyShift reopenShift(long storeId, LocalDate date) {
        // 與關班共用同一把班次鎖，避免同時關班又重開
        var rows = repo.rows("SELECT status FROM daily_shift WHERE store_id=? AND business_date=? FOR UPDATE", storeId, date);
        if (rows.isEmpty()) throw new IllegalStateException("營業日 [" + date + "] 尚未開班");
        if (!"CLOSED".equals(rows.getFirst().get("status")))
            throw new IllegalStateException("營業日 [" + date + "] 仍在營業中");
        var shift = shifts.findByStoreIdAndBusinessDate(storeId, date).orElseThrow();
        shift.setStatus("OPEN");
        shift.setClosedBy(null); shift.setClosedAt(null); shift.setCups(null);
        shift.setExpectedCash(null); shift.setCountedCash(null); shift.setDiffReason(null);
        shift.setRevenueByPayment(null);
        var saved = shifts.saveAndFlush(shift);
        // 記下重新開班的時間：自動關店時間過了才重開的，那天不再自動關（069）
        repo.update("UPDATE daily_shift SET reopened_at=? WHERE store_id=? AND business_date=?", LocalDateTime.now(clock), storeId, date);
        return saved;
    }

    /** 系統關班後補記實點；使用原結算快照，且同一班次只確認一次。 */
    public DailyShift reconcileCash(long storeId, LocalDate date, Long staffId, BigDecimal countedCash, String diffReason) {
        // 分店（052）：只鎖、只改這間店這一天的班次
        var rows = repo.rows("SELECT shift_id FROM daily_shift WHERE store_id=? AND business_date=? FOR UPDATE", storeId, date);
        if (rows.isEmpty()) throw ApiException.missing("查無此營業日的班次");
        var shift = shifts.findById(PosRepository.number(rows.getFirst(), "shift_id")).orElseThrow();
        if (!"CLOSED".equals(shift.getStatus()) || !isSystemClose(shift.getDiffReason()))
            throw ApiException.conflict("僅系統關班之紀錄可補記清點");
        BigDecimal counted = Money.checked(countedCash);
        String reason = diffReason == null || diffReason.isBlank() ? "無差額" : diffReason.trim();
        String reasonSuffix = "；差異原因：" + reason;
        String base = shift.getDiffReason().startsWith(AUTO_CLOSE_TIMED_REASON) ? AUTO_CLOSE_TIMED_REASON : AUTO_CLOSE_REASON;
        if (!base.equals(shift.getDiffReason())) {
            if (staffId.equals(shift.getClosedBy()) && counted.compareTo(shift.getCountedCash()) == 0
                    && shift.getDiffReason().endsWith(reasonSuffix)) return shift;
            throw ApiException.conflict("此筆清點已由店長確認，請重新整理後查看");
        }
        if (shift.getExpectedCash() == null) throw ApiException.conflict("缺少應有現金，請先核對班次資料");
        if (counted.compareTo(shift.getExpectedCash()) != 0 && (diffReason == null || diffReason.isBlank()))
            throw ApiException.bad("現金有差異，請填寫差異原因");
        shift.setCountedCash(counted);
        shift.setClosedBy(staffId);
        shift.setDiffReason(base + "；清點確認 " + LocalDateTime.now(clock).withNano(0) + reasonSuffix);
        return shifts.saveAndFlush(shift);
    }

    @Transactional(readOnly = true)
    public DailyShift getShift(long storeId, LocalDate date) {
        return shifts.findByStoreIdAndBusinessDate(storeId, date).orElseThrow(() -> ApiException.missing("查無此營業日的班次"));
    }
}
