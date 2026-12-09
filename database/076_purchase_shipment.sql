-- 076：進貨分批出貨（出貨單）、總部結案、品項進貨紀錄
-- 僅由資料庫負責人確認後執行；需要先執行 065（進貨申請）。可以重複執行（欄位、資料表、資料已經存在就略過）。
-- 這版後端需要 076，請先執行再部署。
--
-- 流程改成：店長申請（PENDING）→ 總部核准（APPROVED）→ 總部分批出貨，每批一張出貨單
--   → 店長逐批確認收貨（每批的實收數加進帳面）。
-- purchase_request.status 新增：
--   PARTIAL 部分出貨（已經出過貨，還有剩下沒出的）、CLOSED 已結案（核准後一批都沒出就結案）。
--   SHIPPED 改成「全部出完（或剩下的已結案），還有出貨單沒收貨」；RECEIVED＝全部出完而且每批都收貨了。
-- purchase_request：closed_by／closed_at／close_note：總部把剩下沒出的量結案（不再出貨）。
--   shipped_by／shipped_at 記第一批出貨；received_by／received_at／receive_note 記最後一批收貨（整張完成時）。
-- purchase_request_line.shipped_qty：這項累計出了多少；received_qty 改成累計實收多少（各批加總）。
-- purchase_shipment：一批出貨（status：SHIPPED 待收貨、RECEIVED 已收貨）。
-- purchase_shipment_line：這批每一項出了多少、店長實收多少。
-- 舊資料：已出貨（SHIPPED）、已收貨（RECEIVED）的舊申請單，各轉成「一張出貨單」，出貨量＝核准數。

SET NAMES utf8mb4;
-- Workbench 的 Safe Updates 會擋下第 5 步的 UPDATE（條件不是主鍵）：先關掉，最後還原
SET @pos_076_safe_updates := @@SESSION.SQL_SAFE_UPDATES;
SET SESSION SQL_SAFE_UPDATES = 0;

