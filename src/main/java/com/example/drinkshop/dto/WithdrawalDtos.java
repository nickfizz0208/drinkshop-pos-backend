package com.example.drinkshop.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

/** 取料登記（067）：員工從倉庫拿原物料時登記。數量都是原料的基本單位；只留紀錄，不改帳面。 */
public final class WithdrawalDtos {
    private WithdrawalDtos() {}

    /** 可以登記的原料（總部使用中的）。 */
    public record Item(long inventoryId, String name, String category, String baseUnit, String packUnit, BigDecimal perPack) {}

    /** 一筆紀錄。voided＝已作廢（作廢的照樣列出，畫面劃掉）。 */
    public record Row(long withdrawalId, String businessDate, long inventoryId, String name, String baseUnit, String packUnit,
                      BigDecimal perPack, BigDecimal qty, long takenBy, String takenByName, String recordedByName, String takenAt,
                      String note, boolean voided, String voidedByName, String voidedAt, String voidReason) {}

    public record Line(@NotNull @Positive Long inventoryId,
                       @NotNull @DecimalMin(value = "0.01", message = "數量須大於 0")
                       @Digits(integer = 10, fraction = 2, message = "數量最多小數 2 位") BigDecimal qty) {}

    /**
     * 登記：staffId＝拿的人（POS 後台一定要選；店長沒選就是自己）；一次可以登記好幾項原料。
     */
    public record Create(Long staffId,
                         @Size(max = 100, message = "備註最多 100 字") String note,
                         @NotEmpty(message = "請至少填寫一項原料") @Size(max = 50, message = "一次最多 50 項") List<@Valid @NotNull Line> lines) {}

    public record VoidRequest(@NotBlank(message = "請填寫作廢原因") @Size(max = 100, message = "原因最多 100 字") String reason) {}
}
