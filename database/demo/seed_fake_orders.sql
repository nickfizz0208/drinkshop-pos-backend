-- 產生假訂單（展示用）：過去 N 天（預設 60 天，到昨天為止）每間使用中的分店，每天開班、一堆訂單、關班。
-- 由資料庫負責人在 MySQL Workbench 開啟整份檔案執行。需要先執行 071（取餐號）、072（模擬發票）、073（商品種類）。
--
-- 會產生：
--   daily_shift            每天一筆，已關班（零用金 3000、各付款方式收入、杯數、應有／實點現金都對得起來）
--   pos_order              平日每天 45～75 張、週末多約 25 張；時間集中在午餐與下午；取餐號照時間從 1 編
--   order_item(+topping)   從目前上架的飲料挑：熱銷的多、冷門的少；大杯約 85%、瓶裝約 15%（有中杯價格的飲料中杯和大杯一樣多）
--                          約三成加一份料（波霸最多）；奶茶、鮮奶分類加「首份免費」的料不收錢；熱飲不加料（避開「限冷飲」規則）
--                          購物袋約 12%、保冷袋（單）約 3%、保冷袋（雙）約 1%
--   invoice                每張單一張模擬發票（少數用手機條碼、捐贈或打統編）；整張取消的單（約 3%）發票是「已作廢」
-- 不會動到：已經有訂單的日子、還沒關班的日子（例如今天）一律跳過，真實資料不受影響。重複執行也不會重複產生。
-- 已關班但 0 筆訂單的空日結（測試完訂單被清掉留下的）會沿用那筆日結補上假訂單，並重算關班數字（零用金照原本的）。
--
-- 假資料的訂單編號都含「-DEMO-」，要清掉只清假資料請執行 demo/clear_fake_orders.sql。
--
-- 設定：
--   @demo_days       產生幾天
--   @demo_all_stores 0＝只產生有在職帳號的分店；1＝沒有帳號的分店也產生：替它建一個「停用」的假 POS 帳號（demo_pos_分店代碼，
--                    密碼無效、不能登入），只用來記在假訂單的建單人、開關班人。clear_fake_orders.sql 會一併刪掉。

SET NAMES utf8mb4;
SET @demo_days := 60;
SET @demo_all_stores := 0;

SET @demo_safe := @@SQL_SAFE_UPDATES;
SET SQL_SAFE_UPDATES = 0;

