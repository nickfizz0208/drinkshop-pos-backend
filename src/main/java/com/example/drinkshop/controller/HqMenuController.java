package com.example.drinkshop.controller;

import com.example.drinkshop.dto.HqMenuDtos.*;
import com.example.drinkshop.service.HqMenuService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 總部加料主檔與點餐衝突規則（只限 HQ，路徑在 /api/hq-materials 底下，由 SecurityConfig 控制）。
 * GET    /api/hq-materials/toppings              加料清單
 * POST   /api/hq-materials/toppings              新增加料
 * PUT    /api/hq-materials/toppings/{id}         修改加料（不提供刪除，不用了就封存）
 * PUT    /api/hq-materials/products/{id}/state   飲品使用中／封存
 * PUT    /api/hq-materials/products/{id}/liquid  飲品哪些配方材料隨冰量
 * PUT    /api/hq-materials/products/{id}/main    飲品是不是分類主打（可以當組合底）
 * GET    /api/hq-materials/options               客製選項（含停用的）
 * POST   /api/hq-materials/options               新增客製選項（價格差、適用容量、群組，075）
 * PUT    /api/hq-materials/options/{id}          修改客製選項（不提供刪除，不用了就停用）
 * GET    /api/hq-materials/liquid-settings       冰量表
 * PUT    /api/hq-materials/liquid-settings       儲存冰量表（整張換掉）
 * GET    /api/hq-materials/rules                 衝突規則清單＋飲品分類、加料選單
 * POST   /api/hq-materials/rules                 新增規則
 * PUT    /api/hq-materials/rules/{id}            修改規則（舊格式規則改完會變成新格式）
 * PUT    /api/hq-materials/rules/{id}/enabled    只改啟用／停用
 * DELETE /api/hq-materials/rules/{id}            刪除規則
 */
@RestController
@RequestMapping("/api/hq-materials")
public class HqMenuController {
    private final HqMenuService menu;

    public HqMenuController(HqMenuService menu) { this.menu = menu; }

    @GetMapping("/toppings")
    public List<ToppingRow> toppings() { return menu.toppings(); }

    @PostMapping("/toppings")
    @ResponseStatus(HttpStatus.CREATED)
    public ToppingRow createTopping(@Valid @RequestBody ToppingRequest request) { return menu.createTopping(request); }

    @PutMapping("/toppings/{id}")
    public ToppingRow updateTopping(@PathVariable("id") long id, @Valid @RequestBody ToppingRequest request) {
        return menu.updateTopping(id, request);
    }

    @PutMapping("/products/{id}/state")
    public ProductStateRow setProductState(@PathVariable("id") long id, @Valid @RequestBody ProductState request) {
        return menu.setProductActive(id, request.active());
    }

    /** 飲品售價：總部飲品頁顯示與修改（中杯、大杯、瓶裝；空的＝不賣）。 */
    @GetMapping("/products/{id}/prices")
    public ProductPricesRow productPrices(@PathVariable("id") long id) {
        return menu.productPrices(id);
    }

    @PutMapping("/products/{id}/prices")
    public ProductPricesRow setProductPrices(@PathVariable("id") long id, @Valid @RequestBody ProductPrices request) {
        return menu.setProductPrices(id, request);
    }

    @GetMapping("/options")
    public List<OptionRow> options() { return menu.options(); }

    @PostMapping("/options")
    @ResponseStatus(HttpStatus.CREATED)
    public OptionRow createOption(@Valid @RequestBody OptionRequest request) { return menu.createOption(request); }

    @PutMapping("/options/{id}")
    public OptionRow updateOption(@PathVariable("id") long id, @Valid @RequestBody OptionRequest request) { return menu.updateOption(id, request); }

    @PutMapping("/products/{id}/main")
    public ProductPricesRow setProductMain(@PathVariable("id") long id, @Valid @RequestBody ProductMain request) {
        return menu.setProductMain(id, request);
    }

    @PutMapping("/products/{id}/liquid")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setProductLiquid(@PathVariable("id") long id, @Valid @RequestBody ProductLiquid request) {
        menu.setProductLiquid(id, request);
    }

    @GetMapping("/liquid-settings")
    public LiquidSettings liquidSettings() { return menu.liquidSettings(); }

    @PutMapping("/liquid-settings")
    public LiquidSettings saveLiquidSettings(@RequestBody LiquidSettings request) { return menu.saveLiquidSettings(request); }

    @GetMapping("/rules")
    public RuleList rules() { return menu.ruleList(); }

    @PostMapping("/rules")
    @ResponseStatus(HttpStatus.CREATED)
    public RuleRow createRule(@Valid @RequestBody RuleRequest request) { return menu.createRule(request); }

    @PutMapping("/rules/{id}")
    public RuleRow updateRule(@PathVariable("id") long id, @Valid @RequestBody RuleRequest request) {
        return menu.updateRule(id, request);
    }

    @PutMapping("/rules/{id}/enabled")
    public RuleRow setRuleEnabled(@PathVariable("id") long id, @Valid @RequestBody RuleEnabled request) {
        return menu.setRuleEnabled(id, request.enabled());
    }

    @DeleteMapping("/rules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRule(@PathVariable("id") long id) { menu.deleteRule(id); }
}
