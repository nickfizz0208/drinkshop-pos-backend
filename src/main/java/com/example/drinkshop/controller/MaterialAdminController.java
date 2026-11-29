package com.example.drinkshop.controller;

import com.example.drinkshop.dto.MaterialAdminDtos.*;
import com.example.drinkshop.service.MaterialAdminService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 總部原料、半成品主檔（只限 HQ，由 SecurityConfig 控制）。不提供刪除；不用了就把 onSale 改成 false（總部下架）。
 * GET  /api/hq-materials/inventories          原料清單（附被誰用到）
 * POST /api/hq-materials/inventories          新增原料
 * PUT  /api/hq-materials/inventories/{id}     修改原料
 * GET  /api/hq-materials/preps                半成品清單（附材料）
 * POST /api/hq-materials/preps                新增半成品（含材料）
 * PUT  /api/hq-materials/preps/{id}           修改半成品（材料整份換掉）
 * GET  /api/hq-materials/categories           目前用過的分類
 */
@RestController
@RequestMapping("/api/hq-materials")
public class MaterialAdminController {
    private final MaterialAdminService materials;

    public MaterialAdminController(MaterialAdminService materials) { this.materials = materials; }

    @GetMapping("/inventories")
    public List<InventoryRow> inventories() { return materials.inventories(); }

    @PostMapping("/inventories")
    @ResponseStatus(HttpStatus.CREATED)
    public InventoryRow createInventory(@Valid @RequestBody InventoryRequest request) { return materials.createInventory(request); }

    @PutMapping("/inventories/{id}")
    public InventoryRow updateInventory(@PathVariable("id") long id, @Valid @RequestBody InventoryRequest request) {
        return materials.updateInventory(id, request);
    }

    @GetMapping("/preps")
    public List<PrepRow> preps() { return materials.preps(); }

    @PostMapping("/preps")
    @ResponseStatus(HttpStatus.CREATED)
    public PrepRow createPrep(@Valid @RequestBody PrepRequest request) { return materials.createPrep(request); }

    @PutMapping("/preps/{id}")
    public PrepRow updatePrep(@PathVariable("id") long id, @Valid @RequestBody PrepRequest request) {
        return materials.updatePrep(id, request);
    }

    @GetMapping("/categories")
    public Categories categories() { return materials.categories(); }
}
