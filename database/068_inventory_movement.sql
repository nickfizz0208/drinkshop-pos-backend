-- 068：即時帳面庫存與帳面異動紀錄
-- 僅由資料庫負責人確認後執行；MySQL 8.0.16+，需要先執行 052（分店）、065（進貨申請）、067（取料登記）。
-- 可以重複執行（約束已經改過、資料表已經存在就略過）。這版後端需要 068，請先執行再部署。
--
-- 帳面（store_inventory.book_qty）改成即時：
--   取料登記扣帳面、取料作廢加回、進貨確認收貨照實收數加帳面、盤點（店長送出或審核）把帳面校正成實點。
--   報廢不動帳面（照舊）。
-- 一、帳面可以是負數：實際拿的比帳面多（漏收貨、盤點數錯）時照樣登記，帳面扣成負數＝「帳面不足」，
--     店長補收貨後會自動恢復，不是漏收貨就安排盤點校正。
--     所以拿掉 store_inventory「book_qty >= 0」、inventory_count_line「book_qty >= 0」（盤點時的帳面快照也可能是負的），
--     其他限制（安全庫存、實點數量 >= 0、差異＝實點－帳面）照舊。
-- 二、inventory_movement：每一次帳面變動一列，只新增不修改
--   movement_type：WITHDRAW 取料、WITHDRAW_VOID 取料作廢、PURCHASE_RECEIVE 進貨收貨、
--                  COUNT 盤點校正、MANUAL_SET 手動校正、MANUAL_DEDUCT 手動扣除
--   qty_change：變動量（負數＝扣）；book_before／book_after：變動前後帳面（book_after = book_before + qty_change）
--   ref_id：來源單號（取料編號、進貨申請單號、盤點編號），手動的是空的；staff_id：誰操作的

SET NAMES utf8mb4;

-- 1. store_inventory：拿掉 book_qty >= 0
SET @drops := (
  SELECT GROUP_CONCAT(CONCAT('DROP CHECK `', REPLACE(tc.CONSTRAINT_NAME, '`', '``'), '`') SEPARATOR ', ')
  FROM information_schema.TABLE_CONSTRAINTS tc
  JOIN information_schema.CHECK_CONSTRAINTS cc
    ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
  WHERE tc.TABLE_SCHEMA = DATABASE() AND tc.TABLE_NAME = 'store_inventory' AND tc.CONSTRAINT_TYPE = 'CHECK'
    AND LOWER(cc.CHECK_CLAUSE) LIKE '%book_qty%'
);
SET @sql := IF(@drops IS NULL, 'SELECT 1', CONCAT('ALTER TABLE store_inventory ', @drops));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c := (SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'store_inventory' AND CONSTRAINT_NAME = 'chk_store_inventory_safety');
SET @sql := IF(@c = 0, 'ALTER TABLE store_inventory ADD CONSTRAINT chk_store_inventory_safety CHECK (safety_stock >= 0)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. inventory_count_line：拿掉 book_qty >= 0（保留「差異＝實點－帳面」）
SET @drops := (
  SELECT GROUP_CONCAT(CONCAT('DROP CHECK `', REPLACE(tc.CONSTRAINT_NAME, '`', '``'), '`') SEPARATOR ', ')
  FROM information_schema.TABLE_CONSTRAINTS tc
  JOIN information_schema.CHECK_CONSTRAINTS cc
    ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
  WHERE tc.TABLE_SCHEMA = DATABASE() AND tc.TABLE_NAME = 'inventory_count_line' AND tc.CONSTRAINT_TYPE = 'CHECK'
    AND LOWER(cc.CHECK_CLAUSE) LIKE '%book_qty%' AND LOWER(cc.CHECK_CLAUSE) NOT LIKE '%diff_qty%'
);
SET @sql := IF(@drops IS NULL, 'SELECT 1', CONCAT('ALTER TABLE inventory_count_line ', @drops));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c := (SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'inventory_count_line' AND CONSTRAINT_NAME = 'chk_count_line_counted');
SET @sql := IF(@c = 0, 'ALTER TABLE inventory_count_line ADD CONSTRAINT chk_count_line_counted CHECK (counted_qty >= 0)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. 帳面異動紀錄
CREATE TABLE IF NOT EXISTS inventory_movement (
  movement_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  inventory_id BIGINT NOT NULL,
  movement_type VARCHAR(20) NOT NULL,
  qty_change DECIMAL(12,2) NOT NULL,
  book_before DECIMAL(12,2) NOT NULL,
  book_after DECIMAL(12,2) NOT NULL,
  ref_id BIGINT NULL,
  staff_id BIGINT NOT NULL,
  created_at DATETIME(6) NOT NULL,
  note VARCHAR(100) NULL,
  CONSTRAINT fk_movement_store FOREIGN KEY (store_id) REFERENCES store (store_id),
  CONSTRAINT fk_movement_inventory FOREIGN KEY (inventory_id) REFERENCES inventory (inventory_id),
  CONSTRAINT fk_movement_staff FOREIGN KEY (staff_id) REFERENCES staff_account (staff_id),
  CONSTRAINT chk_movement_type CHECK (movement_type IN
    ('WITHDRAW', 'WITHDRAW_VOID', 'PURCHASE_RECEIVE', 'COUNT', 'MANUAL_SET', 'MANUAL_DEDUCT')),
  CONSTRAINT chk_movement_math CHECK (book_after = book_before + qty_change),
  INDEX idx_movement_item (store_id, inventory_id, created_at)
) ENGINE=InnoDB;
