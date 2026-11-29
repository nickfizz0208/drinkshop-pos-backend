-- 058：半成品材料用量可以到小數 3 位
-- 僅由資料庫負責人確認後執行；需要先執行 043。可以重複執行（已經是 3 位就略過）。
-- 這版後端允許用量到小數 3 位（最少 0.001），請先執行再部署；沒執行的話第 3 位小數會被資料庫四捨五入掉。
--
-- prep_item_ingredient.qty：DECIMAL(10,2) → DECIMAL(11,3)（整數位數一樣是 8 位，舊資料不變）。
-- 備料扣帳面時，算出來的數量仍然四捨五入到小數 2 位（帳面 book_qty 是 2 位）。

SET NAMES utf8mb4;

SET @scale = (SELECT NUMERIC_SCALE FROM information_schema.COLUMNS
              WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'prep_item_ingredient' AND COLUMN_NAME = 'qty');
SET @sql = IF(@scale < 3, 'ALTER TABLE prep_item_ingredient MODIFY COLUMN qty DECIMAL(11,3) NOT NULL DEFAULT 1', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 核對：應該是 decimal(11,3)
-- SELECT COLUMN_TYPE FROM information_schema.COLUMNS
-- WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'prep_item_ingredient' AND COLUMN_NAME = 'qty';
