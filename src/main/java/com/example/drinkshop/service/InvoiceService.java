package com.example.drinkshop.service;

import com.example.drinkshop.dto.OrderRequests.InvoiceInfo;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import static com.example.drinkshop.repository.PosRepository.number;

/**
 * 模擬電子發票（072）：不向國稅局配號、不上傳財政部平台，字軌號碼由系統自己編。
 *
 * 規則只有一條：一張訂單「已收款」時，有效（ISSUED）的發票金額要等於實收－已退款。
 * 每次結帳、收款、取消、報廢之後呼叫 sync()：
 *   - 還沒有發票 → 開立一張；
 *   - 金額對不上（取消了某一杯、整張取消）→ 作廢原發票，照剩下的品項重開一張（全部取消就只作廢）；
 *   - 對得上 → 什麼都不做（重送、重試不會多開）。
 * 必須在呼叫端的交易裡、已經鎖住訂單之後呼叫（OrderService 的 create／collect／cancel 都是）。
 */
@Service
public class InvoiceService {
    private final PosRepository repo;
    private final RuleService json;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    /** 模擬字軌（2 個大寫英文字母）。 */
    @Value("${pos.invoice.track:TS}")
    private String track;
    /** 模擬的賣方統編；正式營運要換成店家真正的統編。 */
    @Value("${pos.invoice.seller-ban:00000000}")
    private String sellerBan;

    public InvoiceService(PosRepository repo, RuleService json, Clock clock) {
        this.repo = repo; this.json = json; this.clock = clock;
    }

    /** 統編、載具、捐贈碼的組合檢查（格式由 DTO 的 @Pattern 檢查）。空字串當作沒填。 */
    public static InvoiceInfo normalize(InvoiceInfo info) {
        if (info == null) return null;
        String ban = blank(info.buyerBan()), carrier = blank(info.carrier()), donate = blank(info.donateCode());
        if (donate != null && carrier != null) throw ApiException.bad("手機條碼與捐贈僅可擇一");
        if (donate != null && ban != null) throw ApiException.bad("已填寫統一編號之發票不可捐贈");
        if (ban == null && carrier == null && donate == null) return null;
        return new InvoiceInfo(ban, carrier, donate);
    }
    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    /**
     * 讓這張訂單的發票和實收金額一致。info：第一次開立時顧客給的統編／載具／捐贈（重開時沿用原發票的，傳 null 即可）；
     * reason：作廢原因（取消的理由）。staffId：操作人。
     */
    public void sync(long orderId, InvoiceInfo info, String reason, long staffId) {
        var order = repo.order(orderId);
        if ("UBER_EATS".equals(String.valueOf(order.get("source")))) return; // 外送平台的單由平台開發票
        if (!"PAID".equals(String.valueOf(order.get("payment_status")))) return;
        int amount = Money.from(order, "paid_amount").subtract(Money.from(order, "refunded_amount"))
            .setScale(0, RoundingMode.HALF_UP).intValueExact();
        var current = repo.rows("SELECT * FROM invoice WHERE order_id=? AND status='ISSUED' ORDER BY invoice_id DESC", orderId);
        Map<String, Object> active = current.isEmpty() ? null : current.getFirst();
        if (active != null && ((Number) active.get("amount")).intValue() == amount) return;

        InvoiceInfo buyer = active == null ? normalize(info)
            : new InvoiceInfo((String) active.get("buyer_ban"), (String) active.get("carrier"), (String) active.get("donate_code"));
        LocalDateTime now = LocalDateTime.now(clock);
        if (active != null) {
            repo.update("UPDATE invoice SET status='VOID',voided_at=?,void_reason=?,voided_by=? WHERE invoice_id=?",
                now, reason == null || reason.isBlank() ? "訂單金額變更" : reason.trim(), staffId, active.get("invoice_id"));
        }
        if (amount <= 0) return; // 全部取消、全部退款：只作廢
        long newId = issue(order, amount, buyer, now, staffId);
        if (active != null) repo.update("UPDATE invoice SET replaced_by=? WHERE invoice_id=?", newId, active.get("invoice_id"));
    }

