package com.example.drinkshop.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 店長的店面管理（069）：自動關店時間、員工帳號。 */
public final class StoreManageDtos {
    private StoreManageDtos() { }

    /** autoCloseTime：結算時間 HH:mm（營業日的分界，時間到一定自動關店），null＝還沒設定、照日曆。 */
    public record Settings(long storeId, String storeCode, String storeName, String autoCloseTime) { }

    public record SaveSettings(@NotBlank(message = "請設定結算時間")
                               @Pattern(regexp = "([01][0-9]|2[0-3]):[0-5][0-9]", message = "時間格式須為 HH:mm") String autoCloseTime) { }

    /** 員工帳號（不含密碼）。clockPinSet：打卡密碼設好了沒（POS 共用帳號不用）。 */
    public record StaffRow(long staffId, String username, String name, String level, boolean active, boolean clockPinSet,
                           String createdAt) { }

    /** 店長能設定的等級：STAFF 店員、POS 前台、POS_BACK 後台。 */
    public record CreateStaff(
            @NotBlank(message = "請填寫帳號") @Pattern(regexp = "[A-Za-z0-9_.-]{3,30}", message = "帳號須為 3～30 碼英文、數字或 _ . -") String username,
            @NotBlank(message = "請填寫姓名") @Size(max = 50, message = "姓名最多 50 字") String name,
            @NotBlank(message = "請選擇等級") String level,
            @NotBlank(message = "請填寫初始密碼") @Size(min = 8, max = 64, message = "密碼須為 8～64 字") String password) { }

    public record UpdateStaff(
            @NotBlank(message = "請填寫姓名") @Size(max = 50, message = "姓名最多 50 字") String name,
            @NotBlank(message = "請選擇等級") String level) { }

    public record SetActive(@NotNull Boolean active, @Size(max = 200, message = "原因最多 200 字") String reason) { }

    public record ResetPassword(@NotBlank(message = "請填寫新密碼") @Size(min = 8, max = 64, message = "密碼須為 8～64 字") String password) { }
}
