package com.example.drinkshop.dto;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

/** 總部加料主檔、點餐衝突規則（只限 HQ）。 */
public final class HqMenuDtos {
    private HqMenuDtos() { }

    /**
     * 加料。inventoryId／prepId 擇一（用哪個原料或半成品做）；materialName 是那個原料或半成品的名稱。
     * materialQty：加一份扣多少用料（原料用基本單位、半成品用份，059）。
     * liquidDeduct：加一份從飲品的液體總量（冰量表）扣幾毫升（060、061，0＝不扣）。
     * maxQty：每杯最多幾份（1～5）；free：可以組成組合飲品、奶茶鮮奶分類首份免費（046）。
     * onSale、showInSale：跟原料一樣只分使用中（都 TRUE）、封存（都 FALSE）；停售是各店決定。
     */
    public record ToppingRow(long toppingId, String name, BigDecimal price, Long inventoryId, Long prepId, String materialName,
                             String materialUnit, BigDecimal materialQty, BigDecimal liquidDeduct, int maxQty, boolean free, boolean onSale, boolean showInSale) { }

    public record ToppingRequest(
            @NotBlank(message = "請填寫加料名稱") @Size(max = 30, message = "加料名稱最多 30 字") String name,
            @NotNull(message = "請填寫價格") @DecimalMin(value = "0", message = "價格不可為負數")
            @Digits(integer = 8, fraction = 2, message = "價格最多小數 2 位") BigDecimal price,
            Long inventoryId,
            Long prepId,
            @DecimalMin(value = "0.001", message = "每份用量最少 0.001") @Digits(integer = 8, fraction = 3, message = "每份用量最多小數 3 位") BigDecimal materialQty,
            @DecimalMin(value = "0", message = "扣除液體量不可為負數") @Digits(integer = 8, fraction = 3, message = "扣除液體量最多小數 3 位") BigDecimal liquidDeduct,
            @NotNull(message = "請填寫每杯份數上限") @Min(value = 1, message = "每杯最少 1 份") @Max(value = 5, message = "每杯最多 5 份") Integer maxQty,
            Boolean free,
            Boolean onSale,
            Boolean showInSale) { }

    /**
     * 衝突規則（conflict_rule）。type：FORBID 禁止加料、MUTEX 加料互斥、MAX_COUNT 加料種類上限、AUTO_ADJUST 固定溫度冰量／甜度。
     * 條件：category＝只套用這個飲品分類（null＝全部）；tempIceIn＝只在這些溫度冰量時套用（空＝不限）。
     * editable＝FALSE：舊格式（資料庫手寫的 temperatureIn、temperature、ice、舊甜度），畫面上只能啟用／停用、刪除。
     */
    public record RuleRow(long ruleId, String type, String category, List<String> tempIceIn, List<Long> toppingIds,
                          Integer maxDistinct, String setTempIce, String setSugar, String message, boolean enabled,
                          boolean editable, String summary) { }

    public record RuleRequest(
            @NotBlank(message = "請選擇規則類型") String type,
            @Size(max = 30, message = "分類最多 30 字") String category,
            @Size(max = 9, message = "溫度冰量選擇數量超出上限") List<@NotBlank String> tempIceIn,
            @Size(max = 50, message = "加料最多選 50 種") List<@NotNull Long> toppingIds,
            Integer maxDistinct,
            String setTempIce,
            String setSugar,
            @NotBlank(message = "請填寫提示訊息") @Size(max = 200, message = "提示訊息最多 200 字") String message,
            Boolean enabled) { }

    /** 飲品的使用中（TRUE）／封存（FALSE）。封存：每間店都不能賣，也不出現在停售管理頁、配方頁（總部按「顯示封存」才看得到）。 */
    public record ProductState(@NotNull(message = "請選擇使用中或封存") Boolean active) { }

    public record ProductStateRow(long productId, boolean archived) { }

