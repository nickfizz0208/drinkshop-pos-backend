package com.example.drinkshop.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

/** 總部原料、半成品主檔管理（只限 HQ）。 */
public final class MaterialAdminDtos {
    private MaterialAdminDtos() { }

    /**
     * 原料。onSale：總部上架（FALSE＝每間店都不能用，停售連動到半成品、飲品、加料）；
     * showInSale：顯示在停售管理頁；unitCost：每「基本單位」的成本。
     * unitSize＋unitSizeUnit：一個基本單位有多大（數字＋g 或 ml，061），例如鮮奶 1 瓶＝1857 ml；冰量表換算用。
     * unitNote：舊的文字備註（056），已改用 unitSize；061 轉不了的才留著，畫面提示重填。
     * usedInPreps／usedInRecipes／usedInToppings：被幾個半成品、飲品配方、加料用到。
     */
    public record InventoryRow(long inventoryId, String name, String category, String baseUnit, String unitNote,
                               BigDecimal unitSize, String unitSizeUnit, String packUnit, BigDecimal perPack, boolean displayByPack, BigDecimal unitCost, boolean onSale,
                               boolean showInSale, int usedInPreps, int usedInRecipes, int usedInToppings) { }

    public record InventoryRequest(
            @NotBlank(message = "請填寫原料名稱") @Size(max = 50, message = "原料名稱最多 50 字") String name,
            @Size(max = 20, message = "分類最多 20 字") String category,
            @NotBlank(message = "請填寫基本單位") @Size(max = 10, message = "基本單位最多 10 字") String baseUnit,
            @Size(max = 50, message = "單位備註最多 50 字") String unitNote,
            @DecimalMin(value = "0.001", message = "每單位大小須大於 0") @Digits(integer = 9, fraction = 3, message = "每單位大小最多小數 3 位") BigDecimal unitSize,
            String unitSizeUnit,
            @Size(max = 10, message = "包裝單位最多 10 字") String packUnit,
            @DecimalMin(value = "0.01", message = "每包數量須大於 0") @Digits(integer = 10, fraction = 2, message = "每包數量最多小數 2 位") BigDecimal perPack,
            Boolean displayByPack,
            @DecimalMin(value = "0", message = "成本不可為負數") @Digits(integer = 8, fraction = 2, message = "成本最多小數 2 位") BigDecimal unitCost,
            Boolean onSale,
            Boolean showInSale) { }

    /** 半成品的一項材料：原料（inventoryId）或另一個半成品（subPrepId）擇一；qty＝做一份的用量；link＝材料停售時跟著停售。 */
    public record PrepLine(Long inventoryId, Long subPrepId, String name, String unit, BigDecimal qty, boolean link) { }

    /** unitSize＋unitSizeUnit：一份半成品有多大（g 或 ml，061）；unitNote：舊的文字備註（056）。 */
    public record PrepRow(long prepId, String name, String category, String unitNote, BigDecimal unitSize, String unitSizeUnit, String steps, boolean onSale, boolean showInSale,
                          List<PrepLine> ingredients, int usedInPreps, int usedInRecipes, int usedInToppings) { }

    public record PrepLineRequest(
            Long inventoryId,
            Long subPrepId,
            @NotNull(message = "請填寫用量") @DecimalMin(value = "0.001", message = "用量最少 0.001") @Digits(integer = 8, fraction = 3, message = "用量最多小數 3 位") BigDecimal qty,
            Boolean link) { }

    public record PrepRequest(
            @NotBlank(message = "請填寫半成品名稱") @Size(max = 30, message = "半成品名稱最多 30 字") String name,
            @Size(max = 20, message = "分類最多 20 字") String category,
            @Size(max = 50, message = "單位備註最多 50 字") String unitNote,
            @DecimalMin(value = "0.001", message = "每份大小須大於 0") @Digits(integer = 9, fraction = 3, message = "每份大小最多小數 3 位") BigDecimal unitSize,
            String unitSizeUnit,
            @Size(max = 2000, message = "製作步驟最多 2000 字") String steps,
            Boolean onSale,
            Boolean showInSale,
            @NotNull(message = "請提供材料清單（可為空）") @Size(max = 30, message = "材料最多 30 項") List<@Valid PrepLineRequest> ingredients) { }

    /** 分類選單：原料、半成品目前用過的分類。 */
    public record Categories(List<String> inventory, List<String> prep) { }
}
