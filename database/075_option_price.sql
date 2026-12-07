-- 075：客製選項可以帶價格差（環保杯 −5、回購瓶 −10 這類）
-- 僅由資料庫負責人確認後執行；需要先執行 041（客製選項）。可以重複執行（欄位已經存在、選項已經存在就略過）。這版後端需要 075。
--
-- custom_option：
--   price_delta：每份加減多少錢（整數元，負數＝折扣）。每杯售價＝飲品＋加料＋客製，最低算到 0 元。
--   sizes：只有這些容量能選（逗號分隔，例如 'M,L'、'BOTTLE'）；NULL＝每種容量都能選。
--   option_group：同一組一杯只能選一個（例如環保杯、回購瓶都是「自備容器」）；NULL＝不分組。
-- order_item_option.price_at_order：下單當時每份的價格差（之後改價不影響舊訂單）。
-- 預設加兩個選項：環保杯 −5（中杯、大杯）、回購瓶 −10（瓶裝），都在「自備容器」組。

SET NAMES utf8mb4;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'custom_option' AND COLUMN_NAME = 'price_delta');
SET @sql := IF(@c = 0, 'ALTER TABLE custom_option ADD COLUMN price_delta DECIMAL(10,2) NOT NULL DEFAULT 0, ADD COLUMN sizes VARCHAR(30) NULL, ADD COLUMN option_group VARCHAR(20) NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_item_option' AND COLUMN_NAME = 'price_at_order');
SET @sql := IF(@c = 0, 'ALTER TABLE order_item_option ADD COLUMN price_at_order DECIMAL(10,2) NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

INSERT INTO custom_option (name, max_qty, sort_order, active, price_delta, sizes, option_group)
SELECT v.name, 1, v.ord, TRUE, v.delta, v.sizes, '自備容器'
FROM (
            SELECT '環保杯' AS name, 90 AS ord, -5.00 AS delta, 'M,L' AS sizes
  UNION ALL SELECT '回購瓶', 91, -10.00, 'BOTTLE'
) v
WHERE NOT EXISTS (SELECT 1 FROM custom_option c WHERE c.name = v.name);