DROP PROCEDURE IF EXISTS demo_seed_orders;
DELIMITER $$
CREATE PROCEDURE demo_seed_orders(IN p_days INT, IN p_all_stores BOOLEAN)
BEGIN
  DECLARE v_done INT DEFAULT 0;
  DECLARE v_store BIGINT; DECLARE v_code VARCHAR(10); DECLARE v_store_name VARCHAR(30);
  DECLARE v_pos BIGINT; DECLARE v_cashier BIGINT;
  DECLARE v_day DATE; DECLARE v_end DATE;
  DECLARE v_orders INT; DECLARE v_i INT; DECLARE v_lines INT; DECLARE v_l INT;
  DECLARE v_order BIGINT; DECLARE v_item BIGINT;
  DECLARE v_at DATETIME(6); DECLARE v_min INT; DECLARE r DOUBLE;
  DECLARE v_source VARCHAR(20); DECLARE v_payment VARCHAR(20);
  DECLARE v_pick INT; DECLARE v_product BIGINT; DECLARE v_name VARCHAR(50); DECLARE v_cat VARCHAR(30); DECLARE v_size VARCHAR(6);
  DECLARE v_price DECIMAL(10,2); DECLARE v_hot BOOLEAN;
  DECLARE v_temp VARCHAR(10); DECLARE v_sugar VARCHAR(10); DECLARE v_qty INT;
  DECLARE v_top BIGINT; DECLARE v_top_name VARCHAR(30); DECLARE v_top_price DECIMAL(10,2); DECLARE v_top_free BOOLEAN; DECLARE v_free INT;
  DECLARE v_goods_name VARCHAR(50); DECLARE v_goods BIGINT; DECLARE v_goods_price DECIMAL(10,2);
  DECLARE v_total DECIMAL(10,2); DECLARE v_cancel BOOLEAN; DECLARE v_received DECIMAL(10,2);
  DECLARE v_menu_total INT; DECLARE v_top_total INT;
  DECLARE v_no INT; DECLARE v_inv_no CHAR(10); DECLARE v_period CHAR(5);
  DECLARE v_ban CHAR(8); DECLARE v_carrier VARCHAR(8); DECLARE v_donate VARCHAR(7);
  DECLARE v_amount INT; DECLARE v_sales INT;
  DECLARE v_cash_net DECIMAL(10,2); DECLARE v_expected DECIMAL(10,2); DECLARE v_counted DECIMAL(10,2);
  DECLARE v_reason VARCHAR(255);
  DECLARE v_petty DECIMAL(10,2); DECLARE v_reuse BOOLEAN;
  DECLARE stores CURSOR FOR SELECT store_id, code, name FROM store WHERE active = TRUE ORDER BY store_id;
  DECLARE CONTINUE HANDLER FOR NOT FOUND SET v_done = 1;

  -- 飲料：熱銷程度 × 杯型比例 當權重，cum 是累加權重（抽一個 0～總權重 的數字，找第一個 cum 比它大的）
  -- 暫存表都要有主鍵：Aiven 開了 sql_require_primary_key，沒有主鍵的表（連暫存表）都不能建
  DROP TEMPORARY TABLE IF EXISTS demo_menu;
  CREATE TEMPORARY TABLE demo_menu (id INT AUTO_INCREMENT PRIMARY KEY, product_id BIGINT, name VARCHAR(50), category VARCHAR(30),
    size VARCHAR(6), price DECIMAL(10,2), hot BOOLEAN, w INT, cum INT, KEY idx_cum (cum));
  INSERT INTO demo_menu (product_id, name, category, size, price, hot, w, cum)
    SELECT m.product_id, m.name, m.category, m.size, m.price, m.hot, m.w, SUM(m.w) OVER (ORDER BY m.product_id, m.size) AS cum FROM (
      SELECT x.product_id, x.name, x.category, x.size, x.price, x.hot,
        (CASE WHEN x.name IN ('錫蘭奶茶', '紅茶拿鐵', '翡翠綠茶', '高山金萱茶', '芝芝金萱') THEN 3
              WHEN x.name IN ('錫蘭紅茶', '古早味紅茶', '養樂多綠茶', '梅子綠茶', '金萱雙Q', '鐵觀音拿鐵', '芝芝金萱雙Q') THEN 2
              ELSE 1 END)
        * (CASE x.size WHEN 'BOTTLE' THEN 3 ELSE 17 END) AS w
      FROM (
        SELECT product_id, name, category, 'M' AS size, price_m AS price, hot_allowed AS hot FROM product WHERE on_sale = TRUE AND kind = 'DRINK' AND price_m > 0
        UNION ALL SELECT product_id, name, category, 'L', price_l, hot_allowed FROM product WHERE on_sale = TRUE AND kind = 'DRINK' AND price_l > 0
        UNION ALL SELECT product_id, name, category, 'BOTTLE', price_bottle, hot_allowed FROM product WHERE on_sale = TRUE AND kind = 'DRINK' AND price_bottle > 0
      ) x
    ) m;
  SET v_menu_total = (SELECT MAX(cum) FROM demo_menu);
  IF v_menu_total IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '沒有上架中、有價格的飲料，無法產生假訂單';
  END IF;

  -- 加料：波霸最常加
  DROP TEMPORARY TABLE IF EXISTS demo_top;
  CREATE TEMPORARY TABLE demo_top (topping_id BIGINT PRIMARY KEY, name VARCHAR(30), price DECIMAL(10,2), free BOOLEAN, w INT, cum INT, KEY idx_cum (cum));
  INSERT INTO demo_top (topping_id, name, price, free, w, cum)
    SELECT t.topping_id, t.name, t.price, t.free, t.w, SUM(t.w) OVER (ORDER BY t.topping_id) AS cum FROM (
      SELECT topping_id, name, price, free,
        CASE name WHEN '波霸' THEN 5 WHEN '椰果' THEN 3 WHEN '雙Q' THEN 2 WHEN '波波' THEN 2 WHEN '紅萱粉粿' THEN 2 WHEN '綠茶凍' THEN 2 ELSE 1 END AS w
      FROM topping WHERE on_sale = TRUE
    ) t;
  SET v_top_total = (SELECT MAX(cum) FROM demo_top);

  IF NOT EXISTS (SELECT 1 FROM invoice_counter WHERE track = 'TS') THEN
    INSERT INTO invoice_counter (track, next_no) VALUES ('TS', 1);
  END IF;

  SET v_end = CURDATE() - INTERVAL 1 DAY;
  OPEN stores;
  store_loop: LOOP
    FETCH stores INTO v_store, v_code, v_store_name;
    IF v_done = 1 THEN LEAVE store_loop; END IF;
    -- 建單、開關班的人：在職的 POS 前台帳號 → 任何在職員工 → 之前建過的假帳號 →（@demo_all_stores＝1 才）新建停用的假帳號
    SET v_pos = COALESCE(
      (SELECT staff_id FROM staff_account WHERE store_id = v_store AND level = 'POS' AND active = TRUE ORDER BY staff_id LIMIT 1),
      (SELECT staff_id FROM staff_account WHERE store_id = v_store AND active = TRUE ORDER BY staff_id LIMIT 1),
      (SELECT staff_id FROM staff_account WHERE username = CONCAT('demo_pos_', v_code) LIMIT 1));
    IF v_pos IS NULL AND p_all_stores THEN
      INSERT INTO staff_account (store_id, username, password_hash, name, level, active)
        VALUES (v_store, CONCAT('demo_pos_', v_code), '!demo-account-cannot-login', LEFT(CONCAT(v_store_name, ' 假資料 POS'), 50), 'POS', FALSE);
      SET v_pos = LAST_INSERT_ID();
    END IF;
    IF v_pos IS NULL THEN ITERATE store_loop; END IF;
    SET v_cashier = (SELECT staff_id FROM staff_account WHERE store_id = v_store AND level IN ('STAFF', 'MANAGER') AND active = TRUE ORDER BY staff_id LIMIT 1);

    SET v_day = CURDATE() - INTERVAL p_days DAY;
    day_loop: WHILE v_day <= v_end DO
      -- 那天已經有訂單、或班還開著（例如今天）→ 跳過，不碰真資料。
      -- 已關班但 0 筆訂單的空日結（測試後訂單被清掉留下的）→ 沿用那筆日結，補上假訂單並重算關班數字。
      IF EXISTS (SELECT 1 FROM pos_order WHERE store_id = v_store AND business_date = v_day)
         OR EXISTS (SELECT 1 FROM daily_shift WHERE store_id = v_store AND business_date = v_day AND status <> 'CLOSED') THEN
        SET v_day = v_day + INTERVAL 1 DAY;
        ITERATE day_loop;
      END IF;
      SET v_reuse = EXISTS (SELECT 1 FROM daily_shift WHERE store_id = v_store AND business_date = v_day);
      START TRANSACTION;
      IF v_reuse THEN
        SET v_petty = (SELECT COALESCE(petty_cash, 3000) FROM daily_shift WHERE store_id = v_store AND business_date = v_day);
      ELSE
        SET v_petty = 3000;
        INSERT INTO daily_shift (store_id, business_date, status, opened_by, opened_at, petty_cash, roles_json, cashier_staff_id, cashier_since)
          VALUES (v_store, v_day, 'OPEN', v_pos, TIMESTAMP(v_day, '09:50:00'), 3000, '[]', v_cashier, IF(v_cashier IS NULL, NULL, TIMESTAMP(v_day, '10:00:00')));
      END IF;

      SET v_orders = 45 + FLOOR(RAND() * 31) + IF(DAYOFWEEK(v_day) IN (1, 7), 25, 0);
      SET v_period = CONCAT(LPAD(YEAR(v_day) - 1911, 3, '0'), LPAD(IF(MONTH(v_day) % 2 = 0, MONTH(v_day), MONTH(v_day) + 1), 2, '0'));
      SET v_i = 1;
      WHILE v_i <= v_orders DO
        -- 時間：35% 午餐（11:30～14:00）、35% 下午（15:00～18:00）、其他平均分在 10:00～22:00
        SET r = RAND();
        SET v_min = CASE WHEN r < 0.35 THEN 90 + FLOOR(RAND() * 150) WHEN r < 0.70 THEN 300 + FLOOR(RAND() * 180) ELSE FLOOR(RAND() * 720) END;
        SET v_at = TIMESTAMP(v_day, '10:00:00') + INTERVAL v_min MINUTE + INTERVAL FLOOR(RAND() * 60) SECOND;
        SET r = RAND();
        SET v_source = CASE WHEN r < 0.80 THEN 'TAKE_OUT' WHEN r < 0.90 THEN 'DINE_IN' ELSE 'PHONE_DELIVERY' END;
        SET r = RAND();
        SET v_payment = CASE WHEN r < 0.55 THEN 'CASH' WHEN r < 0.80 THEN 'LINE_PAY' ELSE 'CREDIT_CARD' END;
        -- 先建空單（金額 0），加完品項再更新金額
        INSERT INTO pos_order (store_id, order_no, business_date, source, payment, payment_status, total, paid_amount, refunded_amount,
            received_cash, change_cash, status, created_by, created_at, updated_at, cashier_staff_id)
          VALUES (v_store, CONCAT(v_code, '-DEMO-', DATE_FORMAT(v_day, '%Y%m%d'), '-', LPAD(v_i, 4, '0')), v_day, v_source, v_payment, 'PAID', 0, 0, 0,
            IF(v_payment = 'CASH', 0, NULL), IF(v_payment = 'CASH', 0, NULL), 'PICKED_UP', v_pos, v_at, v_at,
            IF(v_source = 'TAKE_OUT', v_cashier, NULL));
        SET v_order = LAST_INSERT_ID();

        SET v_lines = 1 + (RAND() < 0.35) + (RAND() < 0.10);
        SET v_l = 1;
        WHILE v_l <= v_lines DO
          -- 先算好亂數再查（WHERE 裡直接寫 RAND() 會每一列各算一次）
          SET v_pick = FLOOR(RAND() * v_menu_total);
          SELECT product_id, name, category, size, price, hot INTO v_product, v_name, v_cat, v_size, v_price, v_hot
            FROM demo_menu WHERE cum > v_pick ORDER BY cum LIMIT 1;
          SET r = RAND();
          SET v_temp = CASE WHEN v_hot AND r < 0.10 THEN 'HOT' WHEN r < 0.35 THEN 'LESS' WHEN r < 0.58 THEN 'NORMAL' WHEN r < 0.72 THEN 'LIGHT'
                            WHEN r < 0.86 THEN 'NO_ICE' WHEN r < 0.95 THEN 'ICE_FREE' ELSE 'EXTRA' END;
          SET r = RAND();
          SET v_sugar = CASE WHEN r < 0.15 THEN 'NONE' WHEN r < 0.20 THEN 'S1' WHEN r < 0.42 THEN 'S3' WHEN r < 0.67 THEN 'S5'
                             WHEN r < 0.80 THEN 'S7' WHEN r < 0.95 THEN 'S10' ELSE 'EXTRA' END;
          SET v_qty = 1 + (RAND() < 0.20);
          SET v_top = NULL; SET v_top_price = 0; SET v_free = 0;
          -- 約三成加一份料；熱飲不加（避開「限冷飲」規則）
          IF v_top_total IS NOT NULL AND v_temp <> 'HOT' AND RAND() < 0.30 THEN
            SET v_pick = FLOOR(RAND() * v_top_total);
            SELECT topping_id, name, price, free INTO v_top, v_top_name, v_top_price, v_top_free
              FROM demo_top WHERE cum > v_pick ORDER BY cum LIMIT 1;
            -- 首份免費（046）：奶茶、鮮奶分類的飲料，加 free 的料第一份不收錢
            IF v_top_free AND v_cat IN ('奶茶', '鮮奶') THEN SET v_free = 1; END IF;
          END IF;
          INSERT INTO order_item (order_id, product_id, product_name, size, temp_ice, sugar, qty, unit_price, status, refund_amount, created_at, updated_at)
            VALUES (v_order, v_product, v_name, v_size, v_temp, v_sugar, v_qty, v_price + IF(v_free = 1, 0, v_top_price), 'PICKED_UP', 0, v_at, v_at);
          SET v_item = LAST_INSERT_ID();
          IF v_top IS NOT NULL THEN
            INSERT INTO order_item_topping (item_id, topping_id, topping_name, qty, free_qty, price_at_order)
              VALUES (v_item, v_top, v_top_name, 1, v_free, v_top_price);
          END IF;
          SET v_l = v_l + 1;
        END WHILE;
        -- 商品：購物袋約 12%、保冷袋（單）約 3%、保冷袋（雙）約 1%（找不到這個商品就不加）
        SET r = RAND();
        SET v_goods_name = CASE WHEN r < 0.12 THEN '購物袋' WHEN r < 0.15 THEN '保冷袋（單）' WHEN r < 0.16 THEN '保冷袋（雙）' ELSE NULL END;
        IF v_goods_name IS NOT NULL THEN
          SET v_goods = (SELECT product_id FROM product WHERE name = v_goods_name AND kind = 'GOODS' AND on_sale = TRUE AND price_m > 0 LIMIT 1);
          IF v_goods IS NOT NULL THEN
            SET v_goods_price = (SELECT price_m FROM product WHERE product_id = v_goods);
            INSERT INTO order_item (order_id, product_id, product_name, size, temp_ice, sugar, qty, unit_price, status, refund_amount, created_at, updated_at)
              VALUES (v_order, v_goods, v_goods_name, 'M', 'ROOM', 'NONE', 1, v_goods_price, 'PICKED_UP', 0, v_at, v_at);
          END IF;
        END IF;

        SET v_total = (SELECT SUM(qty * unit_price) FROM order_item WHERE order_id = v_order);
        SET v_cancel = RAND() < 0.03;
        IF v_cancel THEN
          UPDATE order_item SET status = 'CANCELLED', reason = '顧客取消', refund_amount = qty * unit_price WHERE order_id = v_order;
        END IF;
        SET v_received = IF(v_payment = 'CASH', CEILING(v_total / 100) * 100 + IF(RAND() < 0.2, 100, 0), NULL);
        UPDATE pos_order SET
            total = IF(v_cancel, 0, v_total), paid_amount = v_total, refunded_amount = IF(v_cancel, v_total, 0),
            received_cash = v_received,
            change_cash = IF(v_payment = 'CASH', v_received - v_total + IF(v_cancel, v_total, 0), NULL),
            status = IF(v_cancel, 'CANCELLED', 'PICKED_UP')
          WHERE order_id = v_order;

        -- 模擬發票：每張單一張；整張取消的單作廢
        SELECT next_no INTO v_no FROM invoice_counter WHERE track = 'TS' FOR UPDATE;
        UPDATE invoice_counter SET next_no = v_no + 1 WHERE track = 'TS';
        SET v_inv_no = CONCAT('TS', LPAD(v_no, 8, '0'));
        SET r = RAND();
        SET v_ban = NULL; SET v_carrier = NULL; SET v_donate = NULL;
        IF r < 0.05 THEN SET v_ban = LPAD(FLOOR(10000000 + RAND() * 89999999), 8, '0');
        ELSEIF r < 0.20 THEN SET v_carrier = CONCAT('/', SUBSTRING(UPPER(MD5(RAND())), 1, 7));
        ELSEIF r < 0.23 THEN SET v_donate = '919';
        END IF;
        SET v_amount = ROUND(v_total);
        SET v_sales = ROUND(v_amount / 1.05);
        INSERT INTO invoice (store_id, order_id, invoice_no, period, random_code, issued_at, amount, sales_amount, tax_amount, seller_ban,
            buyer_ban, carrier, donate_code, printed, items_json, status, issued_by, voided_at, void_reason, voided_by)
          SELECT v_store, v_order, v_inv_no, v_period, LPAD(FLOOR(RAND() * 10000), 4, '0'), v_at + INTERVAL 5 SECOND,
            v_amount, v_sales, v_amount - v_sales, '00000000', v_ban, v_carrier, v_donate, (v_carrier IS NULL AND v_donate IS NULL),
            JSON_ARRAYAGG(IF(p.kind = 'GOODS',
              JSON_OBJECT('name', i.product_name, 'qty', i.qty, 'unit_price', CAST(i.unit_price AS SIGNED)),
              JSON_OBJECT('name', i.product_name, 'size', i.size, 'qty', i.qty, 'unit_price', CAST(i.unit_price AS SIGNED)))),
            IF(v_cancel, 'VOID', 'ISSUED'), v_pos,
            IF(v_cancel, v_at + INTERVAL 3 MINUTE, NULL), IF(v_cancel, '顧客取消', NULL), IF(v_cancel, v_pos, NULL)
          FROM order_item i JOIN product p ON p.product_id = i.product_id WHERE i.order_id = v_order;

        SET v_i = v_i + 1;
      END WHILE;

      -- 取餐號照下單時間從 1 開始編
      DROP TEMPORARY TABLE IF EXISTS demo_rank;
      CREATE TEMPORARY TABLE demo_rank (order_id BIGINT PRIMARY KEY, rn INT);
      INSERT INTO demo_rank (order_id, rn)
        SELECT order_id, ROW_NUMBER() OVER (ORDER BY created_at, order_id) FROM pos_order WHERE store_id = v_store AND business_date = v_day;
      UPDATE pos_order o JOIN demo_rank r2 ON r2.order_id = o.order_id SET o.pickup_no = r2.rn;

      -- 關班：各付款方式淨收入、杯數（只算飲料、不含取消）、應有現金＝零用金＋現金淨收入；偶爾少幾塊並寫原因
      SET v_cash_net = COALESCE((SELECT SUM(paid_amount - refunded_amount) FROM pos_order
          WHERE store_id = v_store AND business_date = v_day AND payment = 'CASH'), 0);
      SET v_expected = v_petty + v_cash_net;
      IF RAND() < 0.1 THEN
        SET v_counted = v_expected - (1 + FLOOR(RAND() * 20)); SET v_reason = '找零誤差';
      ELSE
        SET v_counted = v_expected; SET v_reason = NULL;
      END IF;
      UPDATE daily_shift SET status = 'CLOSED',
          revenue_by_payment = COALESCE((SELECT JSON_OBJECTAGG(t.payment, t.net) FROM (
              SELECT payment, SUM(paid_amount - refunded_amount) AS net FROM pos_order
              WHERE store_id = v_store AND business_date = v_day AND payment IS NOT NULL GROUP BY payment) t), JSON_OBJECT()),
          cups = (SELECT COALESCE(SUM(i.qty), 0) FROM order_item i JOIN pos_order o ON o.order_id = i.order_id JOIN product p ON p.product_id = i.product_id
              WHERE o.store_id = v_store AND o.business_date = v_day AND i.status NOT IN ('CANCELLED', 'WASTED') AND p.kind = 'DRINK'),
          expected_cash = v_expected, counted_cash = v_counted, diff_reason = v_reason,
          closed_by = v_pos, closed_at = TIMESTAMP(v_day, '22:10:00')
        WHERE store_id = v_store AND business_date = v_day;
      COMMIT;
      SET v_day = v_day + INTERVAL 1 DAY;
    END WHILE;
  END LOOP;
  CLOSE stores;
  DROP TEMPORARY TABLE IF EXISTS demo_menu;
  DROP TEMPORARY TABLE IF EXISTS demo_top;
  DROP TEMPORARY TABLE IF EXISTS demo_rank;
END$$
DELIMITER ;

CALL demo_seed_orders(@demo_days, @demo_all_stores);
DROP PROCEDURE IF EXISTS demo_seed_orders;

SET SQL_SAFE_UPDATES = @demo_safe;

-- 核對：每間店產生了幾天、幾張單、營收
SELECT s.code, s.name, COUNT(DISTINCT o.business_date) AS days, COUNT(*) AS orders, SUM(o.total) AS revenue
FROM pos_order o JOIN store s ON s.store_id = o.store_id
WHERE o.order_no LIKE '%-DEMO-%'
GROUP BY s.code, s.name ORDER BY s.code;
