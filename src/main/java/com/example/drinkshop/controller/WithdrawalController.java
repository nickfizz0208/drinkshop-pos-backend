package com.example.drinkshop.controller;

import com.example.drinkshop.dto.WithdrawalDtos.*;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.service.WithdrawalService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;

/**
 * 取料登記（067），只限 POS 後台、店長：
 *   GET  /api/material-withdrawals/items       可以登記的原料
 *   GET  /api/material-withdrawals?date=       某一天的紀錄（沒給＝今天）
 *   POST /api/material-withdrawals             登記 { staffId, note, lines:[{inventoryId, qty}] }
 *   POST /api/material-withdrawals/{id}/void   作廢 { reason }
 */
@RestController
@RequestMapping("/api/material-withdrawals")
public class WithdrawalController {
    private final WithdrawalService withdrawals;
    private final PosRepository repo;

    public WithdrawalController(WithdrawalService withdrawals, PosRepository repo) { this.withdrawals = withdrawals; this.repo = repo; }

    @GetMapping("/items")
    List<Item> items() { return withdrawals.items(); }

    @GetMapping
    List<Row> list(@RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                   Principal principal) {
        return withdrawals.list(actor(principal), date);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    List<Row> create(@Valid @RequestBody Create request, Principal principal) { return withdrawals.create(actor(principal), request); }

    @PostMapping("/{id}/void")
    Row voidRow(@PathVariable("id") long id, @Valid @RequestBody VoidRequest request, Principal principal) {
        return withdrawals.voidRow(actor(principal), id, request.reason());
    }

    private Staff actor(Principal principal) {
        return repo.staff(principal.getName()).filter(Staff::active).orElseThrow(() -> ApiException.unauthorized("請重新登入"));
    }
}
