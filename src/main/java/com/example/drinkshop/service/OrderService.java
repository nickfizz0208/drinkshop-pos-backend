package com.example.drinkshop.service;

import com.example.drinkshop.dto.OrderRequests;
import com.example.drinkshop.dto.OrderRequests.*;
import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.repository.SaleStatusRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import static com.example.drinkshop.repository.PosRepository.*;

/**
 * 訂單的主要業務流程。閱讀順序：create 建單 → changeStatus 製作／取餐 → cancel 取消。
 * Controller 負責接 HTTP 請求，這裡負責計價、庫存、退款與狀態，repo 負責執行 SQL。
 * 帶有 @Transactional 的方法會把資料庫操作放在同一筆交易中：失敗時一起回滾。
 * 分店（052）：訂單、開班、會員都是登入帳號那間店的；訂單編號前面加分店代碼（例如 QZ-）。別間店的訂單當作找不到。
 */
@Service
public class OrderService {
    private final PosRepository repo;
    private final RuleService rules;
    private final SaleStatusRepository sale;
    private final Clock clock;
    private final CurrentStore stores;
    /** 營業日（069）：店長設的結算時間是一天的分界。 */
    @org.springframework.beans.factory.annotation.Autowired
    private BusinessDay days;
    private final CashierService cashiers;
    /** 模擬電子發票（072）：結帳、收款、取消之後讓發票跟實收金額一致。 */
    @org.springframework.beans.factory.annotation.Autowired
    private InvoiceService invoices;
    /**
     * 結帳就完成（不經過待製作、製作中、待取餐）：已收款的新訂單直接是 PICKED_UP（畫面顯示「已完成」）；
     * 未收款的停在 PENDING（未完成），收款後才完成。取消一律轉 CANCELLED（不記飲品損耗，損耗走原料報廢回報），已完成的也能取消退款。
     * 由 pos.order.complete-on-checkout 控制（application.properties 設 true）；false＝舊流程，舊測試用。
     */
    @org.springframework.beans.factory.annotation.Value("${pos.order.complete-on-checkout:false}")
    private boolean completeOnCheckout;
    public OrderService(PosRepository repo,RuleService rules,SaleStatusRepository sale,Clock clock,CurrentStore stores,CashierService cashiers) {
        this.repo=repo; this.rules=rules; this.sale=sale; this.clock=clock; this.stores=stores; this.cashiers=cashiers;
    }
    // 計價後的暫存明細：price 是「含加料的單杯售價」。
    private record Priced(Item item,Map<String,Object> product,List<Map<String,Object>> toppings,List<Map<String,Object>> options,BigDecimal price) {}

    // 操作人從已驗證的登入帳號取得，不能讓前端自行指定員工 ID。
    /**
     * 前台、後台各接各的單（066）：POS 前台只接外帶（TAKE_OUT）；POS 後台只接預約（DINE_IN，畫面上叫「預約」）和外送（PHONE_DELIVERY）。
     * 其他帳號本來就不能建單（SecurityConfig 擋）。
     */
    static void requireSourceAllowed(Staff staff,OrderRequests.Source source) {
        if ("POS".equals(staff.level()) && source!=OrderRequests.Source.TAKE_OUT)
            throw ApiException.bad("POS 前台僅受理外帶，預約及外送請至 POS 後台");
        if ("POS_BACK".equals(staff.level()) && source!=OrderRequests.Source.DINE_IN && source!=OrderRequests.Source.PHONE_DELIVERY)
            throw ApiException.bad("POS 後台僅受理預約及外送，外帶請至 POS 前台");
    }

