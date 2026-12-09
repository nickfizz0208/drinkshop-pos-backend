-- 只清掉 seed_fake_orders.sql 產生的假訂單（訂單編號含「-DEMO-」），真的訂單不動。
-- 由資料庫負責人在 MySQL Workbench 開啟整份檔案執行。中途出錯請執行 ROLLBACK;，什麼都不會被刪。
--
-- 會刪除：假訂單那幾天的進貨、取料、盤點、帳面異動、備料（seed_fake_stock.sql 產生的，帳面改回剩下的最後一筆異動），
--         假訂單的發票、加料、客製選項、品項、訂單，「只有假訂單」的那幾天的開班紀錄，
--         （那天有排班或報廢紀錄的日結會保留，只把關班數字歸零），
--         以及 seed_fake_orders.sql 建的停用假帳號（demo_pos_分店代碼，已經沒有被任何資料用到的才刪）。
-- 不會刪除：真的訂單、有真訂單的那天的開班紀錄；發票號碼不會倒回去（之後的發票照樣往後編）。

SET NAMES utf8mb4;
SET @clear_demo_safe := @@SQL_SAFE_UPDATES;
SET SQL_SAFE_UPDATES = 0;

-- 刪除前：各分店的假訂單數
SELECT s.code, s.name, COUNT(o.order_id) AS demo_orders
FROM store s LEFT JOIN pos_order o ON o.store_id = s.store_id AND o.order_no LIKE '%-DEMO-%'
GROUP BY s.code, s.name ORDER BY s.code;

START TRANSACTION;

DROP TEMPORARY TABLE IF EXISTS demo_orders;
CREATE TEMPORARY TABLE demo_orders (order_id BIGINT PRIMARY KEY, store_id BIGINT, business_date DATE);
INSERT INTO demo_orders SELECT order_id, store_id, business_date FROM pos_order WHERE order_no LIKE '%-DEMO-%';

DROP TEMPORARY TABLE IF EXISTS demo_days;
CREATE TEMPORARY TABLE demo_days (store_id BIGINT, business_date DATE, PRIMARY KEY (store_id, business_date));
INSERT INTO demo_days SELECT DISTINCT store_id, business_date FROM demo_orders;

-- 假訂單那幾天的進貨、取料、盤點、帳面異動、備料（seed_fake_stock.sql 產生的）
-- 076：先刪出貨單（參照申請單）
DELETE sl FROM purchase_shipment_line sl JOIN purchase_shipment s ON s.shipment_id = sl.shipment_id
  JOIN purchase_request r ON r.request_id = s.request_id
  JOIN demo_days dd ON dd.store_id = r.store_id AND dd.business_date = DATE(r.requested_at);
DELETE s FROM purchase_shipment s JOIN purchase_request r ON r.request_id = s.request_id
  JOIN demo_days dd ON dd.store_id = r.store_id AND dd.business_date = DATE(r.requested_at);
DELETE l FROM purchase_request_line l JOIN purchase_request r ON r.request_id = l.request_id
  JOIN demo_days dd ON dd.store_id = r.store_id AND dd.business_date = DATE(r.requested_at);
DELETE r FROM purchase_request r JOIN demo_days dd ON dd.store_id = r.store_id AND dd.business_date = DATE(r.requested_at);
DELETE w FROM material_withdrawal w JOIN demo_days dd ON dd.store_id = w.store_id AND dd.business_date = w.business_date;
DELETE l FROM inventory_count_line l JOIN inventory_count c ON c.count_id = l.count_id
  JOIN demo_days dd ON dd.store_id = c.store_id AND dd.business_date = DATE(c.counted_at);
DELETE c FROM inventory_count c JOIN demo_days dd ON dd.store_id = c.store_id AND dd.business_date = DATE(c.counted_at);
DELETE m FROM inventory_movement m JOIN demo_days dd ON dd.store_id = m.store_id AND dd.business_date = DATE(m.created_at);
DELETE b FROM prep_batch b JOIN demo_days dd ON dd.store_id = b.store_id AND dd.business_date = b.business_date;
DELETE w FROM prep_waste w JOIN demo_days dd ON dd.store_id = w.store_id AND dd.business_date = w.business_date;
-- 帳面改回剩下的最後一筆異動（沒有就是 0）；最近一次盤點改回剩下的最後一次（沒有就清空）
DROP TEMPORARY TABLE IF EXISTS demo_stores;
CREATE TEMPORARY TABLE demo_stores (store_id BIGINT PRIMARY KEY);
INSERT INTO demo_stores SELECT DISTINCT store_id FROM demo_days;
UPDATE store_inventory si JOIN demo_stores ds ON ds.store_id = si.store_id
SET si.book_qty = COALESCE((SELECT m.book_after FROM inventory_movement m WHERE m.store_id = si.store_id AND m.inventory_id = si.inventory_id
                            ORDER BY m.created_at DESC, m.movement_id DESC LIMIT 1), 0);
