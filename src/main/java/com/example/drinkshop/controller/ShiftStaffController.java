package com.example.drinkshop.controller;

import com.example.drinkshop.dto.ShiftStaffDtos.*;
import com.example.drinkshop.service.ShiftStaffService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 上下班打卡 API
 * 打卡、查詢：所有人；修改、刪除：限店長或總部。
 */
@RestController
@RequestMapping("/api/shift-staff")
public class ShiftStaffController {
    private final ShiftStaffService service;
    public ShiftStaffController(ShiftStaffService service) { this.service = service; }

    /** POST /api/shift-staff/clock-in { staffId } */
    @PostMapping("/clock-in")
    @ResponseStatus(HttpStatus.CREATED)
    Response clockIn(@Valid @RequestBody Clock request) { return service.clockIn(request.staffId(), request.pin()); }

    /** POST /api/shift-staff/clock-out { staffId } */
    @PostMapping("/clock-out")
    Response clockOut(@Valid @RequestBody Clock request) { return service.clockOut(request.staffId(), request.pin()); }

    /** GET /api/shift-staff/today：今天開班狀態＋打卡紀錄（打卡頁用） */
    @GetMapping("/today")
    Today today(Principal principal) { return service.todayStatus(principal.getName()); }

    /** GET /api/shift-staff/mine?month=2026-11（不填為本月）：自己的打卡紀錄 */
    @GetMapping("/mine")
    List<Response> mine(@RequestParam(name = "month", required = false)
                        @DateTimeFormat(pattern = "yyyy-MM") java.time.YearMonth month, Principal principal) {
        return service.mine(month, principal.getName());
    }

    /** GET /api/shift-staff/monthly?month=YYYY-MM&staffId=...：店長查詢某月份打卡紀錄（可指定特定員工，未指定查全員） */
    @GetMapping("/monthly")
    List<Response> monthly(@RequestParam(name = "month", required = false)
                           @DateTimeFormat(pattern = "yyyy-MM") java.time.YearMonth month,
                           @RequestParam(name = "staffId", required = false) Long staffId,
                           Principal principal) {
        return service.monthly(month, staffId, principal.getName());
    }

    /** GET /api/shift-staff/on-duty：目前在班的人（checklist 選人用） */
    @GetMapping("/on-duty")
    List<Response> onDuty() { return service.onDuty(); }

    /** GET /api/shift-staff?date=YYYY-MM-DD（不填為今天）：店長看全部，其他人只看自己的 */
    @GetMapping
    List<Response> list(@RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                        Principal principal) {
        return service.list(date, principal.getName());
    }

    /** PUT /api/shift-staff/{id} { clockInAt, clockOutAt }：店長修改 */
    @PutMapping("/{id}")
    Response update(@PathVariable("id") long id, @Valid @RequestBody Update request, Principal principal) {
        return service.update(id, request, principal.getName());
    }

    /** DELETE /api/shift-staff/{id}?reason=...：店長刪除打錯的紀錄（要填原因，會留紀錄） */
    @DeleteMapping("/{id}")
    Map<String, Object> delete(@PathVariable("id") long id, @RequestParam(name = "reason", required = false) String reason,
                               Principal principal) {
        service.delete(id, reason, principal.getName());
        return Map.of("success", true);
    }

    /** GET /api/shift-staff/pin：自己有沒有設定打卡密碼 { set } */
    @GetMapping("/pin")
    Map<String, Object> pinStatus(Principal principal) { return Map.of("set", service.ownPinSet(principal.getName())); }

    /** PUT /api/shift-staff/pin { password, pin }：設定自己的打卡密碼（個人帳號，要再輸入登入密碼） */
    @PutMapping("/pin")
    Map<String, Object> setPin(@Valid @RequestBody PinSet request, Principal principal) {
        service.setOwnPin(principal.getName(), request.password(), request.pin());
        return Map.of("success", true);
    }

    /** POST /api/shift-staff/pin/{staffId}/reset { reason }：店長重設（清掉）員工的打卡密碼 */
    @PostMapping("/pin/{staffId}/reset")
    Map<String, Object> resetPin(@PathVariable("staffId") long staffId, @Valid @RequestBody PinReset request, Principal principal) {
        service.resetPin(staffId, request.reason(), principal.getName());
        return Map.of("success", true);
    }

    /** GET /api/shift-staff/audit?month=YYYY-MM&storeId=：打卡修改紀錄（店長看自己店；總部看全部或指定分店） */
    @GetMapping("/audit")
    List<AuditEntry> audit(@RequestParam(name = "month", required = false) @DateTimeFormat(pattern = "yyyy-MM") java.time.YearMonth month,
                           @RequestParam(name = "storeId", required = false) Long storeId, Principal principal) {
        return service.auditLog(month, storeId, principal.getName());
    }
}
