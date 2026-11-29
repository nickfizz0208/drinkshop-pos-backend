-- 057：總部原料、半成品只分「使用中」「封存」
-- 僅由資料庫負責人確認後執行；需要先執行 045。可以重複執行。
--
-- 停售是各店在停售管理頁自己決定的（store_inventory／store_prep），總部只決定封不封存：
--   使用中：on_sale = TRUE,  show_in_sale = TRUE
--   封存：  on_sale = FALSE, show_in_sale = FALSE（每間店都不能用、連動停售，也不出現在停售管理頁）
-- 新版後端存檔時兩個欄位一定存一樣的值；這支把舊資料整理成這兩種，原則是「不讓任何東西重新開賣」：
--   1. on_sale = FALSE（以前的「總部下架」）→ 改成封存（show_in_sale 也改 FALSE），照樣不能用。
--   2. show_in_sale = FALSE 但 on_sale = TRUE（以前「還在用、只是不顯示在停售頁」，例如紙杯、吸管）→ 也改成封存，
--      ⚠ 這一類執行後會變成不能用，用到它（且材料有連動）的半成品、飲品、加料也會停售，點餐點不到。
--      還要繼續用的，執行前先改回 show_in_sale = TRUE（或在總部頁面選「使用中」）。

SET NAMES utf8mb4;

-- 執行前查看：
-- SELECT 'inventory' AS 表, inventory_id AS id, name, on_sale, show_in_sale FROM inventory WHERE on_sale <> show_in_sale
-- UNION ALL SELECT 'prep_item', prep_id, name, on_sale, show_in_sale FROM prep_item WHERE on_sale <> show_in_sale;
-- 第 2 類（會從能用變成不能用的）：
-- SELECT 'inventory' AS 表, inventory_id AS id, name FROM inventory WHERE show_in_sale = FALSE AND on_sale = TRUE
-- UNION ALL SELECT 'prep_item', prep_id, name FROM prep_item WHERE show_in_sale = FALSE AND on_sale = TRUE;

UPDATE inventory SET on_sale = FALSE, show_in_sale = FALSE WHERE (on_sale = FALSE OR show_in_sale = FALSE) AND inventory_id > 0;
UPDATE prep_item SET on_sale = FALSE, show_in_sale = FALSE WHERE (on_sale = FALSE OR show_in_sale = FALSE) AND prep_id > 0;

-- 核對（兩個都應該是 0）：
-- SELECT (SELECT COUNT(*) FROM inventory WHERE on_sale <> show_in_sale) AS 原料,
--        (SELECT COUNT(*) FROM prep_item WHERE on_sale <> show_in_sale) AS 半成品;
