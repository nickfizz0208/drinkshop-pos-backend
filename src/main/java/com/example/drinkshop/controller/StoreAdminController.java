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
 * GET    /api/hq-stores/geocode?address=&city=  地址 → 座標（HERE），給總部在地圖上確認、微調，不會自動存檔
 * GET    /api/hq-stores/reverse?lat=&lng=    座標 → 地址（地圖微調時顯示）
 * 新增、修改沒給座標時，後端會依地址自動找座標（地址沒改就沿用原本的）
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
    public GeocodeResult geocode(@RequestParam("address") String address,
                                 @RequestParam(name = "city", required = false) String city) {
        if (address == null || address.isBlank()) throw ApiException.bad("請先填寫地址");
        var geo = here.geocode(com.example.drinkshop.service.StoreAdminService.geocodeQuery(city, address.trim()));
        return new GeocodeResult(geo.lat(), geo.lng(), geo.label(), geo.needsReview());
    }

    /** GET /api/hq-stores/reverse?lat=&lng=：座標 → 地址，地圖上微調分店位置時顯示用（查不到回 null）。 */
    @GetMapping("/reverse")
    public java.util.Map<String, String> reverse(@RequestParam("lat") java.math.BigDecimal lat, @RequestParam("lng") java.math.BigDecimal lng) {
        if (lat.abs().compareTo(java.math.BigDecimal.valueOf(90)) > 0 || lng.abs().compareTo(java.math.BigDecimal.valueOf(180)) > 0)
            throw ApiException.bad("座標不正確");
        var label = here.reverse(lat, lng);
        var body = new java.util.HashMap<String, String>();
        body.put("label", label);
        return body;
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

    /** POST /api/hq-stores/{id}/managers { username, name, password }：替這間店新增店長帳號 */
    @PostMapping("/{id}/managers")
    @ResponseStatus(HttpStatus.CREATED)
    public StoreDetail createManager(@PathVariable("id") long id, @Valid @RequestBody CreateManagerRequest request, Principal principal) {
        return stores.createManager(id, request, actor(principal));
    }

    /** PUT /api/hq-stores/{id}/managers/{staffId}/active { active, reason }：停用（要寫原因）或重新啟用店長帳號 */
    @PutMapping("/{id}/managers/{staffId}/active")
    public StoreDetail setManagerActive(@PathVariable("id") long id, @PathVariable("staffId") long staffId,
                                        @Valid @RequestBody ManagerActiveRequest request, Principal principal) {
        return stores.setManagerActive(id, staffId, request, actor(principal));
    }

    @PutMapping("/{id}/active")
    public StoreDetail setActive(@PathVariable("id") long id, @Valid @RequestBody ActiveRequest request, Principal principal) {
        return stores.setActive(id, request, actor(principal));
    }

    private Staff actor(Principal principal) {
        return repo.staff(principal.getName()).orElseThrow(() -> ApiException.unauthorized("請重新登入"));
    }
}
