-- 061：原料、半成品的「每單位大小」（數字＋公克或毫升），取代只給人看的單位備註
-- 僅由資料庫負責人確認後執行；需要先執行 056（unit_note）。可以重複執行（欄位已經存在就略過；已經有大小的不會被覆蓋）。
-- 這版後端需要 061，請先執行再部署。
--
-- unit_size：一個基本單位（半成品是一份）有多大，例如鮮奶 1 瓶＝1857；最多小數 3 位。NULL＝沒填。
-- unit_size_unit：'g'（公克）或 'ml'（毫升）；跟 unit_size 一起填或一起留空。
-- 冰量表、加料「每份扣液體」用毫升；飲品配方勾「隨冰量」的材料，系統用 unit_size 把毫升換回這項材料的單位（公克當毫升算）。
-- 舊的 unit_note（例如「1公斤」「一份約 300 克」「500ml」）會盡量自動轉過來；轉不了的保留在 unit_note，畫面上會提示重填。

SET NAMES utf8mb4;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'inventory' AND COLUMN_NAME = 'unit_size');
SET @sql = IF(@c = 0, 'ALTER TABLE inventory ADD COLUMN unit_size DECIMAL(12,3) NULL AFTER unit_note, ADD COLUMN unit_size_unit VARCHAR(2) NULL AFTER unit_size', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'prep_item' AND COLUMN_NAME = 'unit_size');
SET @sql = IF(@c = 0, 'ALTER TABLE prep_item ADD COLUMN unit_size DECIMAL(12,3) NULL AFTER unit_note, ADD COLUMN unit_size_unit VARCHAR(2) NULL AFTER unit_size', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 把舊備註轉成大小：取第一個數字；公斤／kg ×1000 公克、毫升／ml／cc、公升／L ×1000 毫升、克／g。
-- 先算到暫存欄位再寫回，只處理還沒有大小、而且備註裡有數字的。
UPDATE inventory SET
  unit_size = CAST(REGEXP_SUBSTR(unit_note, '[0-9]+(\\.[0-9]+)?') AS DECIMAL(12,3)) * CASE
      WHEN unit_note LIKE '%公斤%' OR LOWER(unit_note) LIKE '%kg%' OR LOWER(unit_note) LIKE '%公升%' THEN 1000
      WHEN LOWER(unit_note) REGEXP '[0-9 ]l([^a-z]|$)' THEN 1000
      ELSE 1 END,
  unit_size_unit = CASE
      WHEN unit_note LIKE '%公斤%' OR LOWER(unit_note) LIKE '%kg%' THEN 'g'
      WHEN unit_note LIKE '%毫升%' OR LOWER(unit_note) LIKE '%ml%' OR LOWER(unit_note) LIKE '%cc%' OR unit_note LIKE '%公升%'
           OR LOWER(unit_note) REGEXP '[0-9 ]l([^a-z]|$)' THEN 'ml'
      WHEN unit_note LIKE '%克%' OR LOWER(unit_note) REGEXP '[0-9 ]g([^a-z]|$)' THEN 'g'
      END
WHERE inventory_id > 0 AND unit_size IS NULL AND unit_note REGEXP '[0-9]'
  AND (unit_note LIKE '%公斤%' OR unit_note LIKE '%克%' OR unit_note LIKE '%毫升%' OR unit_note LIKE '%公升%'
       OR LOWER(unit_note) REGEXP 'kg|ml|cc|[0-9 ][gl]([^a-z]|$)');

UPDATE prep_item SET
  unit_size = CAST(REGEXP_SUBSTR(unit_note, '[0-9]+(\\.[0-9]+)?') AS DECIMAL(12,3)) * CASE
      WHEN unit_note LIKE '%公斤%' OR LOWER(unit_note) LIKE '%kg%' OR LOWER(unit_note) LIKE '%公升%' THEN 1000
      WHEN LOWER(unit_note) REGEXP '[0-9 ]l([^a-z]|$)' THEN 1000
      ELSE 1 END,
  unit_size_unit = CASE
      WHEN unit_note LIKE '%公斤%' OR LOWER(unit_note) LIKE '%kg%' THEN 'g'
      WHEN unit_note LIKE '%毫升%' OR LOWER(unit_note) LIKE '%ml%' OR LOWER(unit_note) LIKE '%cc%' OR unit_note LIKE '%公升%'
           OR LOWER(unit_note) REGEXP '[0-9 ]l([^a-z]|$)' THEN 'ml'
      WHEN unit_note LIKE '%克%' OR LOWER(unit_note) REGEXP '[0-9 ]g([^a-z]|$)' THEN 'g'
      END
WHERE prep_id > 0 AND unit_size IS NULL AND unit_note REGEXP '[0-9]'
  AND (unit_note LIKE '%公斤%' OR unit_note LIKE '%克%' OR unit_note LIKE '%毫升%' OR unit_note LIKE '%公升%'
       OR LOWER(unit_note) REGEXP 'kg|ml|cc|[0-9 ][gl]([^a-z]|$)');

-- 核對：轉好的、還要人工重填的（有備註但沒有大小）
-- SELECT 'inventory' AS 表, inventory_id AS id, name, base_unit, unit_note, unit_size, unit_size_unit FROM inventory WHERE unit_note IS NOT NULL
-- UNION ALL SELECT 'prep_item', prep_id, name, '份', unit_note, unit_size, unit_size_unit FROM prep_item WHERE unit_note IS NOT NULL;
