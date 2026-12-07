-- 074：原料報廢可以扣帳面（從倉庫直接報廢）
-- 僅由資料庫負責人確認後執行；需要先執行 009（原料報廢）、068（即時帳面）。可以重複執行（已經改過就略過）。這版後端需要 074。
--
-- 報廢原本一律不動帳面：大多數報廢的是已經取料拿出倉庫的東西（開封過期、做壞），取料時已經扣過帳面，再扣會重複。
-- 現在報廢時可以勾「從倉庫拿」：倉庫裡還沒拿出來就直接報廢的（例如整箱過期），勾了就照報廢數量扣這間店的帳面，
-- 並寫一筆帳面異動（類型 WASTAGE，來源單號＝報廢編號）；沒勾的照舊只留紀錄。
--   raw_material_wastage.from_warehouse：TRUE＝從倉庫直接報廢（有扣帳面）；舊紀錄都是 FALSE。
--   inventory_movement.movement_type 多一種 WASTAGE（報廢（倉庫））。

SET NAMES utf8mb4;

-- 1. 報廢紀錄：從倉庫拿
SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'raw_material_wastage' AND COLUMN_NAME = 'from_warehouse');
SET @sql := IF(@c = 0, 'ALTER TABLE raw_material_wastage ADD COLUMN from_warehouse BOOLEAN NOT NULL DEFAULT FALSE AFTER reason', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. 帳面異動類型多一種 WASTAGE：還沒包含 WASTAGE 才換掉舊的約束
SET @has := (SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS tc
  JOIN information_schema.CHECK_CONSTRAINTS cc ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
  WHERE tc.TABLE_SCHEMA = DATABASE() AND tc.TABLE_NAME = 'inventory_movement' AND tc.CONSTRAINT_NAME = 'chk_movement_type'
    AND cc.CHECK_CLAUSE LIKE '%WASTAGE%');
SET @old := (SELECT COUNT(*) FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'inventory_movement' AND CONSTRAINT_NAME = 'chk_movement_type');
SET @sql := IF(@has = 0 AND @old > 0, 'ALTER TABLE inventory_movement DROP CHECK chk_movement_type', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql := IF(@has = 0, 'ALTER TABLE inventory_movement ADD CONSTRAINT chk_movement_type CHECK (movement_type IN (''WITHDRAW'', ''WITHDRAW_VOID'', ''PURCHASE_RECEIVE'', ''COUNT'', ''MANUAL_SET'', ''MANUAL_DEDUCT'', ''WASTAGE''))', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 核對：
-- SHOW COLUMNS FROM raw_material_wastage LIKE 'from_warehouse';
-- SELECT CHECK_CLAUSE FROM information_schema.CHECK_CONSTRAINTS WHERE CONSTRAINT_NAME = 'chk_movement_type';
