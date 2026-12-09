-- 產生進貨、取料、盤點、備料的假資料（展示用），數量全部從假訂單推算。
-- 由資料庫負責人在 MySQL Workbench 開啟整份檔案執行。
-- 執行順序：先跑 seed_fake_orders.sql（假訂單）、fix_recipes.sql（修正配方），再跑這份。
--
-- ⚠️ 會先清掉「有假訂單、有店長和 POS 後台帳號的分店」所有的：進貨申請、取料登記、盤點、帳面異動、備料、倒掉的備料，帳面庫存歸零後重新產生。
--    （2026-12 和資料庫負責人確認過舊資料可以清。原料報廢紀錄不動；沒有假訂單的分店不動。）
--    重複執行＝整份重新產生一次，不會重複累加。
--
-- 怎麼推算：
--   備料（prep_batch）   每天照訂單用掉的半成品份數（配方＋加料，算法和物料消耗報表相同），多備約 8%，
--                        用量大的一次備 1 份、小的 0.5 份；做得多的分早上、下午兩次。
--                        半成品用到別的半成品（綠茶凍用綠茶、雙Q果用波霸、粉粿用紅萱烏龍）也算進去。
--   倒掉（prep_waste）   打烊時剩下的（備的 − 用掉的）。
--   取料（material_withdrawal）原料每天的用量＝配方和加料直接用的原料＋備料用的原料＋紙杯（大杯用大杯紙杯、中杯用中杯紙杯，
--                        瓶裝不用；一條幾個杯子看下面的設定）。檯面上的開封量用完才去倉庫拿，一次拿整包／整罐。
--   進貨（purchase_request）每週一、四早上店長申請，補到約 6 天用量，整箱進（沒有箱的照基本單位）；
--                        總部當天下午核准、隔天早上出貨，店長隔天下午收貨。最後一天的申請留在「待總部處理」。
--   盤點（inventory_count）第一天開店前「期初盤點」（約 7 天用量），之後每個月最後一天打烊後盤一次（少數有 1 的誤差）。
--   帳面（store_inventory.book_qty、inventory_movement）照時間順序：取料扣、收貨加、盤點校正，和系統操作時寫的一樣。
--   安全庫存（store_inventory.safety_stock）照用量重設成約 2 天用量（至少 1）。
--
-- 帳號：店長申請進貨、收貨、盤點；總部帳號（第一個在職的 HQ）核准、出貨；取料和備料的人是店裡第一個在職店員（沒有就是店長），
--       登記帳號一律是門市 POS 後台（取料只能在 POS 後台登記）。
--       沒有在職店長、或沒有在職 POS 後台帳號的分店整間略過（例如目前的西螺店），那間店的舊資料也不會清。

SET NAMES utf8mb4;
SET @stock_cups_per_roll := 50;   -- 一「條」紙杯有幾個杯子

SET @stock_safe := @@SQL_SAFE_UPDATES;
SET SQL_SAFE_UPDATES = 0;

-- 盤點明細＋帳面校正（demo_book.counted 是實點數），和店長送出盤點時系統寫的一樣
DROP PROCEDURE IF EXISTS demo_stock_count;
DELIMITER $$
CREATE PROCEDURE demo_stock_count(IN p_store BIGINT, IN p_count BIGINT, IN p_staff BIGINT, IN p_at DATETIME)
BEGIN
  INSERT INTO inventory_count_line (count_id, inventory_id, counted_qty, book_qty, diff_qty, unit_cost)
    SELECT p_count, b.inventory_id, b.counted, b.book, b.counted - b.book, i.unit_cost
    FROM demo_book b JOIN inventory i ON i.inventory_id = b.inventory_id WHERE b.store_id = p_store ORDER BY b.inventory_id;
  UPDATE store_inventory si JOIN demo_book b ON b.store_id = si.store_id AND b.inventory_id = si.inventory_id
    SET si.reported_qty = b.counted, si.reported_by = p_staff, si.reported_at = p_at WHERE si.store_id = p_store;
  INSERT INTO inventory_movement (store_id, inventory_id, movement_type, qty_change, book_before, book_after, ref_id, staff_id, created_at, note)
    SELECT p_store, b.inventory_id, 'COUNT', b.counted - b.book, b.book, b.counted, p_count, p_staff, p_at, '盤點（店長送出）'
    FROM demo_book b WHERE b.store_id = p_store AND b.counted <> b.book;
  UPDATE demo_book SET book = counted WHERE store_id = p_store;
END$$
DELIMITER ;

