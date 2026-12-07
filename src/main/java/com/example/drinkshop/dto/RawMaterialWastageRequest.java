package com.example.drinkshop.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 原料報廢登記請求傳輸物件（扁平化 DTO）
 */
public record RawMaterialWastageRequest(
        // 原料庫存編號（必填）
        @NotNull @Positive Long inventoryId,

        // 報廢損耗數量（必填，必須大於 0）
        @NotNull(message = "報廢數量不可為空")
        @Positive(message = "報廢數量必須大於 0")
        @Digits(integer = 10, fraction = 2, message = "報廢數量格式不正確")
        BigDecimal wastageQty,

        // 報廢損耗原因說明（例如 過期、變質、打翻、煮壞）
        @NotBlank(message = "報廢原因不可為空")
        @Size(max = 255, message = "報廢原因不可超過 255 字元")
        // 通報人一律由後端以目前登入帳號記錄，前端不能指定
        String reason,

        // 從倉庫直接報廢（074）：true＝倉庫裡還沒取料就報廢，照數量扣帳面；沒給或 false＝已經取料拿出來的，不扣
        Boolean fromWarehouse
) {
    public RawMaterialWastageRequest(BigDecimal wastageQty, String reason) {
        this(null, wastageQty, reason, null);
    }
    public RawMaterialWastageRequest(Long inventoryId, BigDecimal wastageQty, String reason) {
        this(inventoryId, wastageQty, reason, null);
    }
}