-- 1. purchase_request_line.shipped_qty
SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'purchase_request_line' AND COLUMN_NAME = 'shipped_qty');
SET @sql := IF(@c = 0, 'ALTER TABLE purchase_request_line ADD COLUMN shipped_qty DECIMAL(12,2) NULL AFTER approved_qty', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. purchase_request 結案欄位
SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'purchase_request' AND COLUMN_NAME = 'closed_at');
SET @sql := IF(@c = 0, 'ALTER TABLE purchase_request ADD COLUMN closed_by BIGINT NULL, ADD COLUMN closed_at DATETIME(6) NULL, ADD COLUMN close_note VARCHAR(200) NULL, ADD CONSTRAINT fk_purchase_closed_by FOREIGN KEY (closed_by) REFERENCES staff_account (staff_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. 狀態檢查：加上 PARTIAL、CLOSED
SET @c := (SELECT COUNT(*) FROM information_schema.CHECK_CONSTRAINTS WHERE CONSTRAINT_SCHEMA = DATABASE() AND CONSTRAINT_NAME = 'chk_purchase_status');
SET @sql := IF(@c > 0, 'ALTER TABLE purchase_request DROP CHECK chk_purchase_status', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
ALTER TABLE purchase_request ADD CONSTRAINT chk_purchase_status
  CHECK (status IN ('PENDING', 'APPROVED', 'PARTIAL', 'SHIPPED', 'RECEIVED', 'REJECTED', 'CANCELLED', 'CLOSED'));

-- 4. 出貨單
CREATE TABLE IF NOT EXISTS purchase_shipment (
  shipment_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  request_id BIGINT NOT NULL,
  store_id BIGINT NOT NULL,
  status VARCHAR(10) NOT NULL DEFAULT 'SHIPPED',
  note VARCHAR(200) NULL,
  shipped_by BIGINT NOT NULL,
  shipped_at DATETIME(6) NOT NULL,
  received_by BIGINT NULL,
  received_at DATETIME(6) NULL,
  receive_note VARCHAR(200) NULL,
  CONSTRAINT fk_shipment_request FOREIGN KEY (request_id) REFERENCES purchase_request (request_id),
  CONSTRAINT fk_shipment_store FOREIGN KEY (store_id) REFERENCES store (store_id),
  CONSTRAINT fk_shipment_shipped_by FOREIGN KEY (shipped_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_shipment_received_by FOREIGN KEY (received_by) REFERENCES staff_account (staff_id),
  CONSTRAINT chk_shipment_status CHECK (status IN ('SHIPPED', 'RECEIVED')),
  INDEX idx_shipment_request (request_id),
  INDEX idx_shipment_shipped (store_id, shipped_at),
  INDEX idx_shipment_received (store_id, received_at)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS purchase_shipment_line (
  shipment_line_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  shipment_id BIGINT NOT NULL,
  request_line_id BIGINT NOT NULL,
  inventory_id BIGINT NOT NULL,
  shipped_qty DECIMAL(12,2) NOT NULL,
  received_qty DECIMAL(12,2) NULL,
  CONSTRAINT fk_shipment_line_shipment FOREIGN KEY (shipment_id) REFERENCES purchase_shipment (shipment_id),
  CONSTRAINT fk_shipment_line_request_line FOREIGN KEY (request_line_id) REFERENCES purchase_request_line (line_id),
  CONSTRAINT fk_shipment_line_inventory FOREIGN KEY (inventory_id) REFERENCES inventory (inventory_id),
  CONSTRAINT uq_shipment_line UNIQUE (shipment_id, request_line_id),
  CONSTRAINT chk_shipment_line_qty CHECK (shipped_qty > 0 AND (received_qty IS NULL OR received_qty >= 0)),
  INDEX idx_shipment_line_inventory (inventory_id)
) ENGINE=InnoDB;

-- 5. 舊資料：已出貨／已收貨的申請單各轉成一張出貨單（已經有出貨單的略過）
INSERT INTO purchase_shipment (request_id, store_id, status, note, shipped_by, shipped_at, received_by, received_at, receive_note)
SELECT r.request_id, r.store_id, IF(r.status = 'RECEIVED', 'RECEIVED', 'SHIPPED'), NULL,
       COALESCE(r.shipped_by, r.reviewed_by, r.requested_by),
       COALESCE(r.shipped_at, r.reviewed_at, r.requested_at),
       IF(r.status = 'RECEIVED', r.received_by, NULL), IF(r.status = 'RECEIVED', r.received_at, NULL),
       IF(r.status = 'RECEIVED', r.receive_note, NULL)
FROM purchase_request r
WHERE r.status IN ('SHIPPED', 'RECEIVED')
  AND NOT EXISTS (SELECT 1 FROM purchase_shipment s WHERE s.request_id = r.request_id);

INSERT INTO purchase_shipment_line (shipment_id, request_line_id, inventory_id, shipped_qty, received_qty)
SELECT s.shipment_id, l.line_id, l.inventory_id, l.approved_qty, IF(s.status = 'RECEIVED', COALESCE(l.received_qty, 0), NULL)
FROM purchase_shipment s
JOIN purchase_request_line l ON l.request_id = s.request_id
WHERE l.approved_qty > 0
  AND NOT EXISTS (SELECT 1 FROM purchase_shipment_line x WHERE x.shipment_id = s.shipment_id AND x.request_line_id = l.line_id)
  AND (SELECT COUNT(*) FROM purchase_shipment s2 WHERE s2.request_id = s.request_id) = 1;

UPDATE purchase_request_line l JOIN purchase_request r ON r.request_id = l.request_id
SET l.shipped_qty = COALESCE(l.approved_qty, 0)
WHERE r.status IN ('SHIPPED', 'RECEIVED') AND l.shipped_qty IS NULL;

SET SESSION SQL_SAFE_UPDATES = @pos_076_safe_updates;
