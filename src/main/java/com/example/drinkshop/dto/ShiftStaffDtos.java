package com.example.drinkshop.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

public final class ShiftStaffDtos {
    private ShiftStaffDtos() {}

    /** 上班／下班打卡：選名字，並輸入本人的打卡密碼（064）。 */
    public record Clock(@NotNull Long staffId, @NotBlank(message = "請輸入打卡密碼") @Size(max = 6, message = "打卡密碼是 4～6 位數字") String pin) {}

    /** 店長修改打卡時間；clockOutAt 為 null 代表改回「還在班」。reason：修改原因（064，一定要填，會留紀錄）。 */
    public record Update(@NotNull LocalDateTime clockInAt, LocalDateTime clockOutAt,
                         @NotBlank(message = "請填寫修改原因") @Size(max = 100, message = "修改原因最多 100 個字") String reason) {}

    /** 員工設定自己的打卡密碼：password＝自己的登入密碼（確認是本人），pin＝4～6 位數字。 */
    public record PinSet(@NotBlank(message = "請輸入登入密碼") String password,
                         @NotBlank(message = "請輸入打卡密碼") @Size(max = 6, message = "打卡密碼是 4～6 位數字") String pin) {}

    /** 店長重設員工的打卡密碼：要填原因。 */
    public record PinReset(@NotBlank(message = "請填寫原因") @Size(max = 100, message = "原因最多 100 個字") String reason) {}

    /**
     * 打卡修改紀錄（064）。action：UPDATE 修改時間、DELETE 刪除紀錄、PIN_RESET 重設打卡密碼。
     * old*／new*：修改前後的上下班時間（刪除時 new* 是 null；重設密碼時都是 null）。
     */
    public record AuditEntry(long logId, long storeId, String storeName, String action, Long shiftStaffId,
                             long staffId, String staffName, LocalDate businessDate,
                             LocalDateTime oldClockInAt, LocalDateTime oldClockOutAt,
                             LocalDateTime newClockInAt, LocalDateTime newClockOutAt,
                             String reason, long changedBy, String changedByName, LocalDateTime changedAt) {}

    /**
     * 打卡頁用：今天的營業日、開班狀態（NONE 未開班／OPEN／CLOSED）與紀錄。
     * canViewAll = true（店長、總部）時 records 是全部；否則只有在班中的人和自己的紀錄。
     */
    public record Today(LocalDate businessDate, String shiftStatus, java.util.List<Response> records, boolean canViewAll) {}

    /**
     * scheduledStartTime / scheduledEndTime：店長排班時間（若有排班）
     * closeType：SELF 自行打卡、AUTO_SCHEDULE 依排班補登、REVIEW 待店長確認、
     * AUTO_SHIFT_CLOSE 隨門市關班、AUTO_MIDNIGHT 舊版午夜補登、MANAGER 店長修改。
     */
    public record Response(Long shiftStaffId, LocalDate businessDate, Long staffId, String staffName,
                           LocalDateTime clockInAt, LocalDateTime clockOutAt, boolean onDuty,
                           Long updatedBy, LocalDateTime updatedAt,
                           LocalTime scheduledStartTime, LocalTime scheduledEndTime,
                           String closeType) {}
}
