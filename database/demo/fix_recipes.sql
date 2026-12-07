-- 修正配方份數、補上缺少的配方（展示資料用，2026-12 與資料庫負責人確認過的數字）。
-- 由資料庫負責人在 MySQL Workbench 開啟整份檔案執行；可以重複執行（已經改過的不會再改、已經有配方的不會再補）。
-- 原料、半成品、商品、加料都用名稱比對，名稱對不到的那一項會略過（最後的檢查會列出來）。
--
-- 半成品「一份」＝一鍋（例如 6000 毫升），一杯大杯約用 600 毫升茶湯＝0.10 份。
-- 一、修正（只改還是舊數字的）：
--   翡翠綠茶 綠茶 1.00 → 0.10；錫蘭紅茶 錫紅 1.00 → 0.10；芝芝翡翠綠茶 綠茶 0.80 → 0.08；加料「茶凍」綠茶凍 1.000 → 0.020
-- 二、新增原料「青茶茶葉」（包、一箱 20 包、500g、250 元）、半成品「文山青茶」（6000 毫升，用青茶茶葉 0.4 包）
-- 三、補配方（只補還沒有任何配方的商品）：
--   高山金萱茶 金萱 0.10；古早味紅茶 古早味紅茶 0.10；金萱雙Q 金萱 0.10＋雙Q果 1.00；紅萱烏龍 紅萱烏龍 0.10；
--   粉粿金萱 金萱 0.10＋粉粿 0.02；梅子冰茶 古早味紅茶 0.10＋梅汁 0.02；蕎麥綠寶石 蕎麥綠寶石 0.15；文山青茶 文山青茶 0.10

SET NAMES utf8mb4;
SET @fix_safe := @@SQL_SAFE_UPDATES;
SET SQL_SAFE_UPDATES = 0;
START TRANSACTION;

-- 一、修正份數
UPDATE product_recipe pr JOIN product p ON p.product_id = pr.product_id JOIN prep_item x ON x.prep_id = pr.prep_id
SET pr.portions = 0.10 WHERE p.name = '翡翠綠茶' AND x.name = '綠茶' AND pr.portions = 1.00;
UPDATE product_recipe pr JOIN product p ON p.product_id = pr.product_id JOIN prep_item x ON x.prep_id = pr.prep_id
SET pr.portions = 0.10 WHERE p.name = '錫蘭紅茶' AND x.name = '錫紅' AND pr.portions = 1.00;
UPDATE product_recipe pr JOIN product p ON p.product_id = pr.product_id JOIN prep_item x ON x.prep_id = pr.prep_id
SET pr.portions = 0.08 WHERE p.name = '芝芝翡翠綠茶' AND x.name = '綠茶' AND pr.portions = 0.80;
UPDATE topping t JOIN prep_item x ON x.prep_id = t.prep_id
SET t.material_qty = 0.020 WHERE t.name = '茶凍' AND x.name = '綠茶凍' AND t.material_qty = 1.000;

-- 二、青茶茶葉、文山青茶
INSERT INTO inventory (name, category, base_unit, pack_unit, per_pack, unit_size, unit_size_unit, unit_cost, on_sale)
SELECT '青茶茶葉', '茶葉', '包', '箱', 20, 500, 'g', 250, TRUE FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM inventory WHERE name = '青茶茶葉');
INSERT INTO prep_item (name, unit_note, on_sale, show_in_sale, category)
SELECT '文山青茶', '6000毫升', TRUE, TRUE, (SELECT category FROM prep_item WHERE name = '金萱' LIMIT 1) FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM prep_item WHERE name = '文山青茶');
INSERT INTO prep_item_ingredient (prep_id, inventory_id, sub_prep_id, qty, link)
SELECT x.prep_id, i.inventory_id, NULL, 0.400, FALSE FROM prep_item x JOIN inventory i ON i.name = '青茶茶葉'
WHERE x.name = '文山青茶' AND NOT EXISTS (SELECT 1 FROM prep_item_ingredient g WHERE g.prep_id = x.prep_id);