    private long issue(Map<String, Object> order, int amount, InvoiceInfo buyer, LocalDateTime now, long staffId) {
        long orderId = number(order, "order_id");
        // 品項快照：只放還沒取消、沒報廢的品項；外送費另外一行
        var lines = new ArrayList<Map<String, Object>>();
        for (var item : repo.items(orderId)) {
            String status = String.valueOf(item.get("status"));
            if ("CANCELLED".equals(status) || "WASTED".equals(status)) continue;
            var line = new LinkedHashMap<String, Object>();
            line.put("name", item.get("product_name"));
            if (!"GOODS".equals(item.get("kind"))) line.put("size", item.get("size")); // 商品（購物袋等）沒有杯型
            line.put("qty", ((Number) item.get("qty")).intValue());
            line.put("unit_price", Money.from(item, "unit_price").setScale(0, RoundingMode.HALF_UP).intValue());
            lines.add(line);
        }
        BigDecimal fee = order.get("delivery_fee") == null ? BigDecimal.ZERO : Money.from(order, "delivery_fee");
        if (fee.signum() > 0 && !lines.isEmpty()) lines.add(line("外送費", fee.setScale(0, RoundingMode.HALF_UP).intValue()));
        // 店員手動退的錢比取消的品項少（或多）時，品項加總會和實收對不上：補一行調整，讓明細加總等於發票金額
        int listed = lines.stream().mapToInt(l -> (int) l.get("qty") * (int) l.get("unit_price")).sum();
        if (listed != amount) lines.add(line("金額調整", amount - listed));
        // 含稅價拆成未稅銷售額＋5% 稅額
        int sales = BigDecimal.valueOf(amount).divide(new BigDecimal("1.05"), 0, RoundingMode.HALF_UP).intValue();
        int year = now.getYear() - 1911, month = now.getMonthValue();
        String period = String.format("%03d%02d", year, month % 2 == 0 ? month : month + 1);
        return repo.insert("invoice_id", """
            INSERT INTO invoice(store_id,order_id,invoice_no,period,random_code,issued_at,amount,sales_amount,tax_amount,
                seller_ban,buyer_ban,carrier,donate_code,printed,items_json,status,issued_by)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'ISSUED',?)
            """, order.get("store_id"), orderId, nextNumber(), period, String.format("%04d", random.nextInt(10000)), now,
            amount, sales, amount - sales, sellerBan,
            buyer == null ? null : buyer.buyerBan(), buyer == null ? null : buyer.carrier(), buyer == null ? null : buyer.donateCode(),
            buyer == null || (buyer.carrier() == null && buyer.donateCode() == null),
            json.write(lines), staffId);
    }

    private static Map<String, Object> line(String name, int price) {
        var line = new LinkedHashMap<String, Object>();
        line.put("name", name); line.put("qty", 1); line.put("unit_price", price);
        return line;
    }

    /** 下一個發票號碼：鎖住這個字軌的流水號，同時開立的發票會排隊，不會重號。 */
    private String nextNumber() {
        var rows = repo.rows("SELECT next_no FROM invoice_counter WHERE track=? FOR UPDATE", track);
        if (rows.isEmpty()) {
            try { repo.update("INSERT INTO invoice_counter(track,next_no) VALUES (?,1)", track); }
            catch (DuplicateKeyException race) { /* 別的交易剛好先建好了 */ }
            rows = repo.rows("SELECT next_no FROM invoice_counter WHERE track=? FOR UPDATE", track);
        }
        int next = ((Number) rows.getFirst().get("next_no")).intValue();
        if (next > 99_999_999) throw ApiException.conflict("模擬字軌 " + track + " 的號碼已用盡，請於設定中更換字軌");
        repo.update("UPDATE invoice_counter SET next_no=? WHERE track=?", next + 1, track);
        return track + String.format("%08d", next);
    }
}