    /**
     * 飲品售價（總部飲品頁）：中杯、大杯、瓶裝各一個價格，空的＝這個容量不賣；至少要賣一種。
     * 只收整數元。改價只影響之後的新訂單：舊訂單存的是當時的售價（order_item.unit_price），不會跟著變。
     */
    public record ProductPrices(
            @DecimalMin(value = "0", message = "售價不可為負數") @Digits(integer = 6, fraction = 0, message = "售價須為整數，最多 6 位數") BigDecimal priceM,
            @DecimalMin(value = "0", message = "售價不可為負數") @Digits(integer = 6, fraction = 0, message = "售價須為整數，最多 6 位數") BigDecimal priceL,
            @DecimalMin(value = "0", message = "售價不可為負數") @Digits(integer = 6, fraction = 0, message = "售價須為整數，最多 6 位數") BigDecimal priceBottle) { }

    /** kind（073）：DRINK 飲料、GOODS 非飲料商品（只用一個售價，記在 priceM）。main（046）：分類主打＝可以當組合底的飲品。 */
    public record ProductPricesRow(long productId, String name, String kind, BigDecimal priceM, BigDecimal priceL, BigDecimal priceBottle,
                                   boolean main) { }

    /**
     * 客製選項（041、075）：priceDelta 每份加減幾元（負數＝折扣，例如環保杯 −5）；
     * sizes 只有這些容量能選（M、L、BOTTLE，空的＝都能選）；group 同一組一杯只能選一個（例如「自備容器」）。
     */
    public record OptionRow(long optionId, String name, BigDecimal priceDelta, int maxQty, List<String> sizes, String group,
                            int sortOrder, boolean active) { }

    public record OptionRequest(
            @NotBlank(message = "請填寫客製名稱") @Size(max = 30, message = "客製名稱最多 30 字") String name,
            @NotNull(message = "請填寫價格差（無增減請填 0）") @DecimalMin(value = "-9999", message = "價格差最少 -9999")
            @DecimalMax(value = "9999", message = "價格差最多 9999") @Digits(integer = 4, fraction = 0, message = "價格差須為整數") BigDecimal priceDelta,
            @NotNull(message = "請填寫每杯份數上限") @Min(value = 1, message = "每杯最多 1～5 份") @Max(value = 5, message = "每杯最多 1～5 份") Integer maxQty,
            List<@Pattern(regexp = "M|L|BOTTLE", message = "容量僅限 M、L、BOTTLE") String> sizes,
            @Size(max = 20, message = "群組名稱最多 20 字") String group,
            Integer sortOrder,
            Boolean active) { }

    /** 分類主打（product.main，046）：TRUE＝點餐頁會列出「加料＋這杯」的組合（例如珍珠＋奶茶＝珍珠奶茶）。 */
    public record ProductMain(@NotNull(message = "請選擇是否為分類主打") Boolean main) { }

    /**
     * 冰量表（060）：amounts＝各溫度冰量一杯的液體總量（毫升，061；key 是 HOT、WARM…EXTRA；null 或沒給＝照配方份數）。
     * 加料每份扣多少在加料主檔（ToppingRow.liquidDeduct）。
     */
    public record LiquidSettings(java.util.Map<String, BigDecimal> amounts) { }

    /** 一杯飲品裡哪些材料隨冰量（其他的照固定份數）。 */
    public record LiquidLine(@NotNull(message = "請提供材料種類") String kind, @NotNull(message = "請提供材料") Long id) { }

    public record ProductLiquid(@NotNull(message = "請提供隨冰量材料清單（可為空）") @Size(max = 50) List<@jakarta.validation.Valid LiquidLine> materials) { }

    /** 只改啟用／停用（舊格式規則也可以）。 */
    public record RuleEnabled(@NotNull(message = "請選擇啟用或停用") Boolean enabled) { }

    /** 規則頁要用的選單：飲品分類、加料。 */
    public record Option(long id, String name) { }

    public record RuleList(List<RuleRow> rules, List<String> categories, List<Option> toppings) { }
}
