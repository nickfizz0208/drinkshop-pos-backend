-- 064：防止代打卡、假卡
-- 僅由資料庫負責人確認後執行；需要先執行 052（分店）。可以重複執行（欄位、資料表已經存在就略過）。
-- 這版後端需要 064，請先執行再部署。
--
-- 一、打卡密碼（staff_account）
--   clock_pin_hash：打卡密碼（4～6 位數字）的 BCrypt 雜湊。NULL＝還沒設定，不能打卡。
--     員工用自己的個人帳號登入後設定（要再輸入一次登入密碼）；店長只能把它清掉（重設），不能替別人設定。
--     （舊的 pin_hash 是以前取消訂單用的，跟這個無關。）
--   clock_pin_failed：連續輸錯幾次；clock_pin_locked_until：錯 5 次後鎖到幾點（5 分鐘）。
--
-- 二、打卡修改紀錄（shift_staff_audit_log）：只新增不修改
--   action：UPDATE 店長修改時間、DELETE 店長刪除紀錄、PIN_RESET 店長重設打卡密碼
--   old_*／new_*：修改前後的上下班時間（刪除時 new_* 是空的；重設密碼時都是空的）
--   reason：修改原因（一定要填）；changed_by：誰改的。shift_staff_id 不設外鍵，刪掉的紀錄也查得到。

SET NAMES utf8mb4;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'staff_account' AND COLUMN_NAME = 'clock_pin_hash');
SET @sql = IF(@c = 0, 'ALTER TABLE staff_account ADD COLUMN clock_pin_hash VARCHAR(100) NULL AFTER pin_hash, ADD COLUMN clock_pin_failed INT NOT NULL DEFAULT 0 AFTER clock_pin_hash, ADD COLUMN clock_pin_locked_until DATETIME(6) NULL AFTER clock_pin_failed', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS shift_staff_audit_log (
  log_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  action VARCHAR(10) NOT NULL,
  shift_staff_id BIGINT NULL,
  staff_id BIGINT NOT NULL,
  business_date DATE NULL,
  old_clock_in_at DATETIME(6) NULL,
  old_clock_out_at DATETIME(6) NULL,
  new_clock_in_at DATETIME(6) NULL,
  new_clock_out_at DATETIME(6) NULL,
  reason VARCHAR(100) NOT NULL,
  changed_by BIGINT NOT NULL,
  changed_at DATETIME(6) NOT NULL,
  CONSTRAINT fk_shift_audit_store FOREIGN KEY (store_id) REFERENCES store (store_id),
  CONSTRAINT fk_shift_audit_staff FOREIGN KEY (staff_id) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_shift_audit_by FOREIGN KEY (changed_by) REFERENCES staff_account (staff_id),
  CONSTRAINT chk_shift_audit_action CHECK (action IN ('UPDATE', 'DELETE', 'PIN_RESET')),
  INDEX idx_shift_audit_store (store_id, changed_at)
) ENGINE=InnoDB;
