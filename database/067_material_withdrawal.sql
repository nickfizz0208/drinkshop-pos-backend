-- 067：取料登記（員工從倉庫拿原物料時登記，在 POS 後台操作）
-- 僅由資料庫負責人確認後執行；需要先執行 052（分店）。可以重複執行（資料表已經存在就略過）。
-- 這版後端需要 067，請先執行再部署。
--
-- material_withdrawal：一筆＝一個人拿一項原料
--   taken_by：拿的人（在職員工本人）；recorded_by：在哪個帳號登記的（POS 後台共用帳號或店長本人）
--   qty：數量（原料的基本單位，例如「包」）；business_date：哪一個營業日
--   voided_*：登記錯了就作廢（不刪除，留紀錄）；作廢要寫原因
-- 只留紀錄，不改帳面庫存（帳面照舊只由盤點決定）。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS material_withdrawal (
  withdrawal_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  business_date DATE NOT NULL,
  inventory_id BIGINT NOT NULL,
  qty DECIMAL(12,2) NOT NULL,
  taken_by BIGINT NOT NULL,
  recorded_by BIGINT NOT NULL,
  taken_at DATETIME(6) NOT NULL,
  note VARCHAR(100) NULL,
  voided_by BIGINT NULL,
  voided_at DATETIME(6) NULL,
  void_reason VARCHAR(100) NULL,
  CONSTRAINT fk_withdrawal_store FOREIGN KEY (store_id) REFERENCES store (store_id),
  CONSTRAINT fk_withdrawal_inventory FOREIGN KEY (inventory_id) REFERENCES inventory (inventory_id),
  CONSTRAINT fk_withdrawal_taken_by FOREIGN KEY (taken_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_withdrawal_recorded_by FOREIGN KEY (recorded_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_withdrawal_voided_by FOREIGN KEY (voided_by) REFERENCES staff_account (staff_id),
  CONSTRAINT chk_withdrawal_qty CHECK (qty > 0),
  CONSTRAINT chk_withdrawal_void CHECK ((voided_at IS NULL AND voided_by IS NULL AND void_reason IS NULL)
    OR (voided_at IS NOT NULL AND voided_by IS NOT NULL AND void_reason IS NOT NULL)),
  INDEX idx_withdrawal_store_date (store_id, business_date)
) ENGINE=InnoDB;
