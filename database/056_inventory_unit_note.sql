-- 056：原料、半成品加「單位備註」
-- 僅由資料庫負責人確認後執行；需要先執行 045。可以重複執行（欄位已經存在就略過）。
-- 這版後端需要 056（原料管理會讀寫 unit_note），請先執行再部署。
--
-- inventory.unit_note：說明基本單位實際是多少，例如基本單位是「包」，備註「一包 1 公斤」。
-- prep_item.unit_note：說明一份半成品是多少，例如「一份約 500ml」。
-- 只是給人看的文字，不參與換算。NULL＝沒有備註。最多 50 字。

SET NAMES utf8mb4;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'inventory' AND COLUMN_NAME = 'unit_note');
SET @sql = IF(@c = 0, 'ALTER TABLE inventory ADD COLUMN unit_note VARCHAR(50) NULL AFTER base_unit', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'prep_item' AND COLUMN_NAME = 'unit_note');
SET @sql = IF(@c = 0, 'ALTER TABLE prep_item ADD COLUMN unit_note VARCHAR(50) NULL AFTER category', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 核對：
-- SELECT inventory_id, name, base_unit, unit_note FROM inventory ORDER BY inventory_id;
-- SELECT prep_id, name, unit_note FROM prep_item ORDER BY prep_id;
