-- 065：進貨申請（店長申請 → 總部核准／退回 → 總部出貨 → 店長確認收貨）
-- 僅由資料庫負責人確認後執行；需要先執行 052（分店）。可以重複執行（資料表已經存在就略過）。
-- 這版後端需要 065，請先執行再部署。
-- （編號 063、064 已用在「打卡及停售功能修改」分支，這裡用 065 避免撞號。）
--
-- purchase_request：一張申請單（表頭）
--   status：PENDING 待總部處理、APPROVED 已核准待出貨、SHIPPED 已出貨待收貨、RECEIVED 已收貨（完成）、
--           REJECTED 總部退回、CANCELLED 店長取消（只有 PENDING 能取消）
--   note：店長的備註；review_note：總部核准時的說明或退回原因；receive_note：收貨時的說明（例如少了幾包）
--   *_by／*_at：每一步誰、什麼時候做的
-- purchase_request_line：申請的原料與數量（都用原料的基本單位，例如「包」「個」）
--   requested_qty 店長申請數；approved_qty 總部核准數（可以改、可以是 0＝這項不出）；received_qty 店長實收數
-- 收貨不會改帳面庫存（帳面照舊只由盤點決定），只留紀錄。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS purchase_request (
  request_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  status VARCHAR(10) NOT NULL DEFAULT 'PENDING',
  note VARCHAR(200) NULL,
  requested_by BIGINT NOT NULL,
  requested_at DATETIME(6) NOT NULL,
  reviewed_by BIGINT NULL,
  reviewed_at DATETIME(6) NULL,
  review_note VARCHAR(200) NULL,
  shipped_by BIGINT NULL,
  shipped_at DATETIME(6) NULL,
  received_by BIGINT NULL,
  received_at DATETIME(6) NULL,
  receive_note VARCHAR(200) NULL,
  CONSTRAINT fk_purchase_store FOREIGN KEY (store_id) REFERENCES store (store_id),
  CONSTRAINT fk_purchase_requested_by FOREIGN KEY (requested_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_purchase_reviewed_by FOREIGN KEY (reviewed_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_purchase_shipped_by FOREIGN KEY (shipped_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_purchase_received_by FOREIGN KEY (received_by) REFERENCES staff_account (staff_id),
  CONSTRAINT chk_purchase_status CHECK (status IN ('PENDING', 'APPROVED', 'SHIPPED', 'RECEIVED', 'REJECTED', 'CANCELLED')),
  INDEX idx_purchase_store (store_id, requested_at),
  INDEX idx_purchase_status (status, requested_at)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS purchase_request_line (
  line_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  request_id BIGINT NOT NULL,
  inventory_id BIGINT NOT NULL,
  requested_qty DECIMAL(12,2) NOT NULL,
  approved_qty DECIMAL(12,2) NULL,
  received_qty DECIMAL(12,2) NULL,
  CONSTRAINT fk_purchase_line_request FOREIGN KEY (request_id) REFERENCES purchase_request (request_id),
  CONSTRAINT fk_purchase_line_inventory FOREIGN KEY (inventory_id) REFERENCES inventory (inventory_id),
  CONSTRAINT uq_purchase_line UNIQUE (request_id, inventory_id),
  CONSTRAINT chk_purchase_line_qty CHECK (requested_qty > 0 AND (approved_qty IS NULL OR approved_qty >= 0)
    AND (received_qty IS NULL OR received_qty >= 0))
) ENGINE=InnoDB;
