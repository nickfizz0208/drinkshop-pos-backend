package com.example.drinkshop.controller;

import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.service.CurrentStore;
import com.example.drinkshop.service.InventoryLedger;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/** 帳面異動紀錄（068）：店長看自己店的帳面怎麼變的（可以只看一項原料、一種類型）。 */
@RestController
@RequestMapping("/api/inventory-movements")
public class InventoryMovementController {
    private static final int MAX_DAYS = 92;

    private final InventoryLedger ledger;
    private final CurrentStore stores;
    private final Clock clock;

    public InventoryMovementController(InventoryLedger ledger, CurrentStore stores, Clock clock) {
        this.ledger = ledger; this.stores = stores; this.clock = clock;
    }

    /** GET /api/inventory-movements?inventoryId=1&type=WITHDRAW&from=2026-11-01&to=2026-11-30（都可以不給；沒給日期＝最近 31 天）。 */
    @GetMapping
    public List<InventoryLedger.Movement> list(@RequestParam(name = "inventoryId", required = false) Long inventoryId,
                                               @RequestParam(name = "type", required = false) String type,
                                               @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                               @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        LocalDate end = to != null ? to : LocalDate.now(clock);
        LocalDate start = from != null ? from : end.minusDays(30);
        if (start.isAfter(end)) throw ApiException.bad("開始日期不能晚於結束日期");
        if (start.plusDays(MAX_DAYS - 1).isBefore(end)) throw ApiException.bad("一次最多查詢 " + MAX_DAYS + " 天");
        InventoryLedger.Type t = null;
        if (type != null && !type.isBlank()) {
            try { t = InventoryLedger.Type.valueOf(type); } catch (IllegalArgumentException e) { throw ApiException.bad("沒有這種異動類型：" + type); }
        }
        return ledger.history(stores.id(), inventoryId, t, start, end);
    }
}
