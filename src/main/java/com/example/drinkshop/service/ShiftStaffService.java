package com.example.drinkshop.service;

import com.example.drinkshop.entity.DailyShift;
import com.example.drinkshop.dto.ShiftStaffDtos.Response;
import com.example.drinkshop.dto.ShiftStaffDtos.Update;
import com.example.drinkshop.entity.ShiftStaff;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.DailyShiftRepository;
import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.repository.ShiftStaffRepository;
import com.example.drinkshop.repository.StaffScheduleRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 上下班打卡。打卡選名字並輸入本人的打卡密碼（064，防止代打卡）；修改、刪除紀錄限店長以上（店長需用自己的帳號登入）。
 * 店長修改、刪除打卡紀錄、重設打卡密碼都要填原因，寫進 shift_staff_audit_log（064），店長、總部查得到。
 * 必須當天已開班（daily_shift 為 OPEN）才能上班打卡；同一人還在班時不能重複上班打卡。
 * 隱私：店長看得到所有人的紀錄；其他人只看得到「目前在班的人」和自己的紀錄（工時與薪資相關）。
 * 分店（052）：只看、只改目前登入帳號那間店的紀錄；打卡的人也必須是這間店的員工。總部帳號不能用。
 */
@Service
@Transactional
public class ShiftStaffService {
    private static final Set<String> MANAGER_LEVELS = Set.of("MANAGER");

    private final ShiftStaffRepository shiftStaff;
    private final DailyShiftRepository shifts;
    private final StaffScheduleRepository schedules;
    private final OrderService orders;
    private final PosRepository pos;
    private final Clock clock;
    private final CurrentStore stores;
    /** 營業日（069）：店長設的結算時間是一天的分界。 */
    @org.springframework.beans.factory.annotation.Autowired
    private BusinessDay days;
    private final ClockPinService pins;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public ShiftStaffService(ShiftStaffRepository shiftStaff, DailyShiftRepository shifts,
            StaffScheduleRepository schedules, OrderService orders, PosRepository pos, Clock clock, CurrentStore stores,
            ClockPinService pins) {
        this.pins = pins;
        this.shiftStaff = shiftStaff;
        this.shifts = shifts;
        this.schedules = schedules;
        this.orders = orders;
        this.pos = pos;
        this.clock = clock;
        this.stores = stores;
    }

    public LocalDate today() {
        // 營業日（069）：照這間店的結算時間；總部帳號沒有分店，照日曆
        return stores.find().map(s -> days.today(s.id())).orElse(LocalDate.now(clock));
    }

    // ---------- 打卡 ----------

    public Response clockIn(long staffId, String pin) {
        long store = stores.id();
        requireActiveStaff(staffId);
        requirePin(staffId, pin);
        var date = today();
        var shift = pos.rows("SELECT status FROM daily_shift WHERE store_id=? AND business_date=? FOR UPDATE", store, date);
        if (shift.isEmpty()) throw ApiException.conflict("無法打卡：尚未開始營業");
        if (!"OPEN".equals(shift.getFirst().get("status")))
            throw ApiException.conflict("無法打卡：本日已經結束營業");
        if (shiftStaff.findFirstByStaffIdAndBusinessDateGreaterThanEqualAndClockOutAtIsNullAndClockOutSourceIsNullOrderByClockInAtDesc(staffId, today().minusDays(1)).isPresent())
            throw ApiException.conflict("這位員工已經在班，請先打卡下班");
        return toResponse(shiftStaff.saveAndFlush(new ShiftStaff(store, date, staffId, LocalDateTime.now(clock))));
    }

    public Response clockOut(long staffId, String pin) {
        long store = stores.id();
        requireStaffOfStore(staffId);
        requirePin(staffId, pin);
        var candidate = shiftStaff.findFirstByStaffIdAndBusinessDateGreaterThanEqualAndClockOutAtIsNullAndClockOutSourceIsNullOrderByClockInAtDesc(staffId, today().minusDays(1))
                .orElseThrow(() -> ApiException.conflict("這位員工目前不在班"));
        pos.rows("SELECT status FROM daily_shift WHERE store_id=? AND business_date=? FOR UPDATE", store, candidate.getBusinessDate());
        int changed = pos.update("""
            UPDATE shift_staff SET clock_out_at=?, clock_out_source='SELF'
            WHERE shift_staff_id=? AND clock_out_at IS NULL AND clock_out_source IS NULL
            """, LocalDateTime.now(clock), candidate.getId());
        if (changed == 0) throw ApiException.conflict("這位員工目前不在班");
        entityManager.refresh(candidate);
        return toResponse(candidate);
    }