UPDATE store_inventory si JOIN demo_stores ds ON ds.store_id = si.store_id
LEFT JOIN (SELECT c.store_id, l.inventory_id, l.counted_qty, c.counted_by, c.counted_at,
                  ROW_NUMBER() OVER (PARTITION BY c.store_id, l.inventory_id ORDER BY c.counted_at DESC, c.count_id DESC) AS rn
           FROM inventory_count c JOIN inventory_count_line l ON l.count_id = c.count_id) x
  ON x.store_id = si.store_id AND x.inventory_id = si.inventory_id AND x.rn = 1
SET si.reported_qty = x.counted_qty, si.reported_by = x.counted_by, si.reported_at = x.counted_at;
DROP TEMPORARY TABLE IF EXISTS demo_stores;

UPDATE invoice v JOIN demo_orders d ON d.order_id = v.order_id SET v.replaced_by = NULL;
DELETE v FROM invoice v JOIN demo_orders d ON d.order_id = v.order_id;
DELETE t FROM order_item_topping t JOIN order_item i ON i.item_id = t.item_id JOIN demo_orders d ON d.order_id = i.order_id;
DELETE x FROM order_item_option x JOIN order_item i ON i.item_id = x.item_id JOIN demo_orders d ON d.order_id = i.order_id;
DELETE i FROM order_item i JOIN demo_orders d ON d.order_id = i.order_id;
DELETE o FROM pos_order o JOIN demo_orders d ON d.order_id = o.order_id;

-- 那天已經沒有任何訂單（只有假訂單）：
--   有排班或報廢紀錄的日結保留（原本就存在的空日結），只把關班數字歸零；其他的開班紀錄刪掉。
UPDATE daily_shift ds JOIN demo_days dd ON dd.store_id = ds.store_id AND dd.business_date = ds.business_date
SET ds.revenue_by_payment = JSON_OBJECT(), ds.cups = 0, ds.expected_cash = ds.petty_cash, ds.counted_cash = ds.petty_cash, ds.diff_reason = NULL
WHERE NOT EXISTS (SELECT 1 FROM pos_order o WHERE o.store_id = ds.store_id AND o.business_date = ds.business_date)
  AND (EXISTS (SELECT 1 FROM shift_staff ss WHERE ss.store_id = ds.store_id AND ss.business_date = ds.business_date)
    OR EXISTS (SELECT 1 FROM raw_material_wastage w WHERE w.store_id = ds.store_id AND w.business_date = ds.business_date));
DELETE ds FROM daily_shift ds JOIN demo_days dd ON dd.store_id = ds.store_id AND dd.business_date = ds.business_date
WHERE NOT EXISTS (SELECT 1 FROM pos_order o WHERE o.store_id = ds.store_id AND o.business_date = ds.business_date)
  AND NOT EXISTS (SELECT 1 FROM shift_staff ss WHERE ss.store_id = ds.store_id AND ss.business_date = ds.business_date)
  AND NOT EXISTS (SELECT 1 FROM raw_material_wastage w WHERE w.store_id = ds.store_id AND w.business_date = ds.business_date);

-- 刪除後：應該是 0
SELECT COUNT(*) AS demo_orders_left FROM pos_order WHERE order_no LIKE '%-DEMO-%';

COMMIT;

-- 停用的假帳號：已經沒有訂單、開關班、發票用到它才刪
DELETE a FROM staff_account a
WHERE a.username LIKE 'demo\_pos\_%' AND a.active = FALSE AND a.password_hash = '!demo-account-cannot-login'
  AND NOT EXISTS (SELECT 1 FROM pos_order o WHERE o.created_by = a.staff_id OR o.cashier_staff_id = a.staff_id)
  AND NOT EXISTS (SELECT 1 FROM daily_shift d WHERE d.opened_by = a.staff_id OR d.closed_by = a.staff_id OR d.cashier_staff_id = a.staff_id)
  AND NOT EXISTS (SELECT 1 FROM invoice v WHERE v.issued_by = a.staff_id OR v.voided_by = a.staff_id);

DROP TEMPORARY TABLE IF EXISTS demo_orders;
DROP TEMPORARY TABLE IF EXISTS demo_days;
SET SQL_SAFE_UPDATES = @clear_demo_safe;
