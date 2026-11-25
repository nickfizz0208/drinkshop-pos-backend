-- 052：分店系統
-- 僅由資料庫負責人確認後執行；需要先執行 051。可以重複執行（每一步都會先檢查做過沒有）。
-- 這版後端需要 052，請先執行再部署。執行前請先備份。
--
-- 現有的資料全部歸到「前鎮店」（store_id 1、代碼 QZ）。
--
-- 總部統一（所有分店共用，不分店）：菜單、價格、配方、加料、客製選項、衝突規則、原料主檔、半成品主檔、排班標籤。
-- 各店分開（加上 store_id）：
--   訂單 pos_order、日結 daily_shift、打卡 shift_staff、排班 staff_schedule／staff_schedule_published／schedule_week、
--   檢查表打勾 checklist_record、盤點 inventory_count、原料報廢 raw_material_wastage、備料 prep_batch、半成品報廢 prep_waste、會員 member。
-- 總部共用＋各店自訂（store_id 空的＝總部共用，有值＝那間店自己的）：
--   檢查表項目 checklist_item、班別 shift_template、盤點類型 inventory_count_type。
--   舊資料：檢查表項目、班別、盤點類型都算前鎮店自己的（前鎮店長照樣可以改），只有預設的「大盤」（type_id 1）是總部共用。
-- 員工 staff_account.store_id：每個員工屬於一間店；總部帳號是空的（資料庫會檢查：總部一定沒有分店，其他一定有）。
--
-- 主鍵改變：
--   daily_shift 原本用營業日當主鍵 → 改用 shift_id，(store_id, business_date) 不能重複；兩間店同一天都能開班。
--   member 原本用電話當主鍵 → 改用 member_id，(store_id, phone) 不能重複；同一支電話可以分別是兩間店的會員。
--   schedule_week 原本用週一日期當主鍵 → 改用 week_id，(store_id, week_start) 不能重複。
--   訂單、打卡、原料報廢指到日結的外鍵改成 (store_id, business_date)；訂單指到會員的外鍵改成 (store_id, member_phone)。
--
-- 各店庫存與停售（新表；沒有資料列＝帳面 0、照常販售）：
--   store_inventory：各店的帳面數量、安全庫存、最近一次盤點回報、原料停售。
--   store_prep／store_product／store_topping：各店的半成品停售、飲品停售與售完、加料停售。
--   搬資料：inventory 的帳面、安全庫存、盤點回報搬到前鎮店；目前停售中的東西搬到前鎮店的停售，
--   主檔的 on_sale 改回 TRUE（主檔的 on_sale 以後是「總部上架」，總部下架的每間店都不能賣）。
--   例外：已經「停售＋不顯示在停售管理頁」（show_in_sale = FALSE）的，當作總部下架，主檔維持 FALSE、不搬。
--   product.sold_out 搬到前鎮店後改回 FALSE（這個欄位以後不用）。
--   inventory 的 book_qty、safety_stock、reported_* 舊欄位保留不刪，後端不再讀寫。
--
-- 訂單編號（order_no）：新訂單前面加分店代碼，例如 QZ-xxxxxxxx-…，所以改成 VARCHAR(50)。舊訂單不改。
-- 分店座標 store.lat／lng：外送路線的起點；沒填就用後端設定的 pos.store.lat／lng。

SET NAMES utf8mb4;
-- MySQL Workbench 預設開 safe update mode，下面有幾句 UPDATE 不是用主鍵篩選；這支跑完會改回原本的設定
SET @mig052_safe = @@SQL_SAFE_UPDATES;
SET SQL_SAFE_UPDATES = 0;

CREATE TABLE IF NOT EXISTS store (
  store_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  code VARCHAR(10) NOT NULL,
  name VARCHAR(30) NOT NULL,
  lat DECIMAL(10,7) NULL,
  lng DECIMAL(10,7) NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT uq_store_code UNIQUE (code),
  CONSTRAINT uq_store_name UNIQUE (name),
  CONSTRAINT chk_store_location CHECK ((lat IS NULL AND lng IS NULL) OR (lat BETWEEN -90 AND 90 AND lng BETWEEN -180 AND 180))
) ENGINE=InnoDB;

INSERT INTO store (store_id, code, name, lat, lng)
SELECT 1, 'QZ', '前鎮店', 22.6038800, 120.2978500 FROM DUAL
 WHERE NOT EXISTS (SELECT 1 FROM store WHERE store_id = 1);

