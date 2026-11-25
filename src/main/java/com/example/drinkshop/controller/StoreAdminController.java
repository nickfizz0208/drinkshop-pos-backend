package com.example.drinkshop.controller;

import com.example.drinkshop.dto.StoreAdminDtos.*;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.service.HereService;
import com.example.drinkshop.service.StoreAdminService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

/**
 * 總部分店管理（055，只限 HQ，由 SecurityConfig 控制）。
 * GET    /api/hq-stores                分店清單（員工數、今天開班狀態）
 * GET    /api/hq-stores/{id}           分店資料＋修改紀錄
 * POST   /api/hq-stores                新增分店
 * PUT    /api/hq-stores/{id}           修改分店（代碼不能改）
 * PUT    /api/hq-stores/{id}/active    停用（要寫原因）或重新啟用
 * GET    /api/hq-stores/cities         縣市選單（附區域）
 * GET    /api/hq-stores/geocode?address=  地址 → 座標（HERE），只回傳給總部確認，不會自動存檔
 */
@RestController
@RequestMapping("/api/hq-stores")
public class StoreAdminController {
    private final StoreAdminService stores;
    private final HereService here;
    private final PosRepository repo;

    public StoreAdminController(StoreAdminService stores, HereService here, PosRepository repo) {
        this.stores = stores;
        this.here = here;
        this.repo = repo;
    }

    @GetMapping
    public List<StoreRow> list() { return stores.list(); }

    @GetMapping("/cities")
    public List<CityOption> cities() { return stores.cities(); }

    @GetMapping("/geocode")
    public GeocodeResult geocode(@RequestParam("address") String address) {
        if (address == null || address.isBlank()) throw ApiException.bad("請先填地址");
        var geo = here.geocode(address.trim());
        return new GeocodeResult(geo.lat(), geo.lng(), geo.label(), geo.needsReview());
    }

    @GetMapping("/{id}")
    public StoreDetail detail(@PathVariable("id") long id) { return stores.detail(id); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public StoreDetail create(@Valid @RequestBody CreateRequest request, Principal principal) {
        return stores.create(request, actor(principal));
    }

    @PutMapping("/{id}")
    public StoreDetail update(@PathVariable("id") long id, @Valid @RequestBody UpdateRequest request, Principal principal) {
        return stores.update(id, request, actor(principal));
    }

    @PutMapping("/{id}/active")
    public StoreDetail setActive(@PathVariable("id") long id, @Valid @RequestBody ActiveRequest request, Principal principal) {
        return stores.setActive(id, request, actor(principal));
    }

    private Staff actor(Principal principal) {
        return repo.staff(principal.getName()).orElseThrow(() -> ApiException.unauthorized("請重新登入"));
    }
}
