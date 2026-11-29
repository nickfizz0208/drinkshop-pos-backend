-- 060：飲品的液體材料照冰量扣（冰量表），加料每份從液體裡扣（每個加料自己設）
-- 僅由資料庫負責人確認後執行；需要先執行 038（溫度冰量）、059。可以重複執行（已經有的就略過）。
-- 這版後端需要 060（物料消耗、備料、冰量表、加料主檔會讀這些欄位），請先執行再部署。
--
-- liquid_setting：全店一張冰量表。setting_key 是溫度冰量（HOT、WARM、ROOM、ICE_FREE、NO_ICE、LIGHT、LESS、NORMAL、EXTRA），
--   amount＝這種冰量一杯的液體總量（毫升，見 061 每單位大小）。沒填的冰量就照配方原本的份數。
-- product_recipe.liquid：TRUE＝這項材料「隨冰量」（例如茶湯、鮮奶）。一杯有好幾項隨冰量的材料時（例如拿鐵的茶湯＋鮮奶），
--   照配方填的份數比例分液體總量；加料扣的量也照同樣比例分。
-- topping.liquid_deduct：加一份這個加料，從液體總量扣幾毫升（預設 0＝不扣）。
-- 一杯某項隨冰量材料的用量＝ max(0, 冰量表[這杯的冰量] − Σ(各加料份數 × 該加料的 liquid_deduct)) × 這項的份數 ÷ 隨冰量材料份數合計。
-- 報表沒有存快照：改了冰量表或扣量，當月已經賣出的也會照新設定重算。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS liquid_setting (
  setting_key VARCHAR(20) PRIMARY KEY,
  amount DECIMAL(11,3) NOT NULL,
  CONSTRAINT chk_liquid_setting_amount CHECK (amount >= 0)
);

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'product_recipe' AND COLUMN_NAME = 'liquid');
SET @sql = IF(@c = 0, 'ALTER TABLE product_recipe ADD COLUMN liquid BOOLEAN NOT NULL DEFAULT FALSE AFTER portions', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'topping' AND COLUMN_NAME = 'liquid_deduct');
SET @sql = IF(@c = 0, 'ALTER TABLE topping ADD COLUMN liquid_deduct DECIMAL(11,3) NOT NULL DEFAULT 0 AFTER material_qty', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c = (SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'topping' AND CONSTRAINT_NAME = 'chk_topping_liquid_deduct');
SET @sql = IF(@c = 0, 'ALTER TABLE topping ADD CONSTRAINT chk_topping_liquid_deduct CHECK (liquid_deduct >= 0)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 舊版（全店一個「每份加料扣量」，存在 liquid_setting 的 TOPPING 列）：搬到每個加料，再刪掉那一列
UPDATE topping SET liquid_deduct = (SELECT amount FROM liquid_setting WHERE setting_key = 'TOPPING')
 WHERE topping_id > 0 AND EXISTS (SELECT 1 FROM liquid_setting WHERE setting_key = 'TOPPING');
DELETE FROM liquid_setting WHERE setting_key = 'TOPPING';

-- 核對：
-- SELECT * FROM liquid_setting ORDER BY setting_key;
-- SELECT topping_id, name, liquid_deduct FROM topping ORDER BY topping_id;
-- SELECT r.product_id, p.name, r.inventory_id, r.prep_id, r.portions, r.liquid FROM product_recipe r JOIN product p ON p.product_id = r.product_id WHERE r.liquid = TRUE;