CREATE TABLE IF NOT EXISTS store_inventory (
  store_id BIGINT NOT NULL,
  inventory_id BIGINT NOT NULL,
  book_qty DECIMAL(12,2) NOT NULL DEFAULT 0,
  safety_stock DECIMAL(12,2) NOT NULL DEFAULT 0,
  reported_qty DECIMAL(12,2) NULL,
  reported_by BIGINT NULL,
  reported_at DATETIME(6) NULL,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  PRIMARY KEY (store_id, inventory_id),
  CONSTRAINT fk_store_inventory_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT fk_store_inventory_inventory FOREIGN KEY (inventory_id) REFERENCES inventory(inventory_id),
  CONSTRAINT fk_store_inventory_reported_by FOREIGN KEY (reported_by) REFERENCES staff_account(staff_id),
  CONSTRAINT chk_store_inventory_qty CHECK (book_qty >= 0 AND safety_stock >= 0),
  CONSTRAINT chk_store_inventory_reported CHECK ((reported_qty IS NULL AND reported_by IS NULL AND reported_at IS NULL)
    OR (reported_qty IS NOT NULL AND reported_qty >= 0 AND reported_by IS NOT NULL AND reported_at IS NOT NULL))
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS store_prep (
  store_id BIGINT NOT NULL,
  prep_id BIGINT NOT NULL,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  PRIMARY KEY (store_id, prep_id),
  CONSTRAINT fk_store_prep_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT fk_store_prep_prep FOREIGN KEY (prep_id) REFERENCES prep_item(prep_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS store_product (
  store_id BIGINT NOT NULL,
  product_id BIGINT NOT NULL,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  sold_out BOOLEAN NOT NULL DEFAULT FALSE,
  PRIMARY KEY (store_id, product_id),
  CONSTRAINT fk_store_product_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT fk_store_product_product FOREIGN KEY (product_id) REFERENCES product(product_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS store_topping (
  store_id BIGINT NOT NULL,
  topping_id BIGINT NOT NULL,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  PRIMARY KEY (store_id, topping_id),
  CONSTRAINT fk_store_topping_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT fk_store_topping_topping FOREIGN KEY (topping_id) REFERENCES topping(topping_id)
) ENGINE=InnoDB;

-- 刪掉「t.c 指到 r」的舊外鍵（名字是資料庫自動取的，所以用查的）；keep 是 052 新建的外鍵名稱，不刪。
DROP PROCEDURE IF EXISTS mig052_drop_fk;
DELIMITER $$
CREATE PROCEDURE mig052_drop_fk(IN t VARCHAR(64), IN c VARCHAR(64), IN r VARCHAR(64), IN keep VARCHAR(64))
BEGIN
  DECLARE fk VARCHAR(64);
  DECLARE CONTINUE HANDLER FOR NOT FOUND SET fk = NULL;
  REPEAT
    SET fk = NULL;
    SELECT CONSTRAINT_NAME INTO fk FROM information_schema.KEY_COLUMN_USAGE
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = t AND COLUMN_NAME = c AND REFERENCED_TABLE_NAME = r
       AND CONSTRAINT_NAME <> keep
     LIMIT 1;
    IF fk IS NOT NULL THEN
      SET @mig052_sql = CONCAT('ALTER TABLE `', t, '` DROP FOREIGN KEY `', fk, '`');
      PREPARE stmt FROM @mig052_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    END IF;
  UNTIL fk IS NULL END REPEAT;
END$$

-- 各店分開的表：加 store_id（舊資料＝前鎮店）、外鍵、索引。dateCol 是 NULL 時不建索引。
DROP PROCEDURE IF EXISTS mig052_store_column$$
CREATE PROCEDURE mig052_store_column(IN t VARCHAR(64), IN dateCol VARCHAR(64))
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = t AND COLUMN_NAME = 'store_id') THEN
    SET @mig052_sql = CONCAT('ALTER TABLE `', t, '` ADD COLUMN store_id BIGINT NOT NULL DEFAULT 1');
    PREPARE stmt FROM @mig052_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    SET @mig052_sql = CONCAT('ALTER TABLE `', t, '` ALTER COLUMN store_id DROP DEFAULT');
    PREPARE stmt FROM @mig052_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = t AND CONSTRAINT_NAME = CONCAT('fk_', t, '_store')) THEN
    SET @mig052_sql = CONCAT('ALTER TABLE `', t, '` ADD CONSTRAINT `fk_', t, '_store` FOREIGN KEY (store_id) REFERENCES store(store_id)');
    PREPARE stmt FROM @mig052_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
  END IF;
  IF dateCol IS NOT NULL AND NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = t AND INDEX_NAME = CONCAT('idx_', t, '_store_date')) THEN
    SET @mig052_sql = CONCAT('CREATE INDEX `idx_', t, '_store_date` ON `', t, '` (store_id, `', dateCol, '`)');
    PREPARE stmt FROM @mig052_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
  END IF;
END$$

-- 總部共用＋各店自訂的表：加可以是空的 store_id 與外鍵；第一次加的時候舊資料算前鎮店的。
DROP PROCEDURE IF EXISTS mig052_owner_column$$
CREATE PROCEDURE mig052_owner_column(IN t VARCHAR(64))
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = t AND COLUMN_NAME = 'store_id') THEN
    SET @mig052_sql = CONCAT('ALTER TABLE `', t, '` ADD COLUMN store_id BIGINT NULL');
    PREPARE stmt FROM @mig052_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
    SET @mig052_sql = CONCAT('UPDATE `', t, '` SET store_id = 1');
    PREPARE stmt FROM @mig052_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = t AND CONSTRAINT_NAME = CONCAT('fk_', t, '_store')) THEN
    SET @mig052_sql = CONCAT('ALTER TABLE `', t, '` ADD CONSTRAINT `fk_', t, '_store` FOREIGN KEY (store_id) REFERENCES store(store_id)');
    PREPARE stmt FROM @mig052_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
  END IF;
