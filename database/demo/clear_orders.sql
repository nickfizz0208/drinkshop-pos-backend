-- 清除所有訂單（重做假資料、或要刪除飲品前使用）
-- ⚠ 刪了救不回來。執行前請先備份，並確認所有人的後端都已停止（避免一邊刪一邊有人點餐）。
-- 由資料庫負責人在 MySQL Workbench 開啟整份檔案執行。
--
-- 會刪除（所有分店、所有日期）：
--   invoice             模擬電子發票（072）；先刪，因為它指向訂單
--   order_item_option   每杯選的客製選項
--   order_item_topping  每杯的加料
--   order_item          訂單品項（每一杯）
--   pos_order           訂單
-- 不會刪除：日結、打卡、原料報廢、會員、備料、盤點、排班，以及菜單、配方、原料、半成品、分店、帳號。
--
-- 刪完之後：
--   - 飲品、加料、客製選項就不再被訂單用到，可以修改或刪除。
--   - 已收班的日結（daily_shift）還留著當時的營收和杯數，跟訂單對不起來；重做假資料時日結也會一起重建。
--   - 報廢飲品的照片檔（後端 uploads/wastage 資料夾）不會跟著刪，需要的話手動清。
--
-- 中途出錯：Workbench 會停在出錯的那一句，這時請執行 ROLLBACK; 什麼都不會被刪。

SET NAMES utf8mb4;
-- MySQL Workbench 預設開 safe update mode（不帶主鍵條件的 DELETE 會被擋），先關掉、最後改回原本的設定
SET @clear_orders_safe = @@SQL_SAFE_UPDATES;
SET SQL_SAFE_UPDATES = 0;

-- 刪除前：各分店有幾筆訂單
SELECT s.store_id, s.code, s.name, COUNT(o.order_id) AS orders_before
FROM store s LEFT JOIN pos_order o ON o.store_id = s.store_id
GROUP BY s.store_id, s.code, s.name
ORDER BY s.store_id;

START TRANSACTION;

-- 072 之前的資料庫沒有 invoice 表：這段就略過
SET @has_invoice := (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'invoice');
SET @sql := IF(@has_invoice > 0, 'UPDATE invoice SET replaced_by = NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql := IF(@has_invoice > 0, 'DELETE FROM invoice', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

DELETE FROM order_item_option;
DELETE FROM order_item_topping;
DELETE FROM order_item;
DELETE FROM pos_order;

-- 刪除後：應該全部是 0
SELECT (SELECT COUNT(*) FROM pos_order)          AS pos_order,
       (SELECT COUNT(*) FROM order_item)         AS order_item,
       (SELECT COUNT(*) FROM order_item_topping) AS order_item_topping,
       (SELECT COUNT(*) FROM order_item_option)  AS order_item_option;

COMMIT;

SET SQL_SAFE_UPDATES = @clear_orders_safe;
