package com.example.drinkshop.controller;

import com.example.drinkshop.service.CashierService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.*;

/**
 * POS 前台的收銀員（070），只限 POS 前台（SecurityConfig 的 /api/daily-shifts/**）。
 * GET  /api/daily-shifts/cashier  目前的收銀員與可以選的人（目前在班）
 * POST /api/daily-shifts/cashier  {staffId, pin} 換收銀員（要本人的打卡密碼）
 */
@RestController
@RequestMapping("/api/daily-shifts/cashier")
public class CashierController {
    public record SetCashier(@NotNull(message = "請選擇收銀員") Long staffId, @NotBlank(message = "請輸入打卡密碼") String pin) {}

    private final CashierService service;
    public CashierController(CashierService service) { this.service = service; }

    @GetMapping
    public CashierService.State state() { return service.state(); }

    @PostMapping
    public CashierService.State set(@Valid @RequestBody SetCashier req) { return service.set(req.staffId(), req.pin()); }
}
