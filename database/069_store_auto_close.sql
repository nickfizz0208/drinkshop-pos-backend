-- 069：店長的店面管理——結算時間（也是營業日的分界）
-- 僅由資料庫負責人確認後執行；MySQL 8.0.16+，需要先執行 052（分店）、062（系統關班）。
-- 可以重複執行（欄位已經存在、約束已經是新版就略過）。這版後端需要 069，請先執行再部署。
--
-- 一、store.auto_close_time：結算時間（TIME，NULL＝不自動結算，營業日照日曆）。店長在「店面管理」設定。
--     這個時間就是營業日的分界：設 08:00＝還沒到 8 點都算前一天，每天 08:00 結算前一天；設 22:00＝22 點以後算明天。
--     時間到了系統自動關班（現金變成待清點，店長到「關班對帳」補實點），並把還在班的人打卡下班。
--     daily_shift.reopened_at：重新開班的時間；結算時間過了才重開的那一班不再自動關。
-- 二、daily_shift 的收班檢查：系統關班的原因多一種「系統定時自動關店」（原本只有「系統逾午夜自動收班」）。

SET NAMES utf8mb4;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'store' AND COLUMN_NAME = 'auto_close_time');
SET @sql := IF(@c = 0, 'ALTER TABLE store ADD COLUMN auto_close_time TIME NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'daily_shift' AND COLUMN_NAME = 'reopened_at');
SET @sql := IF(@c = 0, 'ALTER TABLE daily_shift ADD COLUMN reopened_at DATETIME(6) NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 收班檢查：拿掉舊的（062 或更早的），換成允許兩種系統關班原因的新版
SET @drops := (
  SELECT GROUP_CONCAT(CONCAT('DROP CHECK `', REPLACE(tc.CONSTRAINT_NAME, '`', '``'), '`') SEPARATOR ', ')
  FROM information_schema.TABLE_CONSTRAINTS tc
  JOIN information_schema.CHECK_CONSTRAINTS cc
    ON cc.CONSTRAINT_SCHEMA = tc.CONSTRAINT_SCHEMA AND cc.CONSTRAINT_NAME = tc.CONSTRAINT_NAME
  WHERE tc.TABLE_SCHEMA = DATABASE() AND tc.TABLE_NAME = 'daily_shift' AND tc.CONSTRAINT_TYPE = 'CHECK'
    AND LOWER(cc.CHECK_CLAUSE) LIKE '%status%' AND LOWER(cc.CHECK_CLAUSE) LIKE '%closed_by%'
);
SET @sql := CONCAT('ALTER TABLE daily_shift ',
  IF(@drops IS NULL, '', CONCAT(@drops, ', ')),
  'ADD CONSTRAINT chk_daily_shift_closing CHECK (
    (status = ''OPEN'' AND closed_by IS NULL AND closed_at IS NULL)
    OR (status = ''CLOSED'' AND closed_at IS NOT NULL
      AND revenue_by_payment IS NOT NULL AND cups IS NOT NULL AND expected_cash IS NOT NULL
      AND ((counted_cash IS NOT NULL AND closed_by IS NOT NULL)
        OR (counted_cash IS NULL AND closed_by IS NULL AND diff_reason IS NOT NULL
          AND diff_reason IN (''系統逾午夜自動收班'', ''系統定時自動關店'')))))');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
