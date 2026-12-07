package com.example.drinkshop.dto;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

/** 總部分店管理（055）。 */
public final class StoreAdminDtos {
    private StoreAdminDtos() { }

    /** 分店清單的一列。todayShift：今天的日結狀態 OPEN／CLOSED；還沒開班是 null。 */
    public record StoreRow(long storeId, String code, String name, String city, String region,
                           String address, String phone, BigDecimal lat, BigDecimal lng, boolean active,
                           int staffCount, String todayShift, String createdAt, String updatedAt) { }

    /** 修改紀錄。action：CREATE、UPDATE、DEACTIVATE、ACTIVATE。 */
    public record AuditLog(long logId, String action, String detail, String staffName, String createdAt) { }

    /** managers：這間店的店長帳號（含停用的），總部在編輯頁看、新增。 */
    public record StoreDetail(StoreRow store, List<AuditLog> logs, List<ManagerRow> managers) { }

    /** 停用或重新啟用店長帳號；停用一定要寫原因。 */
    public record ManagerActiveRequest(@NotNull Boolean active, @Size(max = 200, message = "原因最多 200 字") String reason) { }

    /** 店長帳號（不含密碼）。 */
    public record ManagerRow(long staffId, String username, String name, boolean active, String createdAt) { }

    /**
     * 總部替分店新增店長帳號。username：3～30 碼英文、數字、底線、點、減號（不分大小寫不能重複）；
     * password：初始密碼 8～64 字，要有英文和數字，請店長登入後自行保管。
     */
    public record CreateManagerRequest(
            @NotBlank(message = "請填寫帳號") @Pattern(regexp = "[A-Za-z0-9_.-]{3,30}", message = "帳號須為 3～30 碼英文、數字或 _ . -") String username,
            @NotBlank(message = "請填寫姓名") @Size(max = 50, message = "姓名最多 50 字") String name,
            @NotBlank(message = "請填寫初始密碼") @Size(min = 8, max = 64, message = "密碼須為 8～64 字") String password) { }

    /** 新增分店。代碼 2～10 碼大寫英文或數字，建立後不能修改。座標要一起給或一起留空。 */
    public record CreateRequest(
            @NotBlank(message = "請填寫分店代碼") @Pattern(regexp = "[A-Za-z0-9]{2,10}", message = "代碼須為 2～10 碼英文或數字") String code,
            @NotBlank(message = "請填寫分店名稱") @Size(max = 30, message = "名稱最多 30 字") String name,
            @NotBlank(message = "請選擇縣市") String city,
            @Size(max = 120, message = "地址最多 120 字") String address,
            @Size(max = 20, message = "電話最多 20 字") @Pattern(regexp = "[0-9()#+\\- ]*", message = "電話僅可包含數字、空白、-、#、()、+") String phone,
            @DecimalMin("-90") @DecimalMax("90") @Digits(integer = 3, fraction = 7) BigDecimal lat,
            @DecimalMin("-180") @DecimalMax("180") @Digits(integer = 3, fraction = 7) BigDecimal lng,
            /** POS 前台、後台帳號的初始密碼（071）：建立分店時一起建這兩個共用帳號，帳號是「代碼小寫_pos」「代碼小寫_back」。 */
            @NotBlank(message = "請填寫 POS 帳號初始密碼") @Size(min = 8, max = 64, message = "POS 密碼須為 8～64 字") String posPassword) { }

    /** 修改分店（代碼不能改）。 */
    public record UpdateRequest(
            @NotBlank(message = "請填寫分店名稱") @Size(max = 30, message = "名稱最多 30 字") String name,
            @NotBlank(message = "請選擇縣市") String city,
            @Size(max = 120, message = "地址最多 120 字") String address,
            @Size(max = 20, message = "電話最多 20 字") @Pattern(regexp = "[0-9()#+\\- ]*", message = "電話僅可包含數字、空白、-、#、()、+") String phone,
            @DecimalMin("-90") @DecimalMax("90") @Digits(integer = 3, fraction = 7) BigDecimal lat,
            @DecimalMin("-180") @DecimalMax("180") @Digits(integer = 3, fraction = 7) BigDecimal lng) { }

    /** 停用或重新啟用；停用一定要寫原因。 */
    public record ActiveRequest(@NotNull Boolean active, @Size(max = 200, message = "原因最多 200 字") String reason) { }

    /** 縣市選單：縣市與所屬區域。 */
    public record CityOption(String city, String region) { }

    /** 地址 → 座標（HERE）。needsReview：比對不夠精確，請到地圖確認。 */
    public record GeocodeResult(BigDecimal lat, BigDecimal lng, String label, boolean needsReview) { }
}
