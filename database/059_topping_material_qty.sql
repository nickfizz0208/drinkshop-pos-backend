-- 059：加料每份用多少料
-- 僅由資料庫負責人確認後執行；需要先執行 021（加料指向原料或半成品）。可以重複執行（欄位已經存在就略過）。
-- 這版後端需要 059（加料主檔、物料消耗、備料會讀 material_qty），請先執行再部署。
--
-- topping.material_qty：加一份這個加料，扣多少它的用料（原料用基本單位、半成品用份），最多小數 3 位，例如 波霸＝熟波霸 0.3 份。
--   預設 1，所以舊資料跟以前一樣（加一份扣 1 單位）。
-- 物料消耗報表、備料的「訂單用掉」都改成 份數 × material_qty。報表沒有存快照：改了用量，當月已經賣出的也會照新用量重算。

SET NAMES utf8mb4;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'topping' AND COLUMN_NAME = 'material_qty');
SET @sql = IF(@c = 0, 'ALTER TABLE topping ADD COLUMN material_qty DECIMAL(11,3) NOT NULL DEFAULT 1 AFTER prep_id', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c = (SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'topping' AND CONSTRAINT_NAME = 'chk_topping_material_qty');
SET @sql = IF(@c = 0, 'ALTER TABLE topping ADD CONSTRAINT chk_topping_material_qty CHECK (material_qty > 0)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 核對：
-- SELECT topping_id, name, inventory_id, prep_id, material_qty FROM topping ORDER BY topping_id;
