-- 073：商品種類（飲料／非飲料商品）
-- 僅由資料庫負責人確認後執行；需要先執行 034（「其他」分類的購物袋、保冷袋）。可以重複執行（欄位已經存在就略過）。這版後端需要 073。
--
-- product.kind：DRINK＝飲料（預設）、GOODS＝非飲料商品（購物袋、保冷袋…）。
--   商品照樣是點餐品項：會算進總額、列在發票與明細、取消會退、可以售完、總部可以改價；
--   但不打開飲品客製（杯型、溫度、甜度、冰量）、不印杯貼、不出現在製作區、不算「杯數」、不進熱銷飲品排行。
--   購物袋依限塑規定不得免費提供：總部改價時，商品的售價至少 1 元。
-- 這次把「其他」分類的商品（034 的購物袋、保冷袋）設成 GOODS；之後新增商品時把 kind 設成 GOODS 即可。

SET NAMES utf8mb4;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'product' AND COLUMN_NAME = 'kind');
SET @sql := IF(@c = 0, 'ALTER TABLE product ADD COLUMN kind VARCHAR(8) NOT NULL DEFAULT ''DRINK'', ADD CONSTRAINT chk_product_kind CHECK (kind IN (''DRINK'', ''GOODS''))', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- MySQL Workbench 預設開 safe update mode（不帶主鍵條件的 UPDATE 會被擋），先關掉、改完再改回原本的設定
SET @kind_safe = @@SQL_SAFE_UPDATES;
SET SQL_SAFE_UPDATES = 0;
UPDATE product SET kind = 'GOODS' WHERE category = '其他' AND kind <> 'GOODS';
SET SQL_SAFE_UPDATES = @kind_safe;

-- 核對：
-- SELECT product_id, name, category, kind, price_m FROM product WHERE kind = 'GOODS';