-- 三、補配方：商品名稱、半成品或原料名稱、份數、順序
DROP TEMPORARY TABLE IF EXISTS fix_recipe;
CREATE TEMPORARY TABLE fix_recipe (id INT AUTO_INCREMENT PRIMARY KEY, product VARCHAR(50), prep VARCHAR(30), material VARCHAR(50),
  portions DECIMAL(8,2), sort_order INT);
INSERT INTO fix_recipe (product, prep, material, portions, sort_order) VALUES
  ('高山金萱茶', '金萱', NULL, 0.10, 1),
  ('古早味紅茶', '古早味紅茶', NULL, 0.10, 1),
  ('金萱雙Q', '金萱', NULL, 0.10, 1), ('金萱雙Q', '雙Q果', NULL, 1.00, 2),
  ('紅萱烏龍', '紅萱烏龍', NULL, 0.10, 1),
  ('粉粿金萱', '金萱', NULL, 0.10, 1), ('粉粿金萱', '粉粿', NULL, 0.02, 2),
  ('梅子冰茶', '古早味紅茶', NULL, 0.10, 1), ('梅子冰茶', NULL, '梅汁', 0.02, 2),
  ('蕎麥綠寶石', '蕎麥綠寶石', NULL, 0.15, 1),
  ('文山青茶', '文山青茶', NULL, 0.10, 1);

DROP TEMPORARY TABLE IF EXISTS fix_target;
CREATE TEMPORARY TABLE fix_target (product_id BIGINT PRIMARY KEY);
INSERT INTO fix_target SELECT p.product_id FROM product p
WHERE p.name IN (SELECT product FROM fix_recipe) AND NOT EXISTS (SELECT 1 FROM product_recipe pr WHERE pr.product_id = p.product_id);

INSERT INTO product_recipe (product_id, inventory_id, prep_id, sort_order, portions, liquid)
SELECT p.product_id, i.inventory_id, x.prep_id, f.sort_order, f.portions, FALSE
FROM fix_recipe f
JOIN product p ON p.name = f.product
JOIN fix_target t ON t.product_id = p.product_id
LEFT JOIN prep_item x ON x.name = f.prep
LEFT JOIN inventory i ON i.name = f.material
WHERE x.prep_id IS NOT NULL OR i.inventory_id IS NOT NULL
ORDER BY f.id;

COMMIT;
SET SQL_SAFE_UPDATES = @fix_safe;

-- 檢查一：這些商品現在的配方
SELECT p.name AS product, COALESCE(x.name, i.name) AS material, pr.portions
FROM product_recipe pr JOIN product p ON p.product_id = pr.product_id
LEFT JOIN prep_item x ON x.prep_id = pr.prep_id LEFT JOIN inventory i ON i.inventory_id = pr.inventory_id
WHERE p.name IN ('翡翠綠茶', '錫蘭紅茶', '芝芝翡翠綠茶', '高山金萱茶', '古早味紅茶', '金萱雙Q', '紅萱烏龍', '粉粿金萱', '梅子冰茶', '蕎麥綠寶石', '文山青茶')
ORDER BY p.product_id, pr.sort_order;
-- 檢查二：上架中、卻還沒有任何配方的飲料（應該沒有）
SELECT p.product_id, p.name FROM product p
WHERE p.kind = 'DRINK' AND p.on_sale = TRUE AND NOT EXISTS (SELECT 1 FROM product_recipe pr WHERE pr.product_id = p.product_id);
-- 檢查三：加料「茶凍」
SELECT t.name, x.name AS prep, t.material_qty FROM topping t LEFT JOIN prep_item x ON x.prep_id = t.prep_id WHERE t.name = '茶凍';

DROP TEMPORARY TABLE IF EXISTS fix_recipe;
DROP TEMPORARY TABLE IF EXISTS fix_target;
