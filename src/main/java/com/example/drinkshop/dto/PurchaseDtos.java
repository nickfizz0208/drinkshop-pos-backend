package com.example.drinkshop.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * 進貨申請（065）：店長申請 → 總部核准（可改數量）／退回 → 總部出貨 → 店長確認收貨。
 * 數量一律用原料的基本單位（例如「包」「個」）；畫面可以用包裝單位輸入再換算。收貨不改帳面庫存。
 */
public final class PurchaseDtos {
    private PurchaseDtos() {}

    /** 可以申請的原料（使用中的）。perPack／packUnit：一個包裝有幾個基本單位（例如 1 箱＝24 包）。 */
    public record Item(long inventoryId, String name, String category, String baseUnit, String packUnit, BigDecimal perPack) {}

    /** 一張申請單。status：PENDING、APPROVED、SHIPPED、RECEIVED、REJECTED、CANCELLED。 */
    public record Request(long requestId, long storeId, String storeCode, String storeName, String status, String note,
                          String requestedByName, String requestedAt,
                          String reviewedByName, String reviewedAt, String reviewNote,
                          String shippedByName, String shippedAt,
                          String receivedByName, String receivedAt, String receiveNote,
                          List<Line> lines) {}

    /** 一項原料：申請數、核准數（null＝還沒核准）、實收數（null＝還沒收貨）。 */
    public record Line(long lineId, long inventoryId, String name, String baseUnit, String packUnit, BigDecimal perPack,
                       BigDecimal requestedQty, BigDecimal approvedQty, BigDecimal receivedQty) {}

    // ---- 店長 ----

    public record CreateLine(@NotNull @Positive Long inventoryId,
                             @NotNull @DecimalMin(value = "0.01", message = "數量須大於 0")
                             @Digits(integer = 10, fraction = 2, message = "數量最多小數 2 位") BigDecimal qty) {}

    public record Create(@Size(max = 200, message = "備註最多 200 字") String note,
                         @NotEmpty(message = "請至少選擇一項原料") @Size(max = 100, message = "一次最多 100 項") List<@Valid @NotNull CreateLine> lines) {}

    public record ReceiveLine(@NotNull @Positive Long lineId,
                              @NotNull @DecimalMin(value = "0", message = "實收數量不可小於 0")
                              @Digits(integer = 10, fraction = 2, message = "數量最多小數 2 位") BigDecimal receivedQty) {}

    /** 確認收貨：每一項實收多少（不給就當作照核准數收到）。 */
    public record Receive(@Size(max = 200, message = "說明最多 200 字") String note,
                          @Size(max = 100) List<@Valid @NotNull ReceiveLine> lines) {}

    // ---- 總部 ----

    public record ApproveLine(@NotNull @Positive Long lineId,
                              @NotNull @DecimalMin(value = "0", message = "核准數量不可小於 0")
                              @Digits(integer = 10, fraction = 2, message = "數量最多小數 2 位") BigDecimal approvedQty) {}

    /** 核准：每一項核准多少（不給就照申請數）；至少要有一項大於 0。 */
    public record Approve(@Size(max = 200, message = "說明最多 200 字") String note,
                          @Size(max = 100) List<@Valid @NotNull ApproveLine> lines) {}

    public record Reject(@NotBlank(message = "請填寫退回原因") @Size(max = 200, message = "原因最多 200 字") String reason) {}

    /** 總部清單上方的數量：各狀態有幾張（不受日期篩選影響的「待處理」「待出貨」最重要）。 */
    public record Counts(long pending, long approved, long shipped) {}
}
