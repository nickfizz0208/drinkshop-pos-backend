-- 071：取餐號
-- 僅由資料庫負責人確認後執行；需要先執行 052（分店）。可以重複執行（欄位、索引已經存在就略過）。這版後端需要 071。
--
-- pos_order.pickup_no：顧客取餐、叫號用的號碼。每間店每個營業日從 1 開始編，建單時由後端給號（在開班鎖內取最大號 +1，不會重複）。
--   以前的訂單是空的。畫面顯示成三位數，例如 007。
-- uq_order_pickup_no：同一間店同一天的取餐號不能重複（空值不受限制）。

SET NAMES utf8mb4;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pos_order' AND COLUMN_NAME = 'pickup_no');
SET @sql := IF(@c = 0, 'ALTER TABLE pos_order ADD COLUMN pickup_no INT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c := (SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pos_order' AND INDEX_NAME = 'uq_order_pickup_no');
SET @sql := IF(@c = 0, 'ALTER TABLE pos_order ADD CONSTRAINT uq_order_pickup_no UNIQUE (store_id, business_date, pickup_no)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
