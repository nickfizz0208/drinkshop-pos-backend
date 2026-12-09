package com.example.drinkshop.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * 進貨申請（065、076）：店長申請 → 總部核准（可改數量）／退回 → 總部分批出貨（每批一張出貨單）→ 店長逐批確認收貨。
 * 數量一律用原料的基本單位（例如「包」「個」）；畫面可以用包裝單位輸入再換算。每批收貨時實收數加進帳面。
 */
public final class PurchaseDtos {
    private PurchaseDtos() {}

    /** 可以申請的原料（使用中的）。perPack／packUnit：一個包裝有幾個基本單位（例如 1 箱＝24 包）。 */
    public record Item(long inventoryId, String name, String category, String baseUnit, String packUnit, BigDecimal perPack) {}

    /**
     * 一張申請單。status：PENDING、APPROVED、PARTIAL（部分出貨）、SHIPPED（全部出完，有出貨單待收貨）、
     * RECEIVED（全部出完並收貨）、REJECTED、CANCELLED、CLOSED（核准後一批都沒出就結案）。
     * storeRegion：依縣市分的區域（北部、中部…）。closed*：總部把剩下沒出的量結案。
     */
    public record Request(long requestId, long storeId, String storeCode, String storeName, String storeCity, String storeRegion,
                          String status, String note,
                          String requestedByName, String requestedAt,
                          String reviewedByName, String reviewedAt, String reviewNote,
                          String shippedByName, String shippedAt,
                          String receivedByName, String receivedAt, String receiveNote,
                          String closedByName, String closedAt, String closeNote,
                          List<Line> lines, List<Shipment> shipments) {}

    /**
     * 一項原料：申請數、核准數（null＝還沒核准）、累計出貨數、累計實收數（null＝還沒有）、
     * remainingQty：還可以出貨的量（核准－已出；結案或不在出貨階段時是 0）。
     */
    public record Line(long lineId, long inventoryId, String name, String category, String baseUnit, String packUnit, BigDecimal perPack,
                       BigDecimal requestedQty, BigDecimal approvedQty, BigDecimal shippedQty, BigDecimal receivedQty,
                       BigDecimal remainingQty) {}

    /** 一批出貨。seq：這張申請單的第幾批。status：SHIPPED 待收貨、RECEIVED 已收貨。 */
    public record Shipment(long shipmentId, int seq, String status, String note,
                           String shippedByName, String shippedAt,
                           String receivedByName, String receivedAt, String receiveNote,
                           List<ShipmentLine> lines) {}

    /** 這批的一項：出貨數、實收數（null＝還沒收貨）。lineId：對應申請單的哪一項。 */
    public record ShipmentLine(long shipmentLineId, long lineId, long inventoryId, String name, String baseUnit, String packUnit,
                               BigDecimal perPack, BigDecimal shippedQty, BigDecimal receivedQty) {}

    // ---- 店長 ----

    public record CreateLine(@NotNull @Positive Long inventoryId,
                             @NotNull @DecimalMin(value = "0.01", message = "數量須大於 0")
                             @Digits(integer = 10, fraction = 2, message = "數量最多小數 2 位") BigDecimal qty) {}

    public record Create(@Size(max = 200, message = "備註最多 200 字") String note,
                         @NotEmpty(message = "請至少選擇一項原料") @Size(max = 100, message = "一次最多 100 項") List<@Valid @NotNull CreateLine> lines) {}

    public record ReceiveLine(@NotNull @Positive Long lineId,
                              @NotNull @DecimalMin(value = "0", message = "實收數量不可小於 0")
                              @Digits(integer = 10, fraction = 2, message = "數量最多小數 2 位") BigDecimal receivedQty) {}

    /** 確認收貨（舊版，整張只有一批待收貨時用）：每一項實收多少（lineId＝申請單的項目；不給就照這批出貨數）。 */
    public record Receive(@Size(max = 200, message = "說明最多 200 字") String note,
                          @Size(max = 100) List<@Valid @NotNull ReceiveLine> lines) {}

    public record ReceiveShipmentLine(@NotNull @Positive Long shipmentLineId,
                                      @NotNull @DecimalMin(value = "0", message = "實收數量不可小於 0")
                                      @Digits(integer = 10, fraction = 2, message = "數量最多小數 2 位") BigDecimal receivedQty) {}

    /** 確認一批收貨：每一項實收多少（不給就照這批出貨數）。 */
    public record ReceiveShipment(@Size(max = 200, message = "說明最多 200 字") String note,
                                  @Size(max = 100) List<@Valid @NotNull ReceiveShipmentLine> lines) {}

    // ---- 總部 ----

    public record ApproveLine(@NotNull @Positive Long lineId,
                              @NotNull @DecimalMin(value = "0", message = "核准數量不可小於 0")
                              @Digits(integer = 10, fraction = 2, message = "數量最多小數 2 位") BigDecimal approvedQty) {}

    /** 核准：每一項核准多少（不給就照申請數）；至少要有一項大於 0。 */
    public record Approve(@Size(max = 200, message = "說明最多 200 字") String note,
                          @Size(max = 100) List<@Valid @NotNull ApproveLine> lines) {}

    public record Reject(@NotBlank(message = "請填寫退回原因") @Size(max = 200, message = "原因最多 200 字") String reason) {}

    public record ShipLine(@NotNull @Positive Long lineId,
                           @NotNull @DecimalMin(value = "0", message = "出貨數量不可小於 0")
                           @Digits(integer = 10, fraction = 2, message = "數量最多小數 2 位") BigDecimal qty) {}

    /** 出一批貨：每一項這次出多少（0＝這次不出；lines 不給＝剩下的全部出）。 */
    public record Ship(@Size(max = 200, message = "說明最多 200 字") String note,
                       @Size(max = 100) List<@Valid @NotNull ShipLine> lines) {}

    public record BatchShipLine(@NotNull @Positive Long requestId, @NotNull @Positive Long lineId,
                                @NotNull @DecimalMin(value = "0.01", message = "出貨數量須大於 0")
                                @Digits(integer = 10, fraction = 2, message = "數量最多小數 2 位") BigDecimal qty) {}

    /** 依品項一次出給好幾間店：每張申請單各開一張出貨單。 */
    public record BatchShip(@Size(max = 200, message = "說明最多 200 字") String note,
                            @NotEmpty(message = "請至少選擇一項出貨品項") @Size(max = 500, message = "一次最多 500 項") List<@Valid @NotNull BatchShipLine> lines) {}

    /** 結案：剩下沒出的量不再出貨，一定要寫原因。 */
    public record Close(@NotBlank(message = "請填寫結案原因") @Size(max = 200, message = "原因最多 200 字") String reason) {}

    /** 總部清單上方的數量：待處理、待出貨（含部分出貨）、待收貨（有出貨單還沒收貨）的張數。 */
    public record Counts(long pending, long approved, long shipped) {}

    // ---- 品項進貨紀錄 ----

    /**
     * 一項原料在一間分店、一段期間的進貨量。
     * shippedQty／shipmentCount：出貨日在期間內的出貨量與批數；receivedQty：收貨日在期間內的實收量；
     * shortQty：收貨日在期間內的那些批，出貨量－實收量（正數＝少收）。
     */
    public record HistoryRow(long inventoryId, String name, String category, String baseUnit, String packUnit, BigDecimal perPack,
                             long storeId, String storeCode, String storeName, String storeRegion,
                             BigDecimal shippedQty, long shipmentCount, BigDecimal receivedQty, BigDecimal shortQty) {}
}