    public Staff actor(String username) {
        return repo.staff(username).filter(Staff::active)
            .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED,"員工帳號已停用"));
    }

    /** 建立多杯訂單：檢查開班與規則 → 後端計價 → 檢查庫存 → 存訂單與明細 → 扣料。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> create(Create request,String username) {
        Staff staff=actor(username);
        var store=stores.of(staff);
        requireSourceAllowed(staff,request.source());
        // 同一次送單重試沿用 requestId；若先前已成功，回傳原單，避免多建單、多扣料。訂單編號＝分店代碼-requestId（052）
        String orderNo=store.code()+"-"+request.requestId();
        String hash=hashRequest(request);
        var existing=repo.rows("SELECT * FROM pos_order WHERE order_no=?",orderNo);
        if (!existing.isEmpty()) return replay(existing.getFirst(),hash,staff.id());
        if (request.payment()==Payment.UBER_EATS)
            throw ApiException.bad("付款方式請選擇現金、信用卡或 LINE Pay；Uber Eats 請設為訂單來源");
        if (request.unpaid() && (request.payment()!=null || request.receivedCash()!=null))
            throw ApiException.bad("稍後收款之訂單不可填寫付款方式或實收現金");
        if (!request.unpaid() && request.payment()==null) throw ApiException.bad("請選擇付款方式");
        InvoiceService.normalize(request.invoice()); // 統編、載具、捐贈的組合不對就先擋下，不建單
        LocalDate date=days.today(store.id());
        lockShift(store.id(),date);
        // 同營業日的訂單異動先鎖開班資料，依序處理；等鎖期間可能已建單，所以再查一次。
        existing=repo.rows("SELECT * FROM pos_order WHERE order_no=?",orderNo);
        if (!existing.isEmpty()) return replay(existing.getFirst(),hash,staff.id());
        if (request.memberPhone()!=null && repo.rows("SELECT phone FROM member WHERE store_id=? AND phone=?",store.id(),request.memberPhone()).isEmpty())
            throw ApiException.missing("查無此會員電話，請先建立會員");
        if (request.payment()!=Payment.CASH && request.receivedCash()!=null) throw ApiException.bad("非現金付款無須填寫實收現金");

        var priced=new ArrayList<Priced>();
        BigDecimal total=Money.ZERO;
        // 一張訂單有多筆 Item；每筆可有多杯，但共用杯型、冰甜、加料與備註。
        for (Item item:request.items()) {
            var product=repo.product(item.productId());
            // 售完是各店自己的（052、063）
            if (sale.productSelfStopped(store.id(),item.productId())) throw ApiException.conflict("「"+product.get("name")+"」已售完");
            // 非飲料商品（073，購物袋等）：不套用飲品的冷熱、甜度、加料規則，也不能加料或客製
            if ("GOODS".equals(product.get("kind"))) {
                if (!item.toppingIds().isEmpty() || !item.optionIds().isEmpty())
                    throw ApiException.bad("「"+product.get("name")+"」非飲品，無法加料或客製");
            } else rules.validate(item,product);
            // 原料或半成品售完（028）：用到它的飲品一起售完
            var stopped=sale.stoppedMaterialsOfProduct(store.id(),item.productId());
            if (!stopped.isEmpty()) throw ApiException.conflict("「"+product.get("name")+"」已售完（"+String.join("、",stopped)+" 售完）");
            BigDecimal price=sizePrice(product,item.size());
            // 同一種加料可以加兩份（039）：照加入順序合成「哪一種、幾份」，每份都算錢
            var counts=new LinkedHashMap<Long,Integer>();
            for (long id:item.toppingIds()) counts.merge(id,1,Integer::sum);
            // 首份免費（046）：奶茶、鮮奶分類的飲品，第一份 free 加料（照加入順序）不用錢
            Long freeToppingId=null;
            if (OrderRequests.FREE_TOPPING_CATEGORIES.contains(String.valueOf(product.get("category")))) {
                for (long id:item.toppingIds()) if (flag(repo.topping(id),"free")) { freeToppingId=id; break; }
            }
            var toppings=new ArrayList<Map<String,Object>>();
            for (var entry:counts.entrySet()) {
                long id=entry.getKey(); int count=entry.getValue();
                var topping=new LinkedHashMap<>(repo.topping(id));
                if (sale.toppingSelfStopped(store.id(),id)) throw ApiException.conflict("加料「"+topping.get("name")+"」已售完");
                // 每種加料最多幾份記在資料庫 topping.max_qty（040）
                int max=number(topping,"max_qty") > 0 ? (int)number(topping,"max_qty") : 1;
                if (count>max) throw ApiException.bad("「"+topping.get("name")+"」最多可加 "+max+" 份");
                var toppingStopped=sale.stoppedMaterialsOfTopping(store.id(),id);
                if (!toppingStopped.isEmpty()) throw ApiException.conflict("加料「"+topping.get("name")+"」已售完（"+String.join("、",toppingStopped)+" 售完）");
                int freeQty=Long.valueOf(id).equals(freeToppingId) ? 1 : 0;
                price=price.add(Money.from(topping,"price").multiply(BigDecimal.valueOf(count-freeQty)));
                topping.put("qty",count);
                topping.put("free_qty",freeQty);
                toppings.add(topping);
            }
            // 客製選項（041）：檢查選項存在、還在用、份數不超過 custom_option.max_qty
            // 價格差（075）：每份加減 price_delta（環保杯 −5 這類）；sizes＝只有這些容量能選；同一組（option_group）一杯只能選一個
            var optionCounts=new LinkedHashMap<Long,Integer>();
            for (long id:item.optionIds()) optionCounts.merge(id,1,Integer::sum);
            var options=new ArrayList<Map<String,Object>>();
            var groups=new HashMap<String,String>();
            for (var entry:optionCounts.entrySet()) {
                var found=repo.rows("SELECT option_id,name,max_qty,active,price_delta,sizes,option_group FROM custom_option WHERE option_id=?",entry.getKey());
                if (found.isEmpty()) throw ApiException.missing("找不到客製選項");
                var option=new LinkedHashMap<>(found.getFirst());
                String optionName=String.valueOf(option.get("name"));
                if (!flag(option,"active")) throw ApiException.conflict("客製選項「"+optionName+"」已停用");
                if (entry.getValue()>number(option,"max_qty"))
                    throw ApiException.bad("客製「"+optionName+"」最多 "+number(option,"max_qty")+" 份");
                Object sizes=option.get("sizes");
                if (sizes!=null && !sizes.toString().isBlank()
                        && !java.util.Arrays.asList(sizes.toString().split(",")).contains(item.size().name()))
                    throw ApiException.bad("客製「"+optionName+"」不適用於此容量");
                Object group=option.get("option_group");
                if (group!=null && !group.toString().isBlank()) {
                    String other=groups.put(group.toString(),optionName);
                    if (other!=null) throw ApiException.bad("「"+other+"」和「"+optionName+"」每杯僅可擇一");
                }
                BigDecimal delta=option.get("price_delta")==null?BigDecimal.ZERO:new BigDecimal(option.get("price_delta").toString());
                price=price.add(delta.multiply(BigDecimal.valueOf(entry.getValue())));
                option.put("qty",entry.getValue());
                option.put("price_delta",delta);
                options.add(option);
            }
            // 折扣最多折到 0 元，不會變成負的
            if (price.signum()<0) price=BigDecimal.ZERO;
            price=Money.checked(price);
            total=Money.checked(total.add(price.multiply(BigDecimal.valueOf(item.qty()))));
            priced.add(new Priced(item,product,toppings,options,price));
        }
        if (request.receivedCash()!=null) Money.checked(request.receivedCash());
        if (request.payment()==Payment.CASH && (request.receivedCash()==null || request.receivedCash().compareTo(total)<0))
            throw ApiException.bad("實收現金不足");
        // 點餐和配方分開：不讀配方、不扣帳面庫存（帳面以盤點為準），也不檢查庫存夠不夠；沒有配方的飲品照樣可以點。
        // 配方只記「用了哪些材料」，沒有份量，所以每杯不計算原料成本（deducted_inventory_json、material_cost 留空，舊訂單保留原值）。
        LocalDateTime now=LocalDateTime.now(clock);
        // 取餐號（071）：這間店這個營業日的下一號。上面 lockShift 已鎖住開班資料，同時送來的單會排隊，不會拿到同一號。
        int pickupNo=((Number)repo.one("SELECT COALESCE(MAX(pickup_no),0)+1 AS next_no FROM pos_order WHERE store_id=? AND business_date=?",
            store.id(),date).get("next_no")).intValue();
        long orderId;
        try { orderId=repo.insert("order_id", """
            INSERT INTO pos_order(store_id,order_no,business_date,member_phone,source,payment,total,received_cash,change_cash,
                status,distance,duration,address_note,note,created_by,created_at,request_hash,payment_status,paid_amount,cashier_staff_id,pickup_no)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,store.id(),orderNo,date,request.memberPhone(),request.source().name(),request.payment()==null?null:request.payment().name(),total,
            request.receivedCash(),request.payment()==Payment.CASH?request.receivedCash().subtract(total):null,
            initialStatus(request.unpaid()),request.distance(),request.duration(),request.addressNote(),request.note(),staff.id(),now,hash,
            request.unpaid()?"UNPAID":"PAID",request.unpaid()?Money.ZERO:total,
            // 收銀員（070）：POS 前台的單記下當下的收銀員（沒設定或已下班就是空的）
            "POS".equals(staff.level())?cashiers.current(store.id(),date):null,pickupNo);
        } catch (org.springframework.dao.DuplicateKeyException sameRequest) {
            // 同一個 requestId 的重送剛好同時進來、另一筆已先寫入：回傳那一張，不建第二張
            existing=repo.rows("SELECT * FROM pos_order WHERE order_no=?",orderNo);
            if (existing.isEmpty()) throw sameRequest;
            return replay(existing.getFirst(),hash,staff.id());
        }
        // 存下當時的品名與售價；以後改菜單，不回頭改歷史訂單。
        for(Priced line:priced) {
            Item item=line.item();
            long itemId=repo.insert("item_id", """
                INSERT INTO order_item(order_id,product_id,product_name,size,temp_ice,sugar,qty,unit_price,status,note)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """,orderId,item.productId(),line.product().get("name"),item.size().name(),item.tempIce().name(),
                item.sugar().name(),item.qty(),line.price(),initialStatus(request.unpaid()),item.note());
            // price_at_order 是一份的價格，qty 是份數（039），free_qty 是其中免費的份數（046）
            for(var topping:line.toppings()) repo.update("INSERT INTO order_item_topping(item_id,topping_id,topping_name,qty,free_qty,price_at_order) VALUES (?,?,?,?,?,?)",
                itemId,topping.get("topping_id"),topping.get("name"),topping.get("qty"),topping.get("free_qty"),topping.get("price"));
            // 客製選項存當時的名稱、份數（041）與每份價格差（075）
            for(var option:line.options()) repo.update("INSERT INTO order_item_option(item_id,option_id,option_name,qty,price_at_order) VALUES (?,?,?,?,?)",
                itemId,option.get("option_id"),option.get("name"),option.get("qty"),option.get("price_delta"));
        }
        // 已收款就開發票（072）；稍後收款的單等收款時才開
        if (!request.unpaid()) invoices.sync(orderId,request.invoice(),null,staff.id());
        return repo.detail(orderId);
    }

    // 這杯飲品這個容量的價格（030）；沒有賣這個容量就擋下，不會用其他容量的價格代替。
    private static BigDecimal sizePrice(Map<String,Object> product,Size size) {
        String column=switch(size) { case M -> "price_m"; case L -> "price_l"; case BOTTLE -> "price_bottle"; };
        if (product.get(column)==null) {
            String label=switch(size) { case M -> "中杯"; case L -> "大杯"; case BOTTLE -> "瓶裝"; };
            throw ApiException.bad("「"+product.get("name")+"」未販售"+label);
        }
        return Money.from(product,column);
    }

    private Map<String,Object> replay(Map<String,Object> order,String hash,long staffId) {
        if (!hash.equals(order.get("request_hash")) || number(order,"created_by")!=staffId)
            throw ApiException.conflict("此 requestId 已用於不同的訂單內容或員工，請勿重用");
        return repo.detail(number(order,"order_id"));
    }
    private String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch(Exception ex) { throw new IllegalStateException(ex); }
    }
    private String hashRequest(Create request) {
        // 固定欄位順序與舊名稱，讓舊版送單重試的雜湊仍能比對；金額格式差異會先統一。
        var fields=new LinkedHashMap<String,Object>();
        fields.put("requestId",request.requestId()); fields.put("source",request.source());
        fields.put("payment",request.payment()); fields.put("memberPhone",request.memberPhone());
        fields.put("receivedCash",Money.canonical(request.receivedCash()));
        fields.put("distanceM",Money.canonical(request.distance()));
        fields.put("durationSeconds",request.duration()); fields.put("addressNote",request.addressNote());
        fields.put("note",request.note()); fields.put("items",request.items());
        if(request.unpaid()) fields.put("unpaid",true);
        return hash(rules.write(fields));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    // 替「先接單、稍後付款」的舊訂單補收款，只記錄店員確認的結果，沒有呼叫金流平台。
    public Map<String,Object> collect(long id,Collect request,String username) {
        var staff=actor(username); var order=lockOrder(id,staff);
        if(request.payment()==Payment.UBER_EATS) throw ApiException.bad("Uber Eats 不是付款方式");
        if("PAID".equals(order.get("payment_status"))) {
            if(request.payment().name().equals(order.get("payment")) &&
                Objects.equals(Money.canonical(request.receivedCash()),Money.canonical((BigDecimal)order.get("received_cash"))))
                return repo.detail(id);
            throw ApiException.conflict("此訂單已收款，請重新整理確認，不可重複收款");
        }
        if("CANCELLED".equals(order.get("status"))) throw ApiException.conflict("已取消之訂單無法收款");
        InvoiceService.normalize(request.invoice());
        BigDecimal amount=Money.from(order,"total"),cash=request.receivedCash();
        if(request.payment()==Payment.CASH) {
            if(cash==null || Money.checked(cash).compareTo(amount)<0) throw ApiException.bad("實收現金不足");
        } else if(cash!=null) throw ApiException.bad("非現金付款無須填寫實收現金");
        repo.update("UPDATE pos_order SET payment_status='PAID',payment=?,paid_amount=?,received_cash=?,change_cash=?,updated_at=? WHERE order_id=?",
            request.payment().name(),amount,cash,cash==null?null:cash.subtract(amount),LocalDateTime.now(clock),id);
        // 結帳就完成：收到錢這張就完成了
        if (completeOnCheckout) markCompleted(id);
        invoices.sync(id,request.invoice(),null,staff.id()); // 收到錢才開發票（072）
        return repo.detail(id);
    }
    /** 新訂單的狀態：結帳就完成時，已收款的直接完成（PICKED_UP），未收款的 PENDING；舊流程一律 PENDING。 */
    private String initialStatus(boolean unpaid) {
        return completeOnCheckout && !unpaid ? "PICKED_UP" : "PENDING";
    }

    /** 把這張訂單還沒取消的品項都設成完成（PICKED_UP），再重算整單狀態。 */
    private void markCompleted(long orderId) {
        repo.update("UPDATE order_item SET status='PICKED_UP',updated_at=? WHERE order_id=? AND status IN ('PENDING','MAKING','DONE')",
            LocalDateTime.now(clock),orderId);
        refresh(orderId);
    }

    /**
     * 「完成」：已收款、還沒完成的訂單（例如改成結帳就完成之前留下來的待製作、製作中訂單）直接完成。
     * 未收款要先收款。已經完成或取消的重送直接回原單。
     */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> complete(long id,String username) {
        var staff=actor(username); var order=lockOrder(id,staff);
        if("UNPAID".equals(order.get("payment_status"))) throw ApiException.conflict("此訂單尚未收款，請先完成收款");
        markCompleted(id);
        return repo.detail(id);
    }
    // 日結後禁止改單；鎖定順序統一為「開班 → 訂單 → 明細／庫存」。
    private void lockShift(long storeId,LocalDate date) {
        var rows=repo.rows("SELECT * FROM daily_shift WHERE store_id=? AND business_date=? FOR UPDATE",storeId,date);
        if(rows.isEmpty() || !"OPEN".equals(rows.getFirst().get("status")))
            throw ApiException.conflict("此營業日尚未開班或已日結，無法結帳或修改訂單");
    }
    /** 訂單必須是登入帳號那間店的；別間店的訂單當作找不到（052）。回傳訂單主檔。 */
    public Map<String,Object> requireOrderOfStore(long id) { return requireOrderOfStore(id,stores.id()); }
    private Map<String,Object> requireOrderOfStore(long id,long storeId) {
        var rows=repo.rows("SELECT * FROM pos_order WHERE order_id=? AND store_id=?",id,storeId);
        if(rows.isEmpty()) throw ApiException.missing("找不到指定資料");
        return rows.getFirst();
    }
    public Map<String,Object> requireOrderOfStore(long id,Staff staff) { return requireOrderOfStore(id,storeOf(staff)); }
    /** 登入帳號的分店編號（服務可能在 HTTP 請求以外被呼叫，所以從員工資料找）。 */
    private long storeOf(Staff staff) { return stores.of(staff).id(); }
    private Map<String,Object> lockOrder(long id,Staff staff) {
        var before=requireOrderOfStore(id,storeOf(staff));
        lockShift(number(before,"store_id"),LocalDate.parse(before.get("business_date").toString()));
        return repo.one("SELECT * FROM pos_order WHERE order_id=? FOR UPDATE",id);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    // 單筆明細只能向前：待製作 → 製作中 → 完成待取 → 已取餐；取消另走 cancel。
    public Map<String,Object> changeStatus(long orderId,long itemId,ItemStatus next,String username) {
        var staff=actor(username); var order=lockOrder(orderId,staff);
        var item=repo.one("SELECT * FROM order_item WHERE order_id=? AND item_id=? FOR UPDATE",orderId,itemId);
        String previous=item.get("status").toString();
        if(previous.equals(next.name())) return repo.detail(orderId);
        boolean valid=(previous.equals("PENDING") && next==ItemStatus.MAKING)
            || (previous.equals("MAKING") && next==ItemStatus.DONE)
            || (previous.equals("DONE") && next==ItemStatus.PICKED_UP);
        if(!valid) throw ApiException.conflict("狀態只能依待製作、製作中、完成、已取餐順序推進；取消請使用取消 API");
        if(next==ItemStatus.PICKED_UP && "UNPAID".equals(order.get("payment_status")))
            throw ApiException.conflict("請先完成收款，再標記已取餐");
        repo.update("UPDATE order_item SET status=?,updated_at=? WHERE item_id=?",next.name(),LocalDateTime.now(clock),itemId);
        refresh(orderId);
        return repo.detail(orderId);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    // 整單操作只推進符合上一階段的明細；整單取餐還要求已收款且沒有未完成飲品。
    public Map<String,Object> changeAllStatuses(long orderId,ItemStatus next,String username) {
        var staff=actor(username); var order=lockOrder(orderId,staff);
        String previous=switch(next) {
            case MAKING -> "PENDING";
            case DONE -> "MAKING";
            case PICKED_UP -> "DONE";
            default -> throw ApiException.bad("整單操作只支援開始製作、製作完成或取餐");
        };
        var items=repo.rows("SELECT * FROM order_item WHERE order_id=? ORDER BY item_id FOR UPDATE",orderId);
        if(next==ItemStatus.PICKED_UP) {
            if("UNPAID".equals(order.get("payment_status"))) throw ApiException.conflict("請先完成收款，再整單取餐");
            if(items.stream().anyMatch(i->Set.of("PENDING","MAKING").contains(i.get("status"))))
                throw ApiException.conflict("尚有飲品未製作完成，無法整單取餐");
        }
        // 已取消、已損耗或已走到後面階段的明細，不會被整單按鈕倒退或覆寫。
        for(var item:items) if(previous.equals(item.get("status")))
            repo.update("UPDATE order_item SET status=?,updated_at=? WHERE item_id=?",next.name(),LocalDateTime.now(clock),item.get("item_id"));
        refresh(orderId);
        return repo.detail(orderId);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    // itemId 為 null 表示整單；有值則取消該明細的全部杯數，目前不拆同筆中的單杯。
    // 尚未製作：轉 CANCELLED；已開始製作：轉 WASTED。點餐不扣帳面庫存，所以取消也不回補。
    public Map<String,Object> cancel(long orderId,Long itemId,Cancel request,String username) {
        Staff staff=actor(username); var order=lockOrder(orderId,staff);
        var items=repo.rows("SELECT * FROM order_item WHERE order_id=? ORDER BY item_id FOR UPDATE",orderId);
        if(itemId!=null) items=items.stream().filter(i->number(i,"item_id")==itemId).toList();
        if(items.isEmpty()) throw ApiException.missing("找不到訂單明細");
        var active=items.stream().filter(i->!Set.of("CANCELLED","WASTED").contains(i.get("status"))).toList();
        if(active.isEmpty()) return repo.detail(orderId); // 重試已取消項目時直接回原單，不再回補或退款。
        // 結帳就完成時，完成的訂單也能取消退款；舊流程已取餐的不能
        if(!completeOnCheckout && active.stream().anyMatch(i->"PICKED_UP".equals(i.get("status"))))
            throw ApiException.conflict("已取餐訂單的退款不在本版操作範圍");
        BigDecimal cancelledValue=active.stream().map(i->Money.from(i,"unit_price").multiply(BigDecimal.valueOf(integer(i,"qty")))).reduce(Money.ZERO,BigDecimal::add);
        // 退款上限同時受「本次取消售價」與「已收款扣掉已退款」限制；未付款自然只能退 0。
        BigDecimal available=Money.from(order,"paid_amount").subtract(Money.from(order,"refunded_amount"));
        BigDecimal maximum=cancelledValue.min(available);
        BigDecimal refund=request.refundAmount()==null?maximum:Money.checked(request.refundAmount());
        if(refund.compareTo(maximum)>0) throw ApiException.bad("退款金額不可超過本次取消品項金額或尚未退還之已收款");
        boolean needsManager=active.stream().anyMatch(i->!"PENDING".equals(i.get("status")));
        // needsManager 是舊變數名；目前已取消 PIN 審核，approved_by 記錄實際操作員工。
        Long approved=needsManager?staff.id():null;
        for(var item:active) {
            // 結帳就完成時一律直接取消，不記飲品損耗（損耗走原料報廢回報）；舊流程已開始製作的轉 WASTED
            boolean pending=completeOnCheckout || "PENDING".equals(item.get("status"));
            repo.update("UPDATE order_item SET status=?,reason=?,approved_by=?,updated_at=? WHERE item_id=?",
                pending?"CANCELLED":"WASTED",request.reason().trim(),"PENDING".equals(item.get("status"))?null:approved,LocalDateTime.now(clock),item.get("item_id"));
        }
        repo.update("UPDATE pos_order SET refunded_amount=refunded_amount+?,change_cash=CASE WHEN payment='CASH' THEN change_cash+? ELSE NULL END WHERE order_id=?",refund,refund,orderId);
        // 將本次退款依明細順序分配，方便追查；只記錄已由店員人工完成的退款。
        BigDecimal remaining=refund;
        for(var item:active) {
            BigDecimal portion=remaining.min(Money.from(item,"unit_price").multiply(BigDecimal.valueOf(integer(item,"qty"))));
            repo.update("UPDATE order_item SET refund_amount=? WHERE item_id=?",portion,item.get("item_id"));
            remaining=remaining.subtract(portion);
        }
        refresh(orderId);
        // 金額變了：作廢原發票，照剩下的品項重開（072）
        invoices.sync(orderId,null,request.reason(),staff.id());
        return repo.detail(orderId);
    }
    /** 新報廢入口只接受製作中／待取餐；預設不退款，退款必須明確傳入。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> recordWastage(long itemId, Cancel request, String username) {
        var staff=actor(username);
        var before=repo.one("SELECT order_id FROM order_item WHERE item_id=?",itemId);
        long orderId=number(before,"order_id");
        lockOrder(orderId,staff);
        var item=repo.one("SELECT status FROM order_item WHERE item_id=? FOR UPDATE",itemId);
        if (!Set.of("MAKING","DONE","WASTED").contains(item.get("status")))
            throw ApiException.conflict("僅製作中或待取餐品項可報廢；待製作品項請使用取消功能，已取餐品項不支援報廢");
        return cancel(orderId,itemId,request,username);
    }

    // 依仍保留的明細重算總額與整單狀態；取消的明細仍保存在資料庫，沒有刪除。
    // total 是保留品項金額；淨收款要算 paid_amount - refunded_amount，兩者不能混用。
    private void refresh(long orderId) {
        var order=repo.order(orderId);
        var live=repo.items(orderId).stream().filter(i->!Set.of("CANCELLED","WASTED").contains(i.get("status"))).toList();
        BigDecimal total=live.isEmpty()?Money.ZERO:Money.from(order,"delivery_fee");
        for(var item:live) total=Money.checked(total.add(Money.from(item,"unit_price").multiply(BigDecimal.valueOf(integer(item,"qty")))));
        String status;
        if(live.isEmpty()) status="CANCELLED";
        else if(live.stream().allMatch(i->"PICKED_UP".equals(i.get("status")))) status="PICKED_UP";
        else if(live.stream().allMatch(i->Set.of("DONE","PICKED_UP").contains(i.get("status")))) status="DONE";
        else if(live.stream().allMatch(i->"PENDING".equals(i.get("status")))) status="PENDING";
        else status="MAKING";
        // change_cash 保留累計退回現金（原找零＋人工退款），不代表只有最初的找零。
        BigDecimal returned="CASH".equals(order.get("payment"))?Money.from(order,"received_cash").subtract(Money.from(order,"paid_amount")).add(Money.from(order,"refunded_amount")):null;
        repo.update("UPDATE pos_order SET total=?,change_cash=?,status=?,updated_at=? WHERE order_id=?",total,returned,status,LocalDateTime.now(clock),orderId);
    }
}