END$$

DROP PROCEDURE IF EXISTS mig052$$
CREATE PROCEDURE mig052()
BEGIN
  -- 1. 員工所屬分店
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'staff_account' AND COLUMN_NAME = 'store_id') THEN
    ALTER TABLE staff_account ADD COLUMN store_id BIGINT NULL AFTER staff_id;
  END IF;
  -- 放在 IF 外面：上次跑到一半（欄位加了、資料還沒填）重跑時也會補上
  UPDATE staff_account SET store_id = 1 WHERE store_id IS NULL AND level <> 'HQ';
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'staff_account' AND CONSTRAINT_NAME = 'fk_staff_store') THEN
    ALTER TABLE staff_account ADD CONSTRAINT fk_staff_store FOREIGN KEY (store_id) REFERENCES store(store_id);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'staff_account' AND CONSTRAINT_NAME = 'chk_staff_store') THEN
    ALTER TABLE staff_account ADD CONSTRAINT chk_staff_store
      CHECK ((level = 'HQ' AND store_id IS NULL) OR (level <> 'HQ' AND store_id IS NOT NULL));
  END IF;

  -- 2. 先拆掉指到日結、會員的舊外鍵（主鍵要換）
  CALL mig052_drop_fk('pos_order', 'business_date', 'daily_shift', 'fk_order_shift');
  CALL mig052_drop_fk('shift_staff', 'business_date', 'daily_shift', 'fk_shift_staff_shift');
  CALL mig052_drop_fk('raw_material_wastage', 'business_date', 'daily_shift', 'fk_raw_wastage_shift');
  CALL mig052_drop_fk('pos_order', 'member_phone', 'member', 'fk_order_member');

  -- 3. 日結：shift_id 當主鍵，同一間店一天一筆
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'daily_shift' AND COLUMN_NAME = 'store_id') THEN
    ALTER TABLE daily_shift ADD COLUMN store_id BIGINT NOT NULL DEFAULT 1 FIRST;
    ALTER TABLE daily_shift ALTER COLUMN store_id DROP DEFAULT;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'daily_shift' AND COLUMN_NAME = 'shift_id') THEN
    -- 同一句換主鍵（Aiven 開了 sql_require_primary_key，表不能有一刻沒有主鍵）
    ALTER TABLE daily_shift DROP PRIMARY KEY,
      ADD COLUMN shift_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY FIRST,
      ADD CONSTRAINT uq_daily_shift_store_date UNIQUE (store_id, business_date);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'daily_shift' AND CONSTRAINT_NAME = 'fk_daily_shift_store') THEN
    ALTER TABLE daily_shift ADD CONSTRAINT fk_daily_shift_store FOREIGN KEY (store_id) REFERENCES store(store_id);
  END IF;

  -- 4. 會員：member_id 當主鍵，同一間店電話不能重複
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'member' AND COLUMN_NAME = 'store_id') THEN
    ALTER TABLE member ADD COLUMN store_id BIGINT NOT NULL DEFAULT 1 FIRST;
    ALTER TABLE member ALTER COLUMN store_id DROP DEFAULT;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'member' AND COLUMN_NAME = 'member_id') THEN
    ALTER TABLE member DROP PRIMARY KEY,
      ADD COLUMN member_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY FIRST,
      ADD CONSTRAINT uq_member_store_phone UNIQUE (store_id, phone);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'member' AND CONSTRAINT_NAME = 'fk_member_store') THEN
    ALTER TABLE member ADD CONSTRAINT fk_member_store FOREIGN KEY (store_id) REFERENCES store(store_id);
  END IF;

  -- 5. 訂單：分店、訂單編號加長、指到日結與會員的外鍵改成含分店
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pos_order' AND COLUMN_NAME = 'store_id') THEN
    ALTER TABLE pos_order ADD COLUMN store_id BIGINT NOT NULL DEFAULT 1 AFTER order_id;
    ALTER TABLE pos_order ALTER COLUMN store_id DROP DEFAULT;
  END IF;
  ALTER TABLE pos_order MODIFY order_no VARCHAR(50) NOT NULL;
  IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pos_order' AND INDEX_NAME = 'idx_order_store_date_payment') THEN
    CREATE INDEX idx_order_store_date_payment ON pos_order (store_id, business_date, payment);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pos_order' AND INDEX_NAME = 'idx_order_store_member') THEN
    CREATE INDEX idx_order_store_member ON pos_order (store_id, member_phone);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pos_order' AND CONSTRAINT_NAME = 'fk_order_store') THEN
    ALTER TABLE pos_order ADD CONSTRAINT fk_order_store FOREIGN KEY (store_id) REFERENCES store(store_id);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pos_order' AND CONSTRAINT_NAME = 'fk_order_shift') THEN
    ALTER TABLE pos_order ADD CONSTRAINT fk_order_shift
      FOREIGN KEY (store_id, business_date) REFERENCES daily_shift(store_id, business_date);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pos_order' AND CONSTRAINT_NAME = 'fk_order_member') THEN
    ALTER TABLE pos_order ADD CONSTRAINT fk_order_member
      FOREIGN KEY (store_id, member_phone) REFERENCES member(store_id, phone) ON UPDATE CASCADE;
  END IF;

  -- 6. 打卡、原料報廢：分店＋指到日結的外鍵含分店
  CALL mig052_store_column('shift_staff', 'business_date');
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'shift_staff' AND CONSTRAINT_NAME = 'fk_shift_staff_shift') THEN
    ALTER TABLE shift_staff ADD CONSTRAINT fk_shift_staff_shift
      FOREIGN KEY (store_id, business_date) REFERENCES daily_shift(store_id, business_date);
  END IF;
  CALL mig052_store_column('raw_material_wastage', 'business_date');
  IF NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'raw_material_wastage' AND CONSTRAINT_NAME = 'fk_raw_wastage_shift') THEN
    ALTER TABLE raw_material_wastage ADD CONSTRAINT fk_raw_wastage_shift
      FOREIGN KEY (store_id, business_date) REFERENCES daily_shift(store_id, business_date);
  END IF;

  -- 7. 其他各店分開的表
  CALL mig052_store_column('staff_schedule', 'work_date');
  CALL mig052_store_column('staff_schedule_published', 'work_date');
  CALL mig052_store_column('checklist_record', 'period');
  CALL mig052_store_column('inventory_count', 'counted_at');
  CALL mig052_store_column('prep_batch', 'business_date');
  CALL mig052_store_column('prep_waste', 'business_date');

  -- 8. 已發布的排班週：week_id 當主鍵，同一間店一週一筆
  CALL mig052_store_column('schedule_week', NULL);
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'schedule_week' AND COLUMN_NAME = 'week_id') THEN
    ALTER TABLE schedule_week DROP PRIMARY KEY,
      ADD COLUMN week_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY FIRST,
      ADD CONSTRAINT uq_schedule_week_store UNIQUE (store_id, week_start);
  END IF;

  -- 9. 總部共用＋各店自訂
  CALL mig052_owner_column('checklist_item');
  CALL mig052_owner_column('shift_template');
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'inventory_count_type' AND COLUMN_NAME = 'store_id') THEN
    CALL mig052_owner_column('inventory_count_type');
    UPDATE inventory_count_type SET store_id = NULL WHERE type_id = 1;  -- 預設的「大盤」：總部共用
  ELSE
    CALL mig052_owner_column('inventory_count_type');
  END IF;
  -- 盤點類型的名稱改成「看得到的範圍內不能重複」，由後端檢查
  IF EXISTS (SELECT 1 FROM information_schema.STATISTICS
              WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'inventory_count_type' AND INDEX_NAME = 'uq_count_type_name') THEN
    ALTER TABLE inventory_count_type DROP INDEX uq_count_type_name;
  END IF;
