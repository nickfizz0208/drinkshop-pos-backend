package com.example.drinkshop.controller;

import com.example.drinkshop.dto.HqDetailDtos;
import com.example.drinkshop.service.CurrentStore;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Map;

/**
 * 門市營收報表（只限店長，由 SecurityConfig 控制）：和總部營運報表同樣的格式與算法，
 * 分店固定是登入帳號那間店（不接受 storeId／storeIds，不能看別間店）。
 *   GET /api/store-reports?mode=day|month|range&date=&year=&month=&from=&to=  總覽、走勢、熱銷排行
 *   GET /api/store-reports/details?from=&to=&category=&source=&size=          飲品、冷熱、甜度細項
 */
@RestController
@RequestMapping("/api/store-reports")
public class StoreReportController {

    private final HqReportController reports;
    private final CurrentStore stores;

    public StoreReportController(HqReportController reports, CurrentStore stores) {
        this.reports = reports;
        this.stores = stores;
    }

    @GetMapping
    public Map<String, Object> report(
            @RequestParam(name = "mode", defaultValue = "month") String mode,
            @RequestParam(name = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(name = "year", required = false) Integer year,
            @RequestParam(name = "month", required = false) Integer month,
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return reports.report(mode, date, year, month, from, to, stores.id(), null);
    }

    @GetMapping("/details")
    public HqDetailDtos.Details details(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "category", required = false) String category,
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "size", required = false) String size) {
        return reports.details(from, to, category, source, size, stores.id(), null);
    }
}