    // ---------- 查詢 ----------

    /** 目前在班的人（今天、還沒打卡下班）。 */
    @Transactional(readOnly = true)
    public List<Response> onDuty() {
        return toResponses(shiftStaff.findByStoreIdAndBusinessDateAndClockOutAtIsNullAndClockOutSourceIsNullOrderByClockInAtAsc(stores.id(), today()));
    }

    /** 某營業日的打卡紀錄（不填為今天）。店長看全部，其他人只看自己的。 */
    @Transactional(readOnly = true)
    public List<Response> list(LocalDate date, String username) {
        var viewer = orders.actor(username);
        boolean manager = MANAGER_LEVELS.contains(viewer.level());
        var filtered = shiftStaff.findByStoreIdAndBusinessDateOrderByClockInAtAsc(stores.id(), date == null ? today() : date).stream()
                .filter(s -> manager || s.getStaffId().equals(viewer.id()))
                .toList();
        return toResponses(filtered);
    }

    /** 自己某個月的打卡紀錄（我的紀錄）。 */
    @Transactional(readOnly = true)
    public List<Response> mine(java.time.YearMonth month, String username) {
        var me = orders.actor(username);
        var m = month == null ? java.time.YearMonth.from(today()) : month;
        return toResponses(shiftStaff.findByStoreIdAndStaffIdAndBusinessDateBetweenOrderByBusinessDateDescClockInAtDescIdDesc(stores.id(), me.id(), m.atDay(1), m.atEndOfMonth()));
    }

    /** 店長查詢某月份打卡紀錄（可指定特定員工，未指定查全員）。 */
    @Transactional(readOnly = true)
    public List<Response> monthly(java.time.YearMonth month, Long staffId, String username) {
        requireManager(username);
        long store = stores.id();
        var m = month == null ? java.time.YearMonth.from(today()) : month;
        LocalDate from = m.atDay(1), to = m.atEndOfMonth();
        List<ShiftStaff> records;
        if (staffId != null) {
            records = shiftStaff.findByStoreIdAndStaffIdAndBusinessDateBetweenOrderByBusinessDateDescClockInAtDescIdDesc(store, staffId, from, to);
        } else {
            records = shiftStaff.findByStoreIdAndBusinessDateBetweenOrderByBusinessDateDescClockInAtDescIdDesc(store, from, to);
        }
        return toResponses(records);
    }

    /** 打卡頁：今天開班狀態＋今天的紀錄。店長看全部；其他人只看「在班中的人」和自己的紀錄。 */
    @Transactional(readOnly = true)
    public com.example.drinkshop.dto.ShiftStaffDtos.Today todayStatus(String username) {
        var viewer = orders.actor(username);
        boolean manager = MANAGER_LEVELS.contains(viewer.level());
        var date = today();
        long store = stores.id();
        String status = shifts.findByStoreIdAndBusinessDate(store, date).map(s -> s.getStatus().toUpperCase()).orElse("NONE");
        var filtered = new java.util.ArrayList<>(shiftStaff.findByStoreIdAndBusinessDateOrderByClockInAtAsc(store, date).stream()
                .filter(s -> manager || s.isOnDuty() || s.getStaffId().equals(viewer.id()))
                .toList());
        if (isPos(viewer)) filtered.addAll(shiftStaff.findByStoreIdAndBusinessDateAndClockOutAtIsNullAndClockOutSourceIsNull(store, date.minusDays(1)));
        return new com.example.drinkshop.dto.ShiftStaffDtos.Today(date, status, toResponses(filtered), manager);
    }

    /** 給其他功能使用（例如 checklist 打勾）：這位員工今天是否在班。 */
    @Transactional(readOnly = true)
    public boolean isOnDuty(long staffId) {
        return shiftStaff.existsByStoreIdAndBusinessDateAndStaffIdAndClockOutAtIsNullAndClockOutSourceIsNull(stores.id(), today(), staffId);
    }