END$$
DELIMITER ;

CALL mig052();

-- 10. 庫存、停售搬到前鎮店（已經搬過的不會重複搬）
INSERT INTO store_inventory (store_id, inventory_id, book_qty, safety_stock, reported_qty, reported_by, reported_at, on_sale)
SELECT 1, i.inventory_id, i.book_qty, i.safety_stock, i.reported_qty, i.reported_by, i.reported_at,
       CASE WHEN i.on_sale = FALSE AND i.show_in_sale = TRUE THEN FALSE ELSE TRUE END
  FROM inventory i
 WHERE NOT EXISTS (SELECT 1 FROM store_inventory x WHERE x.store_id = 1 AND x.inventory_id = i.inventory_id);
UPDATE inventory SET on_sale = TRUE WHERE on_sale = FALSE AND show_in_sale = TRUE;

INSERT INTO store_prep (store_id, prep_id, on_sale)
SELECT 1, p.prep_id, FALSE FROM prep_item p
 WHERE p.on_sale = FALSE AND p.show_in_sale = TRUE
   AND NOT EXISTS (SELECT 1 FROM store_prep x WHERE x.store_id = 1 AND x.prep_id = p.prep_id);
UPDATE prep_item SET on_sale = TRUE WHERE on_sale = FALSE AND show_in_sale = TRUE;

