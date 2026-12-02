package com.example.drinkshop.controller;

import com.example.drinkshop.dto.PurchaseDtos.*;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.service.PurchaseService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;

/**
 * 進貨申請（065）。
 * 店長（自己的店）：
 *   GET  /api/purchase-requests/items              可以申請的原料
 *   GET  /api/purchase-requests?status=&from=&to=  自己店的申請紀錄（沒給日期＝最近 30 天；有狀態時不限日期）
 *   POST /api/purchase-requests                    申請 { note, lines:[{inventoryId, qty}] }
 *   POST /api/purchase-requests/{id}/cancel        取消（總部還沒處理的）
 *   POST /api/purchase-requests/{id}/receive       確認收貨 { note, lines:[{lineId, receivedQty}] }
 * 總部：
 *   GET  /api/hq-purchase-requests?status=&storeId=&from=&to=  全部分店的申請紀錄
 *   GET  /api/hq-purchase-requests/counts          待處理、待出貨、已出貨的張數
 *   POST /api/hq-purchase-requests/{id}/approve    核准 { note, lines:[{lineId, approvedQty}] }
 *   POST /api/hq-purchase-requests/{id}/reject     退回 { reason }
 *   POST /api/hq-purchase-requests/{id}/ship       出貨
 */
@RestController
public class PurchaseController {
    private final PurchaseService purchases;
    private final PosRepository repo;

    public PurchaseController(PurchaseService purchases, PosRepository repo) {
        this.purchases = purchases; this.repo = repo;
    }

    // ---- 店長 ----

    @GetMapping("/api/purchase-requests/items")
    List<Item> items() { return purchases.items(); }

    @GetMapping("/api/purchase-requests")
    List<Request> storeList(@RequestParam(name = "status", required = false) String status,
                            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                            Principal principal) {
        return purchases.storeList(actor(principal), status, from, to);
    }

    @PostMapping("/api/purchase-requests")
    @ResponseStatus(HttpStatus.CREATED)
    Request create(@Valid @RequestBody Create request, Principal principal) { return purchases.create(request, actor(principal)); }

    @PostMapping("/api/purchase-requests/{id}/cancel")
    Request cancel(@PathVariable("id") long id, Principal principal) { return purchases.cancel(id, actor(principal)); }

    @PostMapping("/api/purchase-requests/{id}/receive")
    Request receive(@PathVariable("id") long id, @Valid @RequestBody Receive request, Principal principal) {
        return purchases.receive(id, request, actor(principal));
    }

    // ---- 總部 ----

    @GetMapping("/api/hq-purchase-requests")
    List<Request> hqList(@RequestParam(name = "status", required = false) String status,
                         @RequestParam(name = "storeId", required = false) Long storeId,
                         @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                         Principal principal) {
        return purchases.hqList(actor(principal), status, storeId, from, to);
    }

    @GetMapping("/api/hq-purchase-requests/counts")
    Counts counts(Principal principal) { return purchases.counts(actor(principal)); }

    @PostMapping("/api/hq-purchase-requests/{id}/approve")
    Request approve(@PathVariable("id") long id, @Valid @RequestBody Approve request, Principal principal) {
        return purchases.approve(id, request, actor(principal));
    }

    @PostMapping("/api/hq-purchase-requests/{id}/reject")
    Request reject(@PathVariable("id") long id, @Valid @RequestBody Reject request, Principal principal) {
        return purchases.reject(id, request, actor(principal));
    }

    @PostMapping("/api/hq-purchase-requests/{id}/ship")
    Request ship(@PathVariable("id") long id, Principal principal) { return purchases.ship(id, actor(principal)); }

    private Staff actor(Principal principal) {
        return repo.staff(principal.getName()).filter(Staff::active).orElseThrow(() -> ApiException.unauthorized("請重新登入"));
    }
}