    // ---------- 店長修改 ----------

    public Response update(long id, Update request, String username) {
        var manager = requireManager(username);
        var record = find(id);
        String why = requireReason(request.reason());
        pos.rows("SELECT status FROM daily_shift WHERE store_id=? AND business_date=? FOR UPDATE", record.getStoreId(), record.getBusinessDate());
        entityManager.refresh(record);
        var oldIn = record.getClockInAt();
        var oldOut = record.getClockOutAt();
        if (request.clockOutAt() != null && request.clockOutAt().isBefore(request.clockInAt()))
            throw ApiException.bad("下班時間不能早於上班時間");
        // 改回「還在班」時，不能跟同一人同一天另一筆在班紀錄重複
        if (request.clockOutAt() == null && !record.isOnDuty()
                && shiftStaff.existsByStoreIdAndBusinessDateAndStaffIdAndClockOutAtIsNullAndClockOutSourceIsNull(record.getStoreId(),
                        record.getBusinessDate(), record.getStaffId()))
            throw ApiException.conflict("這位員工已經有一筆在班紀錄");
        record.setClockInAt(request.clockInAt());
        record.setClockOutAt(request.clockOutAt());
        record.setClockOutSource(null);
        record.setUpdatedBy(manager.id());
        record.setUpdatedAt(LocalDateTime.now(clock));
        var saved = shiftStaff.saveAndFlush(record);
        audit("UPDATE", record, oldIn, oldOut, request.clockInAt(), request.clockOutAt(), why, manager.id());
        return toResponse(saved);
    }

    public void delete(long id, String reason, String username) {
        var manager = requireManager(username);
        var record = find(id);   // 先找紀錄：別間店的當作找不到
        String why = requireReason(reason);
        audit("DELETE", record, record.getClockInAt(), record.getClockOutAt(), null, null, why, manager.id());
        shiftStaff.delete(record);
    }

    // ---------- 打卡密碼（064） ----------

    /** 打卡密碼檢查走 ClockPinService 的獨立交易：錯的次數要留下來，打卡本身照樣失敗。 */
    private void requirePin(long staffId, String pin) {
        var result = pins.check(staffId, pin);
        if (!result.ok()) throw new ApiException(result.status(), result.message());
    }

    /** 員工設定自己的打卡密碼。 */
    public void setOwnPin(String username, String password, String pin) {
        pins.setOwn(actor(username), password, pin);
    }

    /** 自己有沒有設定打卡密碼。 */
    @Transactional(readOnly = true)
    public boolean ownPinSet(String username) {
        return pins.isSet(actor(username).id());
    }

    /** 店長重設（清掉）這間店員工的打卡密碼，要填原因，留在修改紀錄。 */
    public void resetPin(long staffId, String reason, String username) {
        var manager = requireManager(username);
        String why = requireReason(reason);
        requireStaffOfStore(staffId);
        pins.clear(staffId);
        pos.update("""
            INSERT INTO shift_staff_audit_log(store_id,action,shift_staff_id,staff_id,business_date,reason,changed_by,changed_at)
            VALUES (?,'PIN_RESET',NULL,?,NULL,?,?,?)
            """, stores.id(), staffId, why, manager.id(), LocalDateTime.now(clock));
    }

    // ---------- 修改紀錄（064） ----------