INSERT INTO store_product (store_id, product_id, on_sale, sold_out)
SELECT 1, p.product_id, NOT (p.on_sale = FALSE AND p.show_in_sale = TRUE), p.sold_out FROM product p
 WHERE ((p.on_sale = FALSE AND p.show_in_sale = TRUE) OR p.sold_out = TRUE)
   AND NOT EXISTS (SELECT 1 FROM store_product x WHERE x.store_id = 1 AND x.product_id = p.product_id);
UPDATE product SET on_sale = TRUE WHERE on_sale = FALSE AND show_in_sale = TRUE;
UPDATE product SET sold_out = FALSE WHERE sold_out = TRUE;

INSERT INTO store_topping (store_id, topping_id, on_sale)
SELECT 1, t.topping_id, FALSE FROM topping t
 WHERE t.on_sale = FALSE AND t.show_in_sale = TRUE
   AND NOT EXISTS (SELECT 1 FROM store_topping x WHERE x.store_id = 1 AND x.topping_id = t.topping_id);
UPDATE topping SET on_sale = TRUE WHERE on_sale = FALSE AND show_in_sale = TRUE;

DROP PROCEDURE IF EXISTS mig052;
DROP PROCEDURE IF EXISTS mig052_owner_column;
DROP PROCEDURE IF EXISTS mig052_store_column;
DROP PROCEDURE IF EXISTS mig052_drop_fk;
SET SQL_SAFE_UPDATES = @mig052_safe;

-- 檢查：每間店的員工數、總部帳號數、各表還有沒有沒分店的資料
SELECT s.store_id, s.code, s.name, COUNT(a.staff_id) AS staff FROM store s LEFT JOIN staff_account a ON a.store_id = s.store_id GROUP BY s.store_id, s.code, s.name;
SELECT COUNT(*) AS hq_accounts FROM staff_account WHERE store_id IS NULL;
SELECT (SELECT COUNT(*) FROM store_inventory) AS store_inventory_rows,
       (SELECT COUNT(*) FROM store_prep) AS stopped_preps,
       (SELECT COUNT(*) FROM store_product) AS stopped_or_sold_out_products,
       (SELECT COUNT(*) FROM store_topping) AS stopped_toppings;
