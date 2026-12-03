package com.example.drinkshop.controller;

import com.example.drinkshop.dto.StoreManageDtos.*;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.service.StoreManageService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

/**
 * 店長的店面管理（069）：自動關店時間、員工帳號。只限店長（SecurityConfig），只管自己的店。
 * GET/PUT /api/store-manage/settings
 * GET/POST /api/store-manage/staff、PUT /api/store-manage/staff/{id}、PUT …/{id}/active、PUT …/{id}/password
 */
@RestController
@RequestMapping("/api/store-manage")
public class StoreManageController {
    private final StoreManageService service;
    private final PosRepository repo;

    public StoreManageController(StoreManageService service, PosRepository repo) {
        this.service = service; this.repo = repo;
    }

    @GetMapping("/settings")
    public Settings settings(Principal principal) { return service.settings(me(principal)); }

    @PutMapping("/settings")
    public Settings saveSettings(@Valid @RequestBody SaveSettings req, Principal principal) { return service.saveSettings(me(principal), req); }

    @GetMapping("/staff")
    public List<StaffRow> staff(Principal principal) { return service.staff(me(principal)); }

    @PostMapping("/staff")
    @ResponseStatus(HttpStatus.CREATED)
    public StaffRow create(@Valid @RequestBody CreateStaff req, Principal principal) { return service.create(me(principal), req); }

    @PutMapping("/staff/{staffId}")
    public StaffRow update(@PathVariable("staffId") long staffId, @Valid @RequestBody UpdateStaff req, Principal principal) {
        return service.update(me(principal), staffId, req);
    }

    @PutMapping("/staff/{staffId}/active")
    public StaffRow setActive(@PathVariable("staffId") long staffId, @Valid @RequestBody SetActive req, Principal principal) {
        return service.setActive(me(principal), staffId, req);
    }

    @PutMapping("/staff/{staffId}/password")
    public StaffRow resetPassword(@PathVariable("staffId") long staffId, @Valid @RequestBody ResetPassword req, Principal principal) {
        return service.resetPassword(me(principal), staffId, req);
    }

    private Staff me(Principal principal) {
        return repo.staff(principal.getName()).filter(Staff::active).orElseThrow(() -> ApiException.unauthorized("員工帳號已停用"));
    }
}
