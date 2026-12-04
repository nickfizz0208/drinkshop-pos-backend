package com.example.drinkshop.controller;

import com.example.drinkshop.dto.OrderRequests.*;
import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.repository.SaleStatusRepository;
import com.example.drinkshop.service.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.Resource;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.web.multipart.MultipartFile;
import java.security.Principal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;

/** API 入口：接收前端 JSON，交給 Service 處理，再把結果轉成 JSON 回傳。 */
@RestController
@RequestMapping("/api")
public class PosController {
    private final PosRepository repo;
    private final OrderService orders;
    private final RuleService rules;
    private final PhotoService photos;
    private final Clock clock;
    private final ApplicationAvailability availability;
    private final com.example.drinkshop.service.CurrentStore stores;
    /** 營業日（069）：店長設的結算時間是一天的分界。 */
    @org.springframework.beans.factory.annotation.Autowired
    private com.example.drinkshop.service.BusinessDay days;
    public PosController(PosRepository repo,OrderService orders,RuleService rules,PhotoService photos,Clock clock,ApplicationAvailability availability,
                         com.example.drinkshop.service.CurrentStore stores) {
        this.repo=repo; this.orders=orders; this.rules=rules; this.photos=photos; this.clock=clock; this.availability=availability; this.stores=stores;
    }
    // 健康檢查同時確認服務已就緒、資料庫能查詢；不會新增或修改資料。
    @GetMapping("/health")
    @SecurityRequirements
    ResponseEntity<?> health() {
        if(availability.getReadinessState()!=ReadinessState.ACCEPTING_TRAFFIC)
            return ResponseEntity.status(503).body(Map.of("status","STARTING"));
        repo.one("SELECT 1 AS ok");
        return ResponseEntity.ok(Map.of("status","UP","application","drinkshop-pos-backend"));
    }
    // token 驗證成功後，Principal 就是目前登入帳號；這裡回傳可顯示的員工資料。
    @GetMapping("/auth/me")
    Map<String,Object> me(Principal principal) {
        var staff=orders.actor(principal.getName());
        var result=new LinkedHashMap<String,Object>(Map.of("staffId",staff.id(),"username",staff.username(),"name",staff.name(),"level",staff.level()));
        // 分店（052）：總部帳號是 null
        var store=staff.storeId()==null?null:stores.store(staff.storeId());
        // 總部停用的分店（055）：已登入的裝置也要擋下
        if(store!=null&&!store.active()) throw com.example.drinkshop.exception.ApiException.forbidden(com.example.drinkshop.service.CurrentStore.DEACTIVATED);
        result.put("storeId",staff.storeId());
        result.put("storeName",store==null?null:store.name());
        result.put("storeCode",store==null?null:store.code());
        // 結算時間（069）：營業日的分界，前端用它算「今天」是哪個營業日
        var cutoff=store==null?null:days.cutoff(store.id());
        result.put("closeTime",cutoff==null?null:cutoff.toString().substring(0,5));
        return result;
    }
    @GetMapping("/menu")
    Map<String,Object> menu() {
        // 分店（052）：售完照登入帳號那間店。總部帳號沒有分店（登入時也會讀菜單）：只看總部上架，-1 不會對到任何分店的停售
        long store=stores.find().map(com.example.drinkshop.service.CurrentStore.Store::id).orElse(-1L);
        // 售完（063）：今日售完過了今天就自動恢復，所以要用今天的日期比
        LocalDate today=store<0?LocalDate.now(clock):days.today(store);
        // 點餐菜單只列必要欄位，不能把扣料配方或帳號密碼雜湊傳給前端。
        // 容量價格（030）：price_m、price_l、price_bottle，null＝這杯不賣這個容量。
        // 不可售飲品另列，購物車無法加入，保留 products 只回傳可售的契約。
        // 組合（046）：main＝可以當組合底的飲品；free＝可以組合、在奶茶鮮奶首份免費的加料。
        // 種類（073）：kind＝DRINK 飲料、GOODS 非飲料商品（購物袋等，點了直接加入，不開客製）。
        // 色系（032）：color_tone＝RED、ORANGE、YELLOW、GREEN、PURPLE、WHITE、CREAM、BROWN（紅橙黃綠紫白奶咖，BROWN 見 036），null＝前端依名稱、分類自動判斷。
        return Map.of("products",repo.rows("SELECT p.product_id,p.name,p.category,p.price_m,p.price_l,p.price_bottle,p.hot_allowed,p.color_tone,p.main,p.kind FROM product p WHERE "
                +SaleStatusRepository.productSellable(store,today)+" ORDER BY p.product_id"),
            "unavailableProducts",repo.rows("SELECT p.product_id,p.name,p.category,p.price_m,p.price_l,p.price_bottle,p.hot_allowed,p.color_tone,p.main,p.kind,"
                +" CASE WHEN "+SaleStatusRepository.productOnlySoldOut(store,today)+" THEN 'SOLD_OUT' ELSE 'STOPPED' END AS availability"
                +" FROM product p WHERE NOT ("+SaleStatusRepository.productSellable(store,today)+") ORDER BY p.product_id"),
            "toppings",repo.rows("SELECT t.topping_id,t.name,t.price,t.max_qty,t.free FROM topping t WHERE "+SaleStatusRepository.toppingSellable(store,today)+" ORDER BY t.topping_id"),
            // 客製選項（041）：不用錢，照 sort_order 排
            "options",repo.rows("SELECT option_id,name,max_qty FROM custom_option WHERE active=TRUE ORDER BY sort_order,option_id"));
    }
    @GetMapping("/rules")
    List<Map<String,Object>> rules() {
        return repo.rules().stream().map(row -> {
            var result=new LinkedHashMap<>(row);
            result.put("condition_json",rules.parse(row.get("condition_json")));
            result.put("action_json",rules.parse(row.get("action_json")));
            return (Map<String,Object>)result;
        }).toList();
    }
    // 依營業日查全部訂單；待處理／待取餐／當日紀錄的顯示篩選由前端負責。
    @GetMapping("/orders")
    List<Map<String,Object>> list(@RequestParam(name = "date", required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate date) {
        return repo.rows("SELECT order_id,order_no,pickup_no,business_date,source,payment,payment_status,paid_amount,refunded_amount,total,status,created_at,"
            +"(SELECT c.name FROM staff_account c WHERE c.staff_id=pos_order.cashier_staff_id) AS cashier_name"
            +" FROM pos_order WHERE store_id=? AND business_date=? ORDER BY order_id DESC",
            stores.id(),date==null?days.today(stores.id()):date);
    }
    // 製作區畫面（071）：今天最近的訂單和每杯的甜度冰量，新的在前。只讀，不改訂單狀態；取消的單、取消的杯也回傳，畫面會劃掉。
    @GetMapping("/orders/board")
    List<Map<String,Object>> board(@RequestParam(name = "limit", defaultValue = "24") int limit) {
        return repo.board(stores.id(),days.today(stores.id()),Math.max(1,Math.min(limit,60)));
    }
    @GetMapping("/orders/{id}")
    Map<String,Object> detail(@PathVariable("id") long id) { orders.requireOrderOfStore(id); return repo.detail(id); }
    // @Valid 先檢查 DTO 的必填與數量格式；價格、庫存與規則仍由 Service 再驗證。
    @PostMapping("/orders")
    Map<String,Object> create(@Valid @RequestBody Create request,Principal principal) { return orders.create(request,principal.getName()); }
    @PostMapping("/orders/{id}/collect")
    Map<String,Object> collect(@PathVariable("id") long id,@Valid @RequestBody Collect request,Principal principal) {
        return orders.collect(id,request,principal.getName());
    }
    // 結帳就完成：已收款、還沒完成的訂單（改版前留下的待製作、製作中）直接完成
    @PostMapping("/orders/{id}/complete")
    Map<String,Object> complete(@PathVariable("id") long id,Principal principal) { return orders.complete(id,principal.getName()); }
    @PostMapping("/orders/{id}/items/{itemId}/status")
    Map<String,Object> status(@PathVariable("id") long id,@PathVariable("itemId") long itemId,@Valid @RequestBody ChangeStatus request,Principal principal) {
        return orders.changeStatus(id,itemId,request.status(),principal.getName());
    }
    @PostMapping("/orders/{id}/status")
    Map<String,Object> statusAll(@PathVariable("id") long id,@Valid @RequestBody ChangeStatus request,Principal principal) {
        return orders.changeAllStatuses(id,request.status(),principal.getName());
    }
    // 整單和單筆明細取消共用同一套業務流程，差別只在是否傳入 itemId。
    @PostMapping("/orders/{id}/cancel")
    Map<String,Object> cancelOrder(@PathVariable("id") long id,@Valid @RequestBody Cancel request,Principal principal) {
        return orders.cancel(id,null,request,principal.getName());
    }
    @PostMapping("/orders/{id}/items/{itemId}/cancel")
    Map<String,Object> cancelItem(@PathVariable("id") long id,@PathVariable("itemId") long itemId,@Valid @RequestBody Cancel request,Principal principal) {
        return orders.cancel(id,itemId,request,principal.getName());
    }
    // 圖片用 multipart 的 file 欄位上傳；讀圖也需登入，不能公開本機儲存路徑。
    @PostMapping(value="/orders/{id}/items/{itemId}/photo",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    Map<String,Object> upload(@PathVariable("id") long id,@PathVariable("itemId") long itemId,@RequestPart("file") MultipartFile file,Principal principal) {
        return photos.upload(id,itemId,file,principal.getName());
    }
    @GetMapping("/orders/{id}/items/{itemId}/photo")
    ResponseEntity<Resource> photo(@PathVariable("id") long id,@PathVariable("itemId") long itemId) {
        orders.requireOrderOfStore(id);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).header("Cache-Control","no-store")
            .header("X-Content-Type-Options","nosniff").body(photos.read(id,itemId));
    }
}
