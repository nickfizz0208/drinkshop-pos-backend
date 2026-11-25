-- 053：分店縣市（總部報表的分店選單用：區域 → 縣市 → 分店）
-- 僅由資料庫負責人確認後執行；需要先執行 052。可以重複執行。
--
-- store.city：分店所在縣市，用「臺」不用「台」（例如 臺北市、高雄市）。沒填的分店在報表選單歸到「未設定縣市」。
-- 區域（北、中、南、東、離島）不存資料庫，由後端依縣市判斷（StoreRegion.java）：
--   北部：臺北市、新北市、基隆市、桃園市、新竹市、新竹縣、宜蘭縣
--   中部：苗栗縣、臺中市、彰化縣、南投縣、雲林縣
--   南部：嘉義市、嘉義縣、臺南市、高雄市、屏東縣
--   東部：花蓮縣、臺東縣
--   離島：澎湖縣、金門縣、連江縣

SET NAMES utf8mb4;

SET @has_city = (SELECT COUNT(*) FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'store' AND COLUMN_NAME = 'city');
SET @sql = IF(@has_city = 0, 'ALTER TABLE store ADD COLUMN city VARCHAR(10) NULL AFTER name', 'SELECT 1');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 前鎮店在高雄市
UPDATE store SET city = '高雄市' WHERE store_id = 1 AND city IS NULL;