DROP PROCEDURE IF EXISTS demo_seed_stock;
DELIMITER $$
CREATE PROCEDURE demo_seed_stock(IN p_cups_per_roll INT)
BEGIN
  DECLARE v_done INT DEFAULT 0;
  DECLARE v_store BIGINT; DECLARE v_first DATE; DECLARE v_last DATE; DECLARE v_day DATE; DECLARE v_next DATE;
  DECLARE v_manager BIGINT; DECLARE v_staff BIGINT; DECLARE v_recorder BIGINT; DECLARE v_hq BIGINT;
  DECLARE v_staff_name VARCHAR(50);
  DECLARE v_type BIGINT; DECLARE v_type_name VARCHAR(20); DECLARE v_mode VARCHAR(20);
  DECLARE v_count BIGINT; DECLARE v_req BIGINT; DECLARE v_line BIGINT;
  DECLARE stores CURSOR FOR SELECT store_id, first_day, last_day, manager_id, staff_id, recorder_id FROM demo_scope ORDER BY store_id;
  DECLARE CONTINUE HANDLER FOR NOT FOUND SET v_done = 1;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN ROLLBACK; RESIGNAL; END;

  SET v_hq = (SELECT staff_id FROM staff_account WHERE level = 'HQ' AND active = TRUE ORDER BY staff_id LIMIT 1);
  IF v_hq IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '找不到在職的總部（HQ）帳號，無法產生進貨的核准、出貨紀錄';
  END IF;
  -- 盤點類型：全部原料都盤的（例如「大盤」），啟用中、共用的優先
  SELECT type_id, name, input_mode INTO v_type, v_type_name, v_mode FROM inventory_count_type
   WHERE all_items = TRUE AND active = TRUE ORDER BY (store_id IS NULL) DESC, type_id LIMIT 1;
  IF v_type IS NULL THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '找不到「全部原料都盤」而且啟用中的盤點類型（例如大盤）';
  END IF;

  -- 範圍：有假訂單、有在職店長的分店；日期＝那間店有假訂單的日子（到昨天為止）
  DROP TEMPORARY TABLE IF EXISTS demo_scope;
  CREATE TEMPORARY TABLE demo_scope (store_id BIGINT PRIMARY KEY, first_day DATE, last_day DATE,
    manager_id BIGINT, staff_id BIGINT, recorder_id BIGINT);
  INSERT INTO demo_scope (store_id, first_day, last_day)
    SELECT store_id, MIN(business_date), MAX(business_date) FROM pos_order
    WHERE order_no LIKE '%-DEMO-%' AND business_date < CURDATE() GROUP BY store_id;
  UPDATE demo_scope d SET
    d.manager_id = (SELECT staff_id FROM staff_account WHERE store_id = d.store_id AND level = 'MANAGER' AND active = TRUE ORDER BY staff_id LIMIT 1);
  DELETE FROM demo_scope WHERE manager_id IS NULL;
  UPDATE demo_scope d SET
    d.staff_id = COALESCE((SELECT staff_id FROM staff_account WHERE store_id = d.store_id AND level = 'STAFF' AND active = TRUE ORDER BY staff_id LIMIT 1), d.manager_id);
  -- 取料只能在 POS 後台登記：沒有在職 POS 後台帳號的分店整間略過（例如西螺店）
  UPDATE demo_scope d SET
    d.recorder_id = (SELECT staff_id FROM staff_account WHERE store_id = d.store_id AND level = 'POS_BACK' AND active = TRUE ORDER BY staff_id LIMIT 1);
  DELETE FROM demo_scope WHERE recorder_id IS NULL;

  DROP TEMPORARY TABLE IF EXISTS demo_days;
  CREATE TEMPORARY TABLE demo_days (store_id BIGINT, business_date DATE, PRIMARY KEY (store_id, business_date));
  INSERT INTO demo_days SELECT DISTINCT o.store_id, o.business_date FROM pos_order o JOIN demo_scope s ON s.store_id = o.store_id
    WHERE o.order_no LIKE '%-DEMO-%' AND o.business_date < CURDATE();

  -- 只算假訂單裡沒取消的品項
  DROP TEMPORARY TABLE IF EXISTS demo_items;
  CREATE TEMPORARY TABLE demo_items (item_id BIGINT PRIMARY KEY, store_id BIGINT, business_date DATE, product_id BIGINT,
    size VARCHAR(10), qty INT, temp_ice VARCHAR(20), KEY idx_day (store_id, business_date));
  INSERT INTO demo_items
    SELECT oi.item_id, o.store_id, o.business_date, oi.product_id, CONCAT(oi.size, ''), oi.qty, CONCAT(oi.temp_ice, '')
    FROM pos_order o JOIN order_item oi ON oi.order_id = o.order_id JOIN demo_days d ON d.store_id = o.store_id AND d.business_date = o.business_date
    WHERE o.order_no LIKE '%-DEMO-%' AND o.status <> 'CANCELLED' AND oi.status <> 'CANCELLED';

  START TRANSACTION;
  -- ---------- 清掉這些分店的舊資料 ----------
  DELETE sl FROM purchase_shipment_line sl JOIN purchase_shipment sh ON sh.shipment_id = sl.shipment_id JOIN demo_scope s ON s.store_id = sh.store_id;
  DELETE sh FROM purchase_shipment sh JOIN demo_scope s ON s.store_id = sh.store_id;
  DELETE l FROM purchase_request_line l JOIN purchase_request r ON r.request_id = l.request_id JOIN demo_scope s ON s.store_id = r.store_id;
  DELETE r FROM purchase_request r JOIN demo_scope s ON s.store_id = r.store_id;
  DELETE w FROM material_withdrawal w JOIN demo_scope s ON s.store_id = w.store_id;
  DELETE l FROM inventory_count_line l JOIN inventory_count c ON c.count_id = l.count_id JOIN demo_scope s ON s.store_id = c.store_id;
  DELETE c FROM inventory_count c JOIN demo_scope s ON s.store_id = c.store_id;
  DELETE m FROM inventory_movement m JOIN demo_scope s ON s.store_id = m.store_id;
  DELETE b FROM prep_batch b JOIN demo_scope s ON s.store_id = b.store_id;
  DELETE w FROM prep_waste w JOIN demo_scope s ON s.store_id = w.store_id;
  -- 帳面歸零；還沒有庫存資料列的原料補一列，安全庫存照別間店設定的（取最大）
  INSERT INTO store_inventory (store_id, inventory_id, book_qty, safety_stock)
    SELECT s.store_id, i.inventory_id, 0,
           COALESCE((SELECT MAX(x.safety_stock) FROM store_inventory x WHERE x.inventory_id = i.inventory_id), 0)
    FROM demo_scope s JOIN inventory i ON i.on_sale = TRUE
    WHERE NOT EXISTS (SELECT 1 FROM store_inventory x WHERE x.store_id = s.store_id AND x.inventory_id = i.inventory_id);
  UPDATE store_inventory si JOIN demo_scope s ON s.store_id = si.store_id
    SET si.book_qty = 0, si.reported_qty = NULL, si.reported_by = NULL, si.reported_at = NULL;
  COMMIT;

  -- ---------- 半成品：每天要用幾份 ----------
  DROP TEMPORARY TABLE IF EXISTS demo_pneed;
  CREATE TEMPORARY TABLE demo_pneed (store_id BIGINT, business_date DATE, prep_id BIGINT, qty DECIMAL(14,4),
    PRIMARY KEY (store_id, business_date, prep_id));
  -- 飲品配方（份數算法和物料消耗報表一樣：隨冰量的材料照冰量表，沒設定就照配方份數）
  INSERT INTO demo_pneed
    SELECT oi.store_id, oi.business_date, pr.prep_id, SUM(oi.qty *
        (CASE WHEN pr.liquid AND COALESCE((SELECT si.unit_size FROM inventory si WHERE si.inventory_id = pr.inventory_id),
                                          (SELECT sp.unit_size FROM prep_item sp WHERE sp.prep_id = pr.prep_id)) > 0 THEN COALESCE(
            (SELECT GREATEST(0, ls.amount
                    - COALESCE((SELECT SUM(COALESCE(x.qty, 1) * tt.liquid_deduct) FROM order_item_topping x
                                  JOIN topping tt ON tt.topping_id = x.topping_id WHERE x.item_id = oi.item_id), 0))
                    * COALESCE(pr.portions, 1)
                    / (SELECT SUM(COALESCE(q.portions, 1)) FROM product_recipe q WHERE q.product_id = pr.product_id AND q.liquid = TRUE)
                    / COALESCE((SELECT si.unit_size FROM inventory si WHERE si.inventory_id = pr.inventory_id),
                               (SELECT sp.unit_size FROM prep_item sp WHERE sp.prep_id = pr.prep_id))
               FROM liquid_setting ls WHERE ls.setting_key = oi.temp_ice),
            COALESCE(pr.portions, 1))
         ELSE COALESCE(pr.portions, 1) END))
    FROM demo_items oi JOIN product_recipe pr ON pr.product_id = oi.product_id
    WHERE pr.prep_id IS NOT NULL
    GROUP BY oi.store_id, oi.business_date, pr.prep_id;
  -- 加料
  INSERT INTO demo_pneed
    SELECT oi.store_id, oi.business_date, t.prep_id, SUM(oi.qty * COALESCE(oit.qty, 1) * t.material_qty) AS q
    FROM demo_items oi JOIN order_item_topping oit ON oit.item_id = oi.item_id JOIN topping t ON t.topping_id = oit.topping_id
    WHERE t.prep_id IS NOT NULL
    GROUP BY oi.store_id, oi.business_date, t.prep_id
    ON DUPLICATE KEY UPDATE qty = demo_pneed.qty + VALUES(qty);

  -- 一次備多少：平均一天要用 3 份以上的一次 1 份，其他 0.5 份
  DROP TEMPORARY TABLE IF EXISTS demo_pstep;
  CREATE TEMPORARY TABLE demo_pstep (store_id BIGINT, prep_id BIGINT, step DECIMAL(6,2), PRIMARY KEY (store_id, prep_id));

  DROP TEMPORARY TABLE IF EXISTS demo_made;
  CREATE TEMPORARY TABLE demo_made (store_id BIGINT, business_date DATE, prep_id BIGINT, need DECIMAL(14,4), made DECIMAL(10,2),
    step DECIMAL(6,2), PRIMARY KEY (store_id, business_date, prep_id));

  -- 先算「用到別的半成品」的（綠茶凍、雙Q果、粉粿），把它們用掉的半成品加進需求，再算其他的
  DROP TEMPORARY TABLE IF EXISTS demo_parent;
  CREATE TEMPORARY TABLE demo_parent (prep_id BIGINT PRIMARY KEY);
  INSERT INTO demo_parent SELECT DISTINCT prep_id FROM prep_item_ingredient WHERE sub_prep_id IS NOT NULL;

  INSERT INTO demo_pstep
    SELECT n.store_id, n.prep_id, IF(SUM(n.qty) / (SELECT COUNT(*) FROM demo_days d WHERE d.store_id = n.store_id) >= 3, 1, 0.5)
    FROM demo_pneed n JOIN demo_parent p ON p.prep_id = n.prep_id GROUP BY n.store_id, n.prep_id;
  INSERT INTO demo_made
    SELECT n.store_id, n.business_date, n.prep_id, n.qty, CEIL(n.qty * 1.08 / s.step) * s.step, s.step
    FROM demo_pneed n JOIN demo_parent p ON p.prep_id = n.prep_id JOIN demo_pstep s ON s.store_id = n.store_id AND s.prep_id = n.prep_id
    WHERE n.qty > 0;
  INSERT INTO demo_pneed
    SELECT m.store_id, m.business_date, g.sub_prep_id, SUM(m.made * g.qty) AS q
    FROM demo_made m JOIN prep_item_ingredient g ON g.prep_id = m.prep_id AND g.sub_prep_id IS NOT NULL
    GROUP BY m.store_id, m.business_date, g.sub_prep_id
    ON DUPLICATE KEY UPDATE qty = demo_pneed.qty + VALUES(qty);

  INSERT INTO demo_pstep
    SELECT n.store_id, n.prep_id, IF(SUM(n.qty) / (SELECT COUNT(*) FROM demo_days d WHERE d.store_id = n.store_id) >= 3, 1, 0.5)
    FROM demo_pneed n WHERE n.prep_id NOT IN (SELECT prep_id FROM demo_parent) GROUP BY n.store_id, n.prep_id;
  INSERT INTO demo_made
    SELECT n.store_id, n.business_date, n.prep_id, n.qty, CEIL(n.qty * 1.08 / s.step) * s.step, s.step
    FROM demo_pneed n JOIN demo_pstep s ON s.store_id = n.store_id AND s.prep_id = n.prep_id
    WHERE n.qty > 0 AND n.prep_id NOT IN (SELECT prep_id FROM demo_parent);

  -- 寫備料：做得多（4 次以上的量）分早上、下午兩次
  START TRANSACTION;
  INSERT INTO prep_batch (store_id, business_date, prep_id, qty, made_by, recorded_by, made_at, note)
    SELECT m.store_id, m.business_date, m.prep_id,
           IF(m.made >= m.step * 4, CEIL(m.made * 0.6 / m.step) * m.step, m.made),
           s.staff_id, s.recorder_id, TIMESTAMP(m.business_date, '09:20:00') + INTERVAL FLOOR(RAND() * 30) MINUTE, NULL
    FROM demo_made m JOIN demo_scope s ON s.store_id = m.store_id;
  INSERT INTO prep_batch (store_id, business_date, prep_id, qty, made_by, recorded_by, made_at, note)
    SELECT m.store_id, m.business_date, m.prep_id, m.made - CEIL(m.made * 0.6 / m.step) * m.step,
           s.staff_id, s.recorder_id, TIMESTAMP(m.business_date, '14:20:00') + INTERVAL FLOOR(RAND() * 40) MINUTE, NULL
    FROM demo_made m JOIN demo_scope s ON s.store_id = m.store_id
    WHERE m.made >= m.step * 4 AND m.made - CEIL(m.made * 0.6 / m.step) * m.step > 0;
  INSERT INTO prep_waste (store_id, business_date, prep_id, qty, wasted_by, recorded_by, wasted_at, note)
    SELECT m.store_id, m.business_date, m.prep_id, ROUND(m.made - m.need, 2),
           s.staff_id, s.recorder_id, TIMESTAMP(m.business_date, '21:40:00') + INTERVAL FLOOR(RAND() * 15) MINUTE, '打烊剩下的倒掉'
    FROM demo_made m JOIN demo_scope s ON s.store_id = m.store_id
    WHERE ROUND(m.made - m.need, 2) >= 0.05;
  COMMIT;

  -- ---------- 原料：每天用多少 ----------
  DROP TEMPORARY TABLE IF EXISTS demo_use;
  CREATE TEMPORARY TABLE demo_use (store_id BIGINT, business_date DATE, inventory_id BIGINT, qty DECIMAL(14,4),
    PRIMARY KEY (store_id, business_date, inventory_id));
  INSERT INTO demo_use
    SELECT oi.store_id, oi.business_date, pr.inventory_id, SUM(oi.qty *
        (CASE WHEN pr.liquid AND COALESCE((SELECT si.unit_size FROM inventory si WHERE si.inventory_id = pr.inventory_id),
                                          (SELECT sp.unit_size FROM prep_item sp WHERE sp.prep_id = pr.prep_id)) > 0 THEN COALESCE(
            (SELECT GREATEST(0, ls.amount
                    - COALESCE((SELECT SUM(COALESCE(x.qty, 1) * tt.liquid_deduct) FROM order_item_topping x
                                  JOIN topping tt ON tt.topping_id = x.topping_id WHERE x.item_id = oi.item_id), 0))
                    * COALESCE(pr.portions, 1)
                    / (SELECT SUM(COALESCE(q.portions, 1)) FROM product_recipe q WHERE q.product_id = pr.product_id AND q.liquid = TRUE)
                    / COALESCE((SELECT si.unit_size FROM inventory si WHERE si.inventory_id = pr.inventory_id),
                               (SELECT sp.unit_size FROM prep_item sp WHERE sp.prep_id = pr.prep_id))
               FROM liquid_setting ls WHERE ls.setting_key = oi.temp_ice),
            COALESCE(pr.portions, 1))
         ELSE COALESCE(pr.portions, 1) END))
    FROM demo_items oi JOIN product_recipe pr ON pr.product_id = oi.product_id
    WHERE pr.inventory_id IS NOT NULL
    GROUP BY oi.store_id, oi.business_date, pr.inventory_id;
  INSERT INTO demo_use
    SELECT oi.store_id, oi.business_date, t.inventory_id, SUM(oi.qty * COALESCE(oit.qty, 1) * t.material_qty) AS q
    FROM demo_items oi JOIN order_item_topping oit ON oit.item_id = oi.item_id JOIN topping t ON t.topping_id = oit.topping_id
    WHERE t.inventory_id IS NOT NULL
    GROUP BY oi.store_id, oi.business_date, t.inventory_id
    ON DUPLICATE KEY UPDATE qty = demo_use.qty + VALUES(qty);
  INSERT INTO demo_use
    SELECT m.store_id, m.business_date, g.inventory_id, SUM(m.made * g.qty) AS q
    FROM demo_made m JOIN prep_item_ingredient g ON g.prep_id = m.prep_id AND g.inventory_id IS NOT NULL
    GROUP BY m.store_id, m.business_date, g.inventory_id
    ON DUPLICATE KEY UPDATE qty = demo_use.qty + VALUES(qty);
  -- 紙杯：大杯（L）用大杯紙杯、中杯（M）用中杯紙杯；瓶裝不用
  INSERT INTO demo_use
    SELECT oi.store_id, oi.business_date, i.inventory_id, SUM(oi.qty) / p_cups_per_roll AS q
    FROM demo_items oi JOIN product p ON p.product_id = oi.product_id AND p.kind = 'DRINK'
    JOIN inventory i ON i.name = IF(oi.size = 'L', '大杯紙杯', '中杯紙杯')
    WHERE oi.size IN ('L', 'M')
    GROUP BY oi.store_id, oi.business_date, i.inventory_id
    ON DUPLICATE KEY UPDATE qty = demo_use.qty + VALUES(qty);
  -- 封存的原料不能取料、不能盤點，不算
  DELETE u FROM demo_use u JOIN inventory i ON i.inventory_id = u.inventory_id WHERE i.on_sale = FALSE OR u.qty <= 0;

  -- ---------- 帳面狀態 ----------
  DROP TEMPORARY TABLE IF EXISTS demo_book;
  CREATE TEMPORARY TABLE demo_book (store_id BIGINT, inventory_id BIGINT, book DECIMAL(12,2) DEFAULT 0, floor_qty DECIMAL(14,4) DEFAULT 0,
    avg_use DECIMAL(14,4) DEFAULT 0, pack DECIMAL(12,2) DEFAULT 1, on_order DECIMAL(12,2) DEFAULT 0, w DECIMAL(12,2) DEFAULT 0,
    counted DECIMAL(12,2) DEFAULT 0, PRIMARY KEY (store_id, inventory_id));
  INSERT INTO demo_book (store_id, inventory_id, avg_use, pack)
    SELECT s.store_id, i.inventory_id,
           COALESCE((SELECT SUM(u.qty) FROM demo_use u WHERE u.store_id = s.store_id AND u.inventory_id = i.inventory_id), 0)
             / (SELECT COUNT(*) FROM demo_days d WHERE d.store_id = s.store_id),
           IF(i.pack_unit IS NOT NULL AND i.per_pack > 0, i.per_pack, 1)
    FROM demo_scope s JOIN inventory i ON i.on_sale = TRUE;

  -- 安全庫存照用量重設：約 2 天用量，至少 1（2026-12 和資料庫負責人確認）
  UPDATE store_inventory si JOIN demo_book b ON b.store_id = si.store_id AND b.inventory_id = si.inventory_id
    SET si.safety_stock = GREATEST(1, CEIL(b.avg_use * 2));

  DROP TEMPORARY TABLE IF EXISTS demo_req;
  CREATE TEMPORARY TABLE demo_req (request_id BIGINT PRIMARY KEY, store_id BIGINT, receive_day DATE);
  DROP TEMPORARY TABLE IF EXISTS demo_lines;
  CREATE TEMPORARY TABLE demo_lines (inventory_id BIGINT PRIMARY KEY, qty DECIMAL(12,2));

  OPEN stores;
  store_loop: LOOP
    SET v_done = 0;
    FETCH stores INTO v_store, v_first, v_last, v_manager, v_staff, v_recorder;
    IF v_done THEN LEAVE store_loop; END IF;
    SET v_staff_name = (SELECT name FROM staff_account WHERE staff_id = v_staff);

    -- 期初盤點（第一天開店前）：約 7 天用量，整箱；沒在用的放一箱（沒有箱的放 1）
    START TRANSACTION;
    UPDATE demo_book SET counted = IF(avg_use > 0, GREATEST(pack, CEIL(avg_use * 7 / pack) * pack), pack) WHERE store_id = v_store;
    INSERT INTO inventory_count (store_id, request_id, counted_by, counted_at, note, type_id, type_name, input_mode)
      VALUES (v_store, UUID(), v_manager, TIMESTAMP(v_first, '08:50:00'), '期初盤點 [店長已確認]', v_type, v_type_name, v_mode);
    SET v_count = LAST_INSERT_ID();
    CALL demo_stock_count(v_store, v_count, v_manager, TIMESTAMP(v_first, '08:50:00'));
    COMMIT;

    SET v_day = v_first;
    day_loop: WHILE v_day <= v_last DO
      IF NOT EXISTS (SELECT 1 FROM demo_days WHERE store_id = v_store AND business_date = v_day) THEN
        SET v_day = v_day + INTERVAL 1 DAY;
        ITERATE day_loop;
      END IF;
      START TRANSACTION;

      -- 1. 取料（早上）：檯面上開封的不夠今天用，就拿整包／整罐補上
      UPDATE demo_book b LEFT JOIN demo_use u ON u.store_id = b.store_id AND u.inventory_id = b.inventory_id AND u.business_date = v_day
        SET b.w = IF(COALESCE(u.qty, 0) > b.floor_qty, CEIL(ROUND(COALESCE(u.qty, 0) - b.floor_qty, 4)), 0),
            b.floor_qty = b.floor_qty + IF(COALESCE(u.qty, 0) > b.floor_qty, CEIL(ROUND(COALESCE(u.qty, 0) - b.floor_qty, 4)), 0) - COALESCE(u.qty, 0)
        WHERE b.store_id = v_store;
      INSERT INTO material_withdrawal (store_id, business_date, inventory_id, qty, taken_by, recorded_by, taken_at, note)
        SELECT v_store, v_day, b.inventory_id, b.w, v_staff, v_recorder,
               TIMESTAMP(v_day, '09:30:00') + INTERVAL FLOOR(RAND() * 120) MINUTE + INTERVAL FLOOR(RAND() * 60) SECOND, NULL
        FROM demo_book b WHERE b.store_id = v_store AND b.w > 0 ORDER BY b.inventory_id;
      INSERT INTO inventory_movement (store_id, inventory_id, movement_type, qty_change, book_before, book_after, ref_id, staff_id, created_at, note)
        SELECT v_store, b.inventory_id, 'WITHDRAW', -b.w, b.book, b.book - b.w, mw.withdrawal_id, v_recorder, mw.taken_at,
               LEFT(CONCAT('取料：', v_staff_name), 100)
        FROM demo_book b JOIN material_withdrawal mw ON mw.store_id = v_store AND mw.business_date = v_day AND mw.inventory_id = b.inventory_id
        WHERE b.store_id = v_store AND b.w > 0;
      UPDATE demo_book SET book = book - w WHERE store_id = v_store AND w > 0;

      -- 2. 收貨（下午 4 點）：昨天申請、今天到的
      UPDATE purchase_request_line l JOIN demo_req r ON r.request_id = l.request_id
        SET l.received_qty = l.approved_qty WHERE r.store_id = v_store AND r.receive_day = v_day;
      -- 少數（約 1/12）有一項少 1
      UPDATE purchase_request_line l JOIN (
          SELECT r.request_id, MIN(l2.line_id) AS line_id FROM demo_req r JOIN purchase_request_line l2 ON l2.request_id = r.request_id
          WHERE r.store_id = v_store AND r.receive_day = v_day AND l2.approved_qty > 1 AND RAND() < 0.085 GROUP BY r.request_id) s
          ON s.line_id = l.line_id
        SET l.received_qty = l.approved_qty - 1;
      UPDATE purchase_request p JOIN demo_req r ON r.request_id = p.request_id
        SET p.status = 'RECEIVED', p.received_by = v_manager, p.received_at = TIMESTAMP(v_day, '16:00:00') + INTERVAL FLOOR(RAND() * 50) MINUTE,
            p.receive_note = IF(EXISTS (SELECT 1 FROM purchase_request_line x WHERE x.request_id = p.request_id AND x.received_qty < x.approved_qty),
                                '有一項少 1，已回報總部', NULL)
        WHERE r.store_id = v_store AND r.receive_day = v_day;
      INSERT INTO inventory_movement (store_id, inventory_id, movement_type, qty_change, book_before, book_after, ref_id, staff_id, created_at, note)
        SELECT v_store, l.inventory_id, 'PURCHASE_RECEIVE', l.received_qty, b.book, b.book + l.received_qty, p.request_id, v_manager, p.received_at,
               CONCAT('進貨收貨 #', p.request_id)
        FROM demo_req r JOIN purchase_request p ON p.request_id = r.request_id JOIN purchase_request_line l ON l.request_id = p.request_id
        JOIN demo_book b ON b.store_id = v_store AND b.inventory_id = l.inventory_id
        WHERE r.store_id = v_store AND r.receive_day = v_day AND l.received_qty > 0;
      UPDATE demo_book b JOIN (
          SELECT l.inventory_id, SUM(l.received_qty) AS rq, SUM(l.approved_qty) AS aq FROM demo_req r JOIN purchase_request_line l ON l.request_id = r.request_id
          WHERE r.store_id = v_store AND r.receive_day = v_day GROUP BY l.inventory_id) x ON x.inventory_id = b.inventory_id
        SET b.book = b.book + x.rq, b.on_order = b.on_order - x.aq WHERE b.store_id = v_store;
      DELETE FROM demo_req WHERE store_id = v_store AND receive_day = v_day;

      -- 3. 申請進貨（週一、週四早上；最後一天也申請一張，留在「待總部處理」）：
      --    到貨前還會用掉約 1.5 天，補到約 6 天用量再多 1 個基本單位（取料一次拿一整包，避免到貨前拿光），整箱進
      IF DAYOFWEEK(v_day) IN (2, 5) OR v_day = v_last THEN
        DELETE FROM demo_lines;
        INSERT INTO demo_lines
          SELECT b.inventory_id, CEIL(((b.avg_use * 6 + 1) - (b.book + b.on_order - b.avg_use * 1.5)) / b.pack) * b.pack
          FROM demo_book b
          WHERE b.store_id = v_store AND b.avg_use > 0
            AND (b.avg_use * 6 + 1) - (b.book + b.on_order - b.avg_use * 1.5) > LEAST(b.avg_use * 0.5, 0.5);
        IF EXISTS (SELECT 1 FROM demo_lines WHERE qty > 0) THEN
          INSERT INTO purchase_request (store_id, status, note, requested_by, requested_at)
            VALUES (v_store, 'PENDING', NULL, v_manager, TIMESTAMP(v_day, '10:00:00') + INTERVAL FLOOR(RAND() * 40) MINUTE);
          SET v_req = LAST_INSERT_ID();
          INSERT INTO purchase_request_line (request_id, inventory_id, requested_qty)
            SELECT v_req, inventory_id, qty FROM demo_lines WHERE qty > 0 ORDER BY inventory_id;
          IF v_day < v_last THEN
            -- 總部當天下午核准、下一個營業日早上出貨，店長當天下午收貨（上面第 2 步）
            SET v_next = (SELECT MIN(business_date) FROM demo_days WHERE store_id = v_store AND business_date > v_day);
            UPDATE purchase_request_line SET approved_qty = requested_qty WHERE request_id = v_req;
            UPDATE purchase_request SET status = 'SHIPPED',
                reviewed_by = v_hq, reviewed_at = TIMESTAMP(v_day, '15:00:00') + INTERVAL FLOOR(RAND() * 60) MINUTE,
                shipped_by = v_hq, shipped_at = TIMESTAMP(v_next, '09:00:00') + INTERVAL FLOOR(RAND() * 60) MINUTE
              WHERE request_id = v_req;
            INSERT INTO demo_req VALUES (v_req, v_store, v_next);
            UPDATE demo_book b JOIN demo_lines l ON l.inventory_id = b.inventory_id SET b.on_order = b.on_order + l.qty
              WHERE b.store_id = v_store AND l.qty > 0;
          END IF;
        END IF;
      END IF;

      -- 4. 月底盤點（每個月最後一天打烊後）：大多和帳面一樣，少數差 1
      IF v_day = LAST_DAY(v_day) THEN
        UPDATE demo_book SET counted = GREATEST(0, book + IF(book >= 2 AND RAND() < 0.12, IF(RAND() < 0.75, -1, 1), 0))
          WHERE store_id = v_store;
        INSERT INTO inventory_count (store_id, request_id, counted_by, counted_at, note, type_id, type_name, input_mode)
          VALUES (v_store, UUID(), v_manager, TIMESTAMP(v_day, '22:05:00'), '月底盤點 [店長已確認]', v_type, v_type_name, v_mode);
        SET v_count = LAST_INSERT_ID();
        CALL demo_stock_count(v_store, v_count, v_manager, TIMESTAMP(v_day, '22:05:00'));
      END IF;

      COMMIT;
      SET v_day = v_day + INTERVAL 1 DAY;
    END WHILE;

    -- 寫回帳面
    UPDATE store_inventory si JOIN demo_book b ON b.store_id = si.store_id AND b.inventory_id = si.inventory_id
      SET si.book_qty = b.book WHERE si.store_id = v_store;
  END LOOP;
  CLOSE stores;

  -- 076：每張已出貨／已收貨的假申請單補一張出貨單（一次全出），品項進貨紀錄才查得到
  INSERT INTO purchase_shipment (request_id, store_id, status, note, shipped_by, shipped_at, received_by, received_at, receive_note)
  SELECT r.request_id, r.store_id, IF(r.status = 'RECEIVED', 'RECEIVED', 'SHIPPED'), NULL,
         COALESCE(r.shipped_by, r.reviewed_by, r.requested_by), COALESCE(r.shipped_at, r.reviewed_at, r.requested_at),
         IF(r.status = 'RECEIVED', r.received_by, NULL), IF(r.status = 'RECEIVED', r.received_at, NULL), IF(r.status = 'RECEIVED', r.receive_note, NULL)
  FROM purchase_request r JOIN demo_scope ds ON ds.store_id = r.store_id
  WHERE r.status IN ('SHIPPED', 'RECEIVED') AND NOT EXISTS (SELECT 1 FROM purchase_shipment x WHERE x.request_id = r.request_id);
  INSERT INTO purchase_shipment_line (shipment_id, request_line_id, inventory_id, shipped_qty, received_qty)
  SELECT sh.shipment_id, l.line_id, l.inventory_id, l.approved_qty, IF(sh.status = 'RECEIVED', COALESCE(l.received_qty, 0), NULL)
  FROM purchase_shipment sh JOIN demo_scope ds ON ds.store_id = sh.store_id JOIN purchase_request_line l ON l.request_id = sh.request_id
  WHERE l.approved_qty > 0 AND NOT EXISTS (SELECT 1 FROM purchase_shipment_line x WHERE x.shipment_id = sh.shipment_id);
  UPDATE purchase_request_line l JOIN purchase_request r ON r.request_id = l.request_id JOIN demo_scope ds ON ds.store_id = r.store_id
    SET l.shipped_qty = COALESCE(l.approved_qty, 0) WHERE r.status IN ('SHIPPED', 'RECEIVED');

  DROP TEMPORARY TABLE IF EXISTS demo_items;
  DROP TEMPORARY TABLE IF EXISTS demo_pneed;
  DROP TEMPORARY TABLE IF EXISTS demo_pstep;
  DROP TEMPORARY TABLE IF EXISTS demo_made;
  DROP TEMPORARY TABLE IF EXISTS demo_parent;
  DROP TEMPORARY TABLE IF EXISTS demo_use;
  DROP TEMPORARY TABLE IF EXISTS demo_req;
  DROP TEMPORARY TABLE IF EXISTS demo_lines;
  DROP TEMPORARY TABLE IF EXISTS demo_days;
