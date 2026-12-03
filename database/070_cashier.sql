-- 070：POS 前台的收銀員
-- 僅由資料庫負責人確認後執行；需要先執行 052（分店）。可以重複執行（欄位已經存在就略過）。這版後端需要 070。
--
-- daily_shift.cashier_staff_id／cashier_since：這間店今天目前的收銀員、從幾點開始。
--   在 POS 前台上方選，只能選目前在班的人，要輸入本人的打卡密碼；換人就直接改。收銀員打卡下班後就算沒有收銀員。
-- pos_order.cashier_staff_id：這張單結帳時的收銀員（POS 前台的單才有；POS 後台的預約、外送是空的）。
--   以前的訂單是空的。訂單列表、明細會顯示收銀員。

SET NAMES utf8mb4;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'daily_shift' AND COLUMN_NAME = 'cashier_staff_id');
SET @sql := IF(@c = 0, 'ALTER TABLE daily_shift ADD COLUMN cashier_staff_id BIGINT NULL, ADD COLUMN cashier_since DATETIME(6) NULL, ADD CONSTRAINT fk_daily_shift_cashier FOREIGN KEY (cashier_staff_id) REFERENCES staff_account (staff_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pos_order' AND COLUMN_NAME = 'cashier_staff_id');
SET @sql := IF(@c = 0, 'ALTER TABLE pos_order ADD COLUMN cashier_staff_id BIGINT NULL, ADD CONSTRAINT fk_order_cashier FOREIGN KEY (cashier_staff_id) REFERENCES staff_account (staff_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
