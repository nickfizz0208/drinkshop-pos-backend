-- 055：總部分店管理（第一版）
-- 僅由資料庫負責人確認後執行；需要先執行 054。可以重複執行。
--
-- store 加上：
--   address    地址（外送起點座標可由 HERE 依地址自動帶入，再由總部確認）
--   phone      電話
--   updated_at 最後修改時間
-- store_audit_log：分店修改紀錄（誰、什麼時候、做了什麼、改了哪些欄位）。只新增不修改。
--   action：CREATE 新增、UPDATE 修改資料、DEACTIVATE 停用、ACTIVATE 重新啟用
--   detail：改了什麼（例如「名稱：A → B；電話：（空）→ 07-1234567」）；停用、啟用時是原因
--
-- 停用的分店（store.active = FALSE）：該店帳號不能登入、門市功能一律拒絕；總部報表與分店管理照樣看得到資料。
-- 分店不提供刪除；代碼建立後不能修改（新訂單編號以代碼開頭）。

SET NAMES utf8mb4;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'store' AND COLUMN_NAME = 'address');
SET @sql = IF(@c = 0, 'ALTER TABLE store ADD COLUMN address VARCHAR(120) NULL AFTER city', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'store' AND COLUMN_NAME = 'phone');
SET @sql = IF(@c = 0, 'ALTER TABLE store ADD COLUMN phone VARCHAR(20) NULL AFTER address', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @c = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'store' AND COLUMN_NAME = 'updated_at');
SET @sql = IF(@c = 0, 'ALTER TABLE store ADD COLUMN updated_at DATETIME(6) NULL AFTER created_at', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS store_audit_log (
  log_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  action VARCHAR(20) NOT NULL,
  detail VARCHAR(1000) NULL,
  staff_id BIGINT NULL,
  staff_name VARCHAR(50) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_store_audit_store FOREIGN KEY (store_id) REFERENCES store (store_id),
  CONSTRAINT chk_store_audit_action CHECK (action IN ('CREATE', 'UPDATE', 'DEACTIVATE', 'ACTIVATE')),
  INDEX idx_store_audit_store (store_id, created_at)
) ENGINE=InnoDB;
