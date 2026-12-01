-- 063：各店「停售」改叫「售完」，並分成「今日售完」和「永久售完」
-- 僅由資料庫負責人確認後執行；需要先執行 052（store_* 各店資料表）。可以重複執行（欄位已經存在就略過）。
-- 這版後端需要 063，請先執行再部署。
--
-- sold_out_until：on_sale = FALSE（售完）時才有意義。
--   NULL      ＝永久售完，要店家自己按恢復。
--   某一天    ＝只售完到那一天（今日售完）；過了那一天自動算恢復販售，不用排程，也不用改資料。
-- 舊的飲品「售完」（store_product.sold_out，048）併進來：改成 on_sale = FALSE、永久售完；sold_out 欄位以後不用。

SET NAMES utf8mb4;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'store_inventory' AND COLUMN_NAME = 'sold_out_until');
SET @sql = IF(@c = 0, 'ALTER TABLE store_inventory ADD COLUMN sold_out_until DATE NULL AFTER on_sale', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'store_prep' AND COLUMN_NAME = 'sold_out_until');
SET @sql = IF(@c = 0, 'ALTER TABLE store_prep ADD COLUMN sold_out_until DATE NULL AFTER on_sale', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'store_product' AND COLUMN_NAME = 'sold_out_until');
SET @sql = IF(@c = 0, 'ALTER TABLE store_product ADD COLUMN sold_out_until DATE NULL AFTER on_sale', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'store_topping' AND COLUMN_NAME = 'sold_out_until');
SET @sql = IF(@c = 0, 'ALTER TABLE store_topping ADD COLUMN sold_out_until DATE NULL AFTER on_sale', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 舊的飲品售完 → 永久售完
UPDATE store_product SET on_sale = FALSE, sold_out_until = NULL, sold_out = FALSE
WHERE store_id > 0 AND sold_out = TRUE;
