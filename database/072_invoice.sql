-- 072：模擬電子發票
-- 僅由資料庫負責人確認後執行；需要先執行 052（分店）、071（取餐號）。可以重複執行（資料表已經存在就略過）。這版後端需要 072。
--
-- ⚠ 這是專題用的「模擬」發票：字軌號碼由系統自己編、不向國稅局申請、不上傳財政部平台；列印時一律加註「測試用，非正式發票」。
--   正式營運要改成串接加值中心（配號、上傳、作廢都由加值中心處理），資料表可以沿用。
--
-- invoice：一張發票一列，只新增和作廢，不刪除。
--   結帳（已收款）或稍後收款時開立；Uber Eats 的單由平台開，這裡不開。
--   取消某一杯、整張取消、報廢退款後，金額和發票對不上：作廢原發票（status＝VOID），照剩下的品項重開一張，replaced_by 指到新的那張；
--   全部取消就只作廢不重開。
--   invoice_no：字軌 2 碼＋8 碼流水號（例如 TS00000001）；period：民國年＋雙月（例如 11512＝115 年 11～12 月）。
--   amount：含稅總計（實收－已退款）；sales_amount、tax_amount：未稅銷售額與 5% 稅額（打統編時印出來）。
--   buyer_ban：買方統編；carrier：手機條碼載具；donate_code：捐贈碼；printed：要不要印紙本證明聯（用載具或捐贈就不印）。
--   items_json：開立當時的品項快照（品名、杯型、數量、單價），作廢的發票也能照原樣補印。
-- invoice_counter：每個字軌下一個流水號，開立時鎖住這一列，不會重號。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS invoice_counter (
  track CHAR(2) PRIMARY KEY,
  next_no INT NOT NULL,
  CONSTRAINT chk_invoice_counter_no CHECK (next_no > 0)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS invoice (
  invoice_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  order_id BIGINT NOT NULL,
  invoice_no CHAR(10) NOT NULL,
  period CHAR(5) NOT NULL,
  random_code CHAR(4) NOT NULL,
  issued_at DATETIME(6) NOT NULL,
  amount INT NOT NULL,
  sales_amount INT NOT NULL,
  tax_amount INT NOT NULL,
  seller_ban CHAR(8) NOT NULL,
  buyer_ban CHAR(8) NULL,
  carrier VARCHAR(8) NULL,
  donate_code VARCHAR(7) NULL,
  printed BOOLEAN NOT NULL,
  items_json JSON NOT NULL,
  status VARCHAR(8) NOT NULL DEFAULT 'ISSUED',
  issued_by BIGINT NOT NULL,
  voided_at DATETIME(6) NULL,
  void_reason VARCHAR(255) NULL,
  voided_by BIGINT NULL,
  replaced_by BIGINT NULL,
  CONSTRAINT uq_invoice_no UNIQUE (invoice_no),
  CONSTRAINT fk_invoice_store FOREIGN KEY (store_id) REFERENCES store (store_id),
  CONSTRAINT fk_invoice_order FOREIGN KEY (order_id) REFERENCES pos_order (order_id),
  CONSTRAINT fk_invoice_issued_by FOREIGN KEY (issued_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_invoice_voided_by FOREIGN KEY (voided_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_invoice_replaced_by FOREIGN KEY (replaced_by) REFERENCES invoice (invoice_id),
  CONSTRAINT chk_invoice_status CHECK (status IN ('ISSUED', 'VOID')),
  CONSTRAINT chk_invoice_amount CHECK (amount > 0 AND sales_amount + tax_amount = amount),
  CONSTRAINT chk_invoice_void CHECK ((status = 'ISSUED' AND voided_at IS NULL) OR (status = 'VOID' AND voided_at IS NOT NULL)),
  CONSTRAINT chk_invoice_buyer CHECK (NOT (donate_code IS NOT NULL AND (carrier IS NOT NULL OR buyer_ban IS NOT NULL))),
  INDEX idx_invoice_order (order_id),
  INDEX idx_invoice_store_date (store_id, issued_at)
) ENGINE=InnoDB;