    /** 店長修改、刪除的紀錄：時間前後、原因、誰改的。只新增不修改。 */
    private void audit(String action, ShiftStaff record, LocalDateTime oldIn, LocalDateTime oldOut,
                       LocalDateTime newIn, LocalDateTime newOut, String reason, long by) {
        pos.update("""
            INSERT INTO shift_staff_audit_log(store_id,action,shift_staff_id,staff_id,business_date,
              old_clock_in_at,old_clock_out_at,new_clock_in_at,new_clock_out_at,reason,changed_by,changed_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
            """, record.getStoreId(), action, record.getId(), record.getStaffId(), record.getBusinessDate(),
            oldIn, oldOut, newIn, newOut, reason, by, LocalDateTime.now(clock));
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank()) throw ApiException.bad("請填寫修改原因");
        String r = reason.trim();
        if (r.length() > 100) throw ApiException.bad("修改原因最多 100 個字");
        return r;
    }

    /**
     * 某個月的修改紀錄（新的在前）。店長看自己這間店；總部看全部，或用 storeId 指定分店。
     */
    @Transactional(readOnly = true)
    public List<com.example.drinkshop.dto.ShiftStaffDtos.AuditEntry> auditLog(java.time.YearMonth month, Long storeId, String username) {
        var viewer = actor(username);
        boolean hq = "HQ".equals(viewer.level());
        if (!hq && !MANAGER_LEVELS.contains(viewer.level()))
            throw new ApiException(HttpStatus.FORBIDDEN, "只有店長、總部可以看打卡修改紀錄");
        var m = month != null ? month : java.time.YearMonth.from(today());
        Long store = hq ? storeId : Long.valueOf(stores.id());
        String where = store == null ? "" : " AND a.store_id=" + store.longValue();
        return pos.rows("""
            SELECT a.*, s.name AS staff_name, b.name AS changed_by_name, st.name AS store_name
            FROM shift_staff_audit_log a
            JOIN staff_account s ON s.staff_id=a.staff_id
            JOIN staff_account b ON b.staff_id=a.changed_by
            JOIN store st ON st.store_id=a.store_id
            WHERE a.changed_at>=? AND a.changed_at<?""" + where + """

            ORDER BY a.changed_at DESC, a.log_id DESC
            """, m.atDay(1).atStartOfDay(), m.plusMonths(1).atDay(1).atStartOfDay())
            .stream().map(r -> new com.example.drinkshop.dto.ShiftStaffDtos.AuditEntry(
                PosRepository.number(r, "log_id"), PosRepository.number(r, "store_id"), (String) r.get("store_name"),
                (String) r.get("action"), r.get("shift_staff_id") == null ? null : PosRepository.number(r, "shift_staff_id"),
                PosRepository.number(r, "staff_id"), (String) r.get("staff_name"), date(r.get("business_date")),
                dateTime(r.get("old_clock_in_at")), dateTime(r.get("old_clock_out_at")),
                dateTime(r.get("new_clock_in_at")), dateTime(r.get("new_clock_out_at")),
                (String) r.get("reason"), PosRepository.number(r, "changed_by"), (String) r.get("changed_by_name"),
                dateTime(r.get("changed_at"))))
            .toList();
    }

    private static LocalDate date(Object v) {
        if (v == null) return null;
        if (v instanceof java.sql.Date d) return d.toLocalDate();
        if (v instanceof LocalDate d) return d;
        return LocalDate.parse(v.toString().substring(0, 10));
    }
    private static LocalDateTime dateTime(Object v) {
        if (v == null) return null;
        if (v instanceof java.sql.Timestamp t) return t.toLocalDateTime();
        if (v instanceof LocalDateTime t) return t;
        return LocalDateTime.parse(v.toString().replace(' ', 'T'));
    }

    // ---------- 共用（checklist 也會用到） ----------

    /** 店長。 */
    public boolean isManager(Staff staff) {
        return MANAGER_LEVELS.contains(staff.level());
    }

    /** 門市 POS 機的共用帳號。 */
    public static boolean isPos(Staff staff) {
        // 前台、後台都是共用帳號（066）
        return "POS".equals(staff.level()) || "POS_BACK".equals(staff.level());
    }

    public Staff actor(String username) {
        return orders.actor(username);
    }

    public Staff requireManager(String username) {
        var staff = orders.actor(username);
        if (!MANAGER_LEVELS.contains(staff.level()))
            throw new ApiException(HttpStatus.FORBIDDEN, "只有店長可以執行這個操作");
        return staff;
    }

    /** 員工必須是這間店的、而且在職；不會預設成其他人。 */
    public void requireActiveStaff(long staffId) {
        var rows = requireStaffOfStore(staffId);
        if (!PosRepository.flag(rows.get(0), "active"))
            throw ApiException.bad("這位員工已停用");
    }

    /** 員工必須是這間店的（052）；別間店的員工當作找不到。 */
    private List<Map<String, Object>> requireStaffOfStore(long staffId) {
        var rows = pos.rows("SELECT name, active FROM staff_account WHERE staff_id=? AND store_id=?", staffId, stores.id());
        if (rows.isEmpty())
            throw ApiException.bad("找不到這位員工");
        return rows;
    }

    public String staffName(long staffId) {
        var rows = staffRow(staffId);
        return rows.isEmpty() ? null : (String) rows.get(0).get("name");
    }

    public Map<Long, String> staffNames() {
        var nameMap = new java.util.HashMap<Long, String>();
        for (var row : pos.rows("SELECT staff_id, name FROM staff_account")) {
            nameMap.put(PosRepository.number(row, "staff_id"), (String) row.get("name"));
        }
        return nameMap;
    }

    private List<Map<String, Object>> staffRow(long staffId) {
        return pos.rows("SELECT name, active FROM staff_account WHERE staff_id=?", staffId);
    }

    private ShiftStaff find(long id) {
        return shiftStaff.findByIdAndStoreId(id, stores.id()).orElseThrow(() -> ApiException.missing("找不到這筆打卡紀錄"));
    }

    private String determineCloseType(ShiftStaff s, DailyShift shift) {
        if (s.getClockOutSource() != null) return s.getClockOutSource();
        if (s.getClockOutAt() == null)
            return null;
        if (s.getUpdatedBy() != null)
            return "MANAGER";
        var time = s.getClockOutAt().toLocalTime();
        if (time.getHour() == 23 && time.getMinute() == 59 && time.getSecond() == 59) {
            return "AUTO_MIDNIGHT";
        }
        if (shift != null && shift.getClosedAt() != null && s.getClockOutAt().equals(shift.getClosedAt())) {
            return "AUTO_SHIFT_CLOSE";
        }
        return "SELF";
    }

    private Response toResponse(ShiftStaff s) {
        return toResponses(List.of(s)).get(0);
    }

    /** 批次將打卡紀錄轉為回應物件，預載區間內的班次、排班與員工姓名，避免 N+1 雲端資料庫查詢。 */
    private List<Response> toResponses(List<ShiftStaff> records) {
        if (records.isEmpty()) return List.of();
        LocalDate minDate = records.get(0).getBusinessDate();
        LocalDate maxDate = minDate;
        for (var r : records) {
            if (r.getBusinessDate().isBefore(minDate)) minDate = r.getBusinessDate();
            if (r.getBusinessDate().isAfter(maxDate)) maxDate = r.getBusinessDate();
        }
        var shiftMap = new java.util.HashMap<LocalDate, DailyShift>();
        long store = records.get(0).getStoreId();
        for (var sh : shifts.findByStoreIdAndBusinessDateBetween(store, minDate, maxDate)) {
            shiftMap.put(sh.getBusinessDate(), sh);
        }
        var schedMap = new java.util.HashMap<String, com.example.drinkshop.entity.StaffSchedule>();
        for (var sc : schedules.findByStoreIdAndWorkDateBetweenOrderByWorkDateAscStartTimeAscIdAsc(store, minDate, maxDate)) {
            schedMap.putIfAbsent(sc.getWorkDate() + ":" + sc.getStaffId(), sc);
        }
        var nameMap = new java.util.HashMap<Long, String>();
        for (var row : pos.rows("SELECT staff_id, name FROM staff_account")) {
            nameMap.put(PosRepository.number(row, "staff_id"), (String) row.get("name"));
        }
        var result = new java.util.ArrayList<Response>(records.size());
        for (var s : records) {
            var shift = shiftMap.get(s.getBusinessDate());
            String closeType = determineCloseType(s, shift);
            var sched = schedMap.get(s.getBusinessDate() + ":" + s.getStaffId());
            LocalTime schedStart = sched == null ? null : sched.getStartTime();
            LocalTime schedEnd = sched == null ? null : sched.getEndTime();
            result.add(new Response(s.getId(), s.getBusinessDate(), s.getStaffId(), nameMap.get(s.getStaffId()),
                    s.getClockInAt(), s.getClockOutAt(), s.isOnDuty(), s.getUpdatedBy(), s.getUpdatedAt(),
                    schedStart, schedEnd, closeType));
        }
        return result;
    }
}