END$$

DELIMITER ;


CALL demo_seed_stock(@stock_cups_per_roll);
DROP PROCEDURE IF EXISTS demo_seed_stock;
DROP PROCEDURE IF EXISTS demo_stock_count;
SET SQL_SAFE_UPDATES = @stock_safe;

-- 結果：各分店產生了多少
SELECT s.code, s.name,
  (SELECT COUNT(*) FROM purchase_request r WHERE r.store_id = s.store_id) AS purchase_requests,
  (SELECT COUNT(*) FROM material_withdrawal w WHERE w.store_id = s.store_id) AS withdrawals,
  (SELECT COUNT(*) FROM prep_batch b WHERE b.store_id = s.store_id) AS prep_batches,
  (SELECT COUNT(*) FROM prep_waste w WHERE w.store_id = s.store_id) AS prep_wastes,
  (SELECT COUNT(*) FROM inventory_count c WHERE c.store_id = s.store_id) AS counts,
  (SELECT COUNT(*) FROM inventory_movement m WHERE m.store_id = s.store_id) AS movements
FROM store s WHERE EXISTS (SELECT 1 FROM pos_order o WHERE o.store_id = s.store_id AND o.order_no LIKE '%-DEMO-%') ORDER BY s.code;
-- 目前帳面（應該都 >= 0）
SELECT s.code, i.name, si.book_qty, i.base_unit, si.safety_stock
FROM store_inventory si JOIN store s ON s.store_id = si.store_id JOIN inventory i ON i.inventory_id = si.inventory_id
WHERE EXISTS (SELECT 1 FROM pos_order o WHERE o.store_id = s.store_id AND o.order_no LIKE '%-DEMO-%') AND i.on_sale = TRUE
ORDER BY s.code, i.inventory_id;
