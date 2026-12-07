package com.example.drinkshop.controller;

import com.example.drinkshop.dto.DailyWastageSummaryResponse;
import com.example.drinkshop.dto.RawMaterialWastageRequest;
import com.example.drinkshop.entity.Inventory;
import com.example.drinkshop.entity.OrderItem;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.service.WastageService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;

/**
 * 報廢損耗管理控制器（處理原料報廢登記、單杯飲品作廢與當日報廢損耗統計）
 */
@RestController
@RequestMapping("/api/wastages")
public class WastageController {

    private final WastageService wastageService;
    private final PosRepository posRepository;
    private final java.time.Clock clock;
    private final com.example.drinkshop.service.CurrentStore stores;
    /** 營業日（069）：店長設的結算時間是一天的分界。 */
    @org.springframework.beans.factory.annotation.Autowired
    private com.example.drinkshop.service.BusinessDay days;

    public WastageController(WastageService wastageService, PosRepository posRepository, java.time.Clock clock,
                             com.example.drinkshop.service.CurrentStore stores) {
        this.wastageService = wastageService;
        this.posRepository = posRepository; this.clock = clock; this.stores = stores;
    }

    /**
     * 原料損耗報廢登記
     * POST /api/wastages/raw-material
     */
    @PostMapping("/raw-material")
    public ResponseEntity<Inventory> recordRawMaterialWastage(
            @Valid @RequestBody RawMaterialWastageRequest request,
            Principal principal) {
        if (request.inventoryId() == null) {
            throw com.example.drinkshop.exception.ApiException.bad("原料庫存編號不得為空");
        }
        Long staffId = currentStaffId(principal);

        Inventory inventory = wastageService.recordRawMaterialWastage(
                stores.id(),
                request.inventoryId(),
                request.wastageQty(),
                request.reason(),
                staffId,
                Boolean.TRUE.equals(request.fromWarehouse())
        );
        return ResponseEntity.ok(inventory);
    }

    /**
     * 飲品單品項報廢作廢
     * POST /api/wastages/order-item/{itemId}
     */
    @PostMapping("/order-item/{itemId}")
    public ResponseEntity<OrderItem> recordOrderItemWastage(
            @PathVariable("itemId") Long itemId,
            @Valid @RequestBody com.example.drinkshop.dto.OrderRequests.Cancel request,
            Principal principal) {
        // 確認登入帳號仍在職；實際紀錄的操作人由訂單服務以登入帳號寫入
        currentStaffId(principal);

        OrderItem item = wastageService.recordOrderItemWastage(itemId, request.reason(), request.refundAmount(), principal.getName());
        return ResponseEntity.ok(item);
    }

    /**
     * 當日報廢總額統計摘要（店長／總部看全店；一般員工只看自己回報的紀錄）
     * GET /api/wastages/daily-summary?date=YYYY-MM-DD
     */
    @GetMapping("/daily-summary")
    public ResponseEntity<DailyWastageSummaryResponse> getDailyWastageSummary(
            @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            Principal principal) {
        LocalDate targetDate = date != null ? date : days.today(stores.id());
        Long filterStaffId = resolveViewerFilterStaffId(principal);
        DailyWastageSummaryResponse summary = wastageService.getDailyWastageSummary(stores.id(), targetDate, filterStaffId);
        return ResponseEntity.ok(summary);
    }

    /**
     * 當月原料報廢總額統計摘要（店長／總部看全店；一般員工只看自己回報的紀錄）
     * GET /api/wastages/monthly-summary?month=YYYY-MM
     */
    @GetMapping("/monthly-summary")
    public ResponseEntity<DailyWastageSummaryResponse> getMonthlyWastageSummary(
            @RequestParam(name = "month", required = false) @DateTimeFormat(pattern = "yyyy-MM") java.time.YearMonth month,
            Principal principal) {
        java.time.YearMonth targetMonth = month != null ? month : java.time.YearMonth.from(days.today(stores.id()));
        Long filterStaffId = resolveViewerFilterStaffId(principal);
        DailyWastageSummaryResponse summary = wastageService.getMonthlyWastageSummary(stores.id(), targetMonth, filterStaffId);
        return ResponseEntity.ok(summary);
    }

    // 經手人一律是目前登入的帳號，不接受前端指定，避免冒用別人的名義
    private Long currentStaffId(Principal principal) {
        return posRepository.staff(principal.getName())
                .filter(Staff::active)
                .map(Staff::id)
                .orElseThrow(() -> ApiException.unauthorized("員工帳號已停用"));
    }

    // 店長看全店（回傳 null 不過濾）；一般員工只看自己回報的紀錄（回傳自己的 staffId）
    private Long resolveViewerFilterStaffId(Principal principal) {
        if (principal == null) return null;
        Staff staff = posRepository.staff(principal.getName())
                .filter(Staff::active)
                .orElseThrow(() -> ApiException.unauthorized("員工帳號已停用"));
        if (java.util.Set.of("MANAGER", "HQ", "POS", "POS_BACK").contains(staff.level())) {
            return null;
        }
        return staff.id();
    }
}
