-- Test-only mirror of MySQL baseline + migrations 004, 005 and 006.
-- Test-only schema mirror; executed against the isolated in-memory H2 database.

-- 測試用：MySQL 的 DATE_FORMAT（報表用）
CREATE ALIAS IF NOT EXISTS DATE_FORMAT FOR "com.example.drinkshop.H2Functions.dateFormat";
CREATE ALIAS IF NOT EXISTS JSON_CONTAINS_PATH FOR "com.example.drinkshop.H2Functions.jsonContainsPath";
CREATE ALIAS IF NOT EXISTS JSON_EXTRACT FOR "com.example.drinkshop.H2Functions.jsonExtract";
CREATE ALIAS IF NOT EXISTS JSON_UNQUOTE FOR "com.example.drinkshop.H2Functions.jsonUnquote";

-- 052：分店
CREATE TABLE store (
  store_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  code VARCHAR(10) NOT NULL,
  name VARCHAR(30) NOT NULL,
  city VARCHAR(10) NULL,
  address VARCHAR(120) NULL,
  phone VARCHAR(20) NULL,
  lat DECIMAL(10,7) NULL,
  lng DECIMAL(10,7) NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NULL,
  auto_close_time TIME NULL,
  CONSTRAINT chk_store_location CHECK ((lat IS NULL AND lng IS NULL) OR (lat BETWEEN -90 AND 90 AND lng BETWEEN -180 AND 180)),
  CONSTRAINT uq_store_code UNIQUE (code),
  CONSTRAINT uq_store_name UNIQUE (name)
);
INSERT INTO store (store_id, code, name, city) VALUES (1, 'QZ', '前鎮店', '高雄市');
ALTER TABLE store ALTER COLUMN store_id RESTART WITH 2;
CREATE TABLE store_audit_log (
  log_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  action VARCHAR(20) NOT NULL,
  detail VARCHAR(1000) NULL,
  staff_id BIGINT NULL,
  staff_name VARCHAR(50) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_store_audit_store FOREIGN KEY (store_id) REFERENCES store (store_id),
  CONSTRAINT chk_store_audit_action CHECK (action IN ('CREATE', 'UPDATE', 'DEACTIVATE', 'ACTIVATE'))
);

CREATE TABLE staff_account (
  staff_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NULL,
  username VARCHAR(50) NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL,
  name VARCHAR(50) NOT NULL,
  level ENUM('TRAINEE','STAFF','POS','POS_BACK','MANAGER','HQ') NOT NULL,
  pin_hash VARCHAR(255) NULL,
  clock_pin_hash VARCHAR(100) NULL,
  clock_pin_failed INT NOT NULL DEFAULT 0,
  clock_pin_locked_until DATETIME(6) NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_staff_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT chk_staff_store CHECK ((level = 'HQ' AND store_id IS NULL) OR (level <> 'HQ' AND store_id IS NOT NULL))
);

CREATE TABLE member (
  member_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  phone VARCHAR(20) NOT NULL,
  name VARCHAR(50) NOT NULL,
  address VARCHAR(255) NULL,
  lat DECIMAL(10,7) NULL,
  lng DECIMAL(10,7) NULL,
  geo_source ENUM('GEOCODE','MANUAL') NULL,
  note VARCHAR(255) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  CHECK (lat IS NULL OR lat BETWEEN -90 AND 90),
  CHECK (lng IS NULL OR lng BETWEEN -180 AND 180),
  CHECK ((lat IS NULL AND geo_source IS NULL) OR (lat IS NOT NULL AND geo_source IS NOT NULL)),
  CONSTRAINT fk_member_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT uq_member_store_phone UNIQUE (store_id, phone)
);

CREATE TABLE inventory (
  inventory_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(50) NOT NULL UNIQUE,
  base_unit VARCHAR(10) NOT NULL,
  unit_note VARCHAR(50) NULL,
  unit_size DECIMAL(12,3) NULL,
  unit_size_unit VARCHAR(2) NULL,
  pack_unit VARCHAR(10) NULL,
  per_pack DECIMAL(12,2) NULL,
  book_qty DECIMAL(12,2) NOT NULL DEFAULT 0,
  safety_stock DECIMAL(12,2) NOT NULL DEFAULT 0,
  reported_qty DECIMAL(12,2) NULL,
  reported_by BIGINT NULL,
  reported_at DATETIME(6) NULL,
  unit_cost DECIMAL(10,2) NULL,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  show_in_sale BOOLEAN NOT NULL DEFAULT TRUE,
  category VARCHAR(20) NULL,
  FOREIGN KEY (reported_by) REFERENCES staff_account(staff_id),
  CHECK (book_qty >= 0 AND safety_stock >= 0),
  CONSTRAINT chk_inventory_unit_cost CHECK (unit_cost IS NULL OR unit_cost >= 0),
  CHECK ((pack_unit IS NULL AND per_pack IS NULL) OR (pack_unit IS NOT NULL AND per_pack IS NOT NULL AND per_pack > 0)),
  CHECK ((reported_qty IS NULL AND reported_by IS NULL AND reported_at IS NULL)
    OR (reported_qty IS NOT NULL AND reported_qty >= 0 AND reported_by IS NOT NULL AND reported_at IS NOT NULL))
);

CREATE TABLE product (
  sold_out BOOLEAN NOT NULL DEFAULT FALSE,
  product_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(50) NOT NULL UNIQUE,
  category VARCHAR(30) NOT NULL,
  price_m DECIMAL(10,2) NULL,
  price_l DECIMAL(10,2) NULL,
  price_bottle DECIMAL(10,2) NULL,
  hot_allowed BOOLEAN NOT NULL DEFAULT TRUE,
  main BOOLEAN NOT NULL DEFAULT FALSE,
  color_tone ENUM('RED','ORANGE','YELLOW','GREEN','PURPLE','WHITE','CREAM','BROWN') NULL,
  recipe_steps TEXT NOT NULL,
  min_view_level ENUM('TRAINEE','STAFF','POS','POS_BACK','MANAGER','HQ') NOT NULL DEFAULT 'TRAINEE',
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  show_in_sale BOOLEAN NOT NULL DEFAULT TRUE,
  CHECK ((price_m IS NULL OR price_m >= 0) AND (price_l IS NULL OR price_l >= 0) AND (price_bottle IS NULL OR price_bottle >= 0)),
  kind VARCHAR(8) NOT NULL DEFAULT 'DRINK',
  CHECK (kind IN ('DRINK', 'GOODS')),
  CHECK (price_m IS NOT NULL OR price_l IS NOT NULL OR price_bottle IS NOT NULL)
);

-- 021：半成品與材料清單
CREATE TABLE prep_item (
  prep_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(30) NOT NULL,
  steps TEXT NULL,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  show_in_sale BOOLEAN NOT NULL DEFAULT TRUE,
  category VARCHAR(20) NULL,
  unit_note VARCHAR(50) NULL,
  unit_size DECIMAL(12,3) NULL,
  unit_size_unit VARCHAR(2) NULL,
  CONSTRAINT uq_prep_item_name UNIQUE (name)
);
-- 043：材料可以是原料（inventory_id）或另一個半成品（sub_prep_id），qty＝做一份半成品的用量；044：link＝停售連不連動
CREATE TABLE prep_item_ingredient (
  line_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  prep_id BIGINT NOT NULL,
  inventory_id BIGINT NULL,
  sub_prep_id BIGINT NULL,
  qty DECIMAL(11,3) NOT NULL DEFAULT 1,
  link BOOLEAN NOT NULL DEFAULT TRUE,
  CONSTRAINT fk_prep_ingredient_prep FOREIGN KEY (prep_id) REFERENCES prep_item(prep_id),
  CONSTRAINT fk_prep_ingredient_inventory FOREIGN KEY (inventory_id) REFERENCES inventory(inventory_id),
  CONSTRAINT fk_prep_ingredient_sub_prep FOREIGN KEY (sub_prep_id) REFERENCES prep_item(prep_id),
  CONSTRAINT uq_prep_ingredient_inventory UNIQUE (prep_id, inventory_id),
  CONSTRAINT uq_prep_ingredient_sub_prep UNIQUE (prep_id, sub_prep_id),
  CONSTRAINT chk_prep_ingredient_one CHECK ((inventory_id IS NULL) <> (sub_prep_id IS NULL)),
  CONSTRAINT chk_prep_ingredient_not_self CHECK (sub_prep_id IS NULL OR sub_prep_id <> prep_id),
  CONSTRAINT chk_prep_ingredient_qty CHECK (qty > 0)
);
CREATE TABLE product_recipe (
  line_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  product_id BIGINT NOT NULL,
  inventory_id BIGINT NULL,
  prep_id BIGINT NULL,
  sort_order INT NOT NULL DEFAULT 0,
  portions DECIMAL(8,2) NULL CHECK (portions > 0),
  liquid BOOLEAN NOT NULL DEFAULT FALSE,
  CONSTRAINT fk_product_recipe_product FOREIGN KEY (product_id) REFERENCES product(product_id),
  CONSTRAINT fk_product_recipe_inventory FOREIGN KEY (inventory_id) REFERENCES inventory(inventory_id),
  CONSTRAINT fk_product_recipe_prep FOREIGN KEY (prep_id) REFERENCES prep_item(prep_id),
  CONSTRAINT uq_product_recipe_inventory UNIQUE (product_id, inventory_id),
  CONSTRAINT uq_product_recipe_prep UNIQUE (product_id, prep_id),
  CONSTRAINT chk_product_recipe_one CHECK ((inventory_id IS NULL) <> (prep_id IS NULL))
);

CREATE TABLE topping (
  topping_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(30) NOT NULL UNIQUE,
  price DECIMAL(10,2) NOT NULL,
  inventory_id BIGINT NULL,
  prep_id BIGINT NULL,
  material_qty DECIMAL(11,3) NOT NULL DEFAULT 1,
  liquid_deduct DECIMAL(11,3) NOT NULL DEFAULT 0,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  show_in_sale BOOLEAN NOT NULL DEFAULT TRUE,
  max_qty INT NOT NULL DEFAULT 2,
  free BOOLEAN NOT NULL DEFAULT FALSE,
  FOREIGN KEY (inventory_id) REFERENCES inventory(inventory_id),
  FOREIGN KEY (prep_id) REFERENCES prep_item(prep_id),
  CHECK (price >= 0),
  CHECK (max_qty BETWEEN 1 AND 5),
  CHECK ((inventory_id IS NULL) <> (prep_id IS NULL))
);

CREATE TABLE conflict_rule (
  rule_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  rule_type ENUM('FORBID','AUTO_ADJUST','MAX_COUNT','MUTEX') NOT NULL,
  condition_json JSON NOT NULL,
  action_json JSON NOT NULL,
  message VARCHAR(200) NOT NULL,
  enabled BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE TABLE daily_shift (
  shift_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  business_date DATE NOT NULL,
  status ENUM('OPEN','CLOSED') NOT NULL DEFAULT 'OPEN',
  opened_by BIGINT NOT NULL,
  opened_at DATETIME(6) NOT NULL,
  petty_cash DECIMAL(10,2) NOT NULL,
  roles_json JSON NOT NULL,
  revenue_by_payment JSON NULL,
  cups INT NULL,
  expected_cash DECIMAL(10,2) NULL,
  counted_cash DECIMAL(10,2) NULL,
  diff_reason VARCHAR(255) NULL,
  closed_by BIGINT NULL,
  closed_at DATETIME(6) NULL,
  reopened_at DATETIME(6) NULL,
  cashier_staff_id BIGINT NULL,
  cashier_since DATETIME(6) NULL,
  FOREIGN KEY (cashier_staff_id) REFERENCES staff_account(staff_id),
  FOREIGN KEY (opened_by) REFERENCES staff_account(staff_id),
  FOREIGN KEY (closed_by) REFERENCES staff_account(staff_id),
  CONSTRAINT fk_daily_shift_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT uq_daily_shift_store_date UNIQUE (store_id, business_date),
  CHECK (petty_cash >= 0),
  CHECK (cups IS NULL OR cups >= 0),
  CHECK (expected_cash IS NULL OR expected_cash >= 0),
  CHECK (counted_cash IS NULL OR counted_cash >= 0),
  CONSTRAINT chk_daily_shift_closing CHECK ((status = 'OPEN' AND closed_by IS NULL AND closed_at IS NULL)
    OR (status = 'CLOSED' AND closed_at IS NOT NULL
      AND revenue_by_payment IS NOT NULL AND cups IS NOT NULL
      AND expected_cash IS NOT NULL
      AND ((counted_cash IS NOT NULL AND closed_by IS NOT NULL)
        OR (counted_cash IS NULL AND closed_by IS NULL AND diff_reason IS NOT NULL AND diff_reason IN ('系統逾午夜自動收班', '系統定時自動關店'))))),
  CHECK (counted_cash IS NULL OR expected_cash IS NULL OR counted_cash >= expected_cash
    OR (diff_reason IS NOT NULL AND CHAR_LENGTH(TRIM(diff_reason)) > 0))
);

CREATE TABLE pos_order (
  order_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  order_no VARCHAR(50) NOT NULL UNIQUE,
  business_date DATE NOT NULL,
  member_phone VARCHAR(20) NULL,
  source ENUM('DINE_IN','TAKE_OUT','PHONE_DELIVERY','UBER_EATS') NOT NULL,
  payment ENUM('CASH','CREDIT_CARD','LINE_PAY','UBER_EATS') NULL,
  payment_status VARCHAR(10) DEFAULT 'PAID' NOT NULL,
  paid_amount DECIMAL(10,2) DEFAULT 0 NOT NULL,
  refunded_amount DECIMAL(10,2) DEFAULT 0 NOT NULL,
  total DECIMAL(10,2) NOT NULL COMMENT 'Net retained amount; sum of non-cancelled, non-wasted items',
  received_cash DECIMAL(10,2) NULL,
  change_cash DECIMAL(10,2) NULL,
  status ENUM('PENDING','MAKING','DONE','PICKED_UP','CANCELLED') NOT NULL DEFAULT 'PENDING',
  distance DECIMAL(10,2) NULL,
  duration INT NULL,
  delivery_fee DECIMAL(10,2) NOT NULL DEFAULT 0,
  address_note VARCHAR(255) NULL,
  note VARCHAR(255) NULL,
  created_by BIGINT NOT NULL,
  cashier_staff_id BIGINT NULL,
  pickup_no INT NULL,
  platform_no VARCHAR(80) NULL UNIQUE,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  CONSTRAINT fk_order_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT fk_order_shift FOREIGN KEY (store_id, business_date) REFERENCES daily_shift(store_id, business_date),
  CONSTRAINT fk_order_member FOREIGN KEY (store_id, member_phone) REFERENCES member(store_id, phone) ON UPDATE CASCADE,
  FOREIGN KEY (created_by) REFERENCES staff_account(staff_id),
  FOREIGN KEY (cashier_staff_id) REFERENCES staff_account(staff_id),
  CONSTRAINT uq_order_pickup_no UNIQUE (store_id, business_date, pickup_no),
  INDEX idx_order_date_payment (store_id, business_date, payment),
  CHECK (total >= 0 AND delivery_fee >= 0),
  CHECK (distance IS NULL OR distance >= 0),
  CHECK (duration IS NULL OR duration >= 0),
  CHECK ((payment = 'CASH' AND received_cash IS NOT NULL AND change_cash IS NOT NULL
      AND received_cash >= paid_amount AND change_cash = received_cash - paid_amount + refunded_amount)
    OR (payment <> 'CASH' AND received_cash IS NULL AND change_cash IS NULL)
    OR (payment_status='UNPAID' AND payment IS NULL AND received_cash IS NULL AND change_cash IS NULL))
);

CREATE TABLE order_item (
  item_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_id BIGINT NOT NULL,
  product_id BIGINT NOT NULL,
  product_name VARCHAR(50) NOT NULL COMMENT 'Name at purchase',
  size ENUM('M','L','BOTTLE') NOT NULL,
  temp_ice ENUM('HOT','WARM','ROOM','ICE_FREE','NO_ICE','LIGHT','LESS','NORMAL','EXTRA') NOT NULL,
  sugar ENUM('NONE','S0_5','S1','S3','S5','S7','S10','EXTRA') NOT NULL,
  qty INT NOT NULL,
  unit_price DECIMAL(10,2) NOT NULL COMMENT 'Final per-cup price INCLUDING all toppings',
  status ENUM('PENDING','MAKING','DONE','PICKED_UP','CANCELLED','WASTED') NOT NULL DEFAULT 'PENDING',
  note VARCHAR(255) NULL,
  reason VARCHAR(255) NULL,
  photo_path VARCHAR(500) NULL,
  approved_by BIGINT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  FOREIGN KEY (order_id) REFERENCES pos_order(order_id),
  FOREIGN KEY (product_id) REFERENCES product(product_id),
  FOREIGN KEY (approved_by) REFERENCES staff_account(staff_id),
  INDEX idx_item_order_status (order_id, status),
  CHECK (qty > 0 AND unit_price >= 0),
  CHECK (status NOT IN ('CANCELLED','WASTED') OR (reason IS NOT NULL AND CHAR_LENGTH(TRIM(reason)) > 0)),
  CHECK (status <> 'WASTED' OR approved_by IS NOT NULL)
);

CREATE TABLE order_item_topping (
  order_topping_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  item_id BIGINT NOT NULL,
  topping_id BIGINT NOT NULL,
  topping_name VARCHAR(30) NOT NULL COMMENT 'Name at purchase',
  qty INT NOT NULL DEFAULT 1 COMMENT 'Portions of this topping per cup (039)',
  free_qty INT NOT NULL DEFAULT 0 COMMENT 'Portions charged 0 (046)',
  price_at_order DECIMAL(10,2) NOT NULL COMMENT 'Per-portion add-on price; already included in order_item.unit_price',
  CONSTRAINT uq_order_item_topping UNIQUE (item_id, topping_id),
  CHECK (qty >= 1),
  FOREIGN KEY (item_id) REFERENCES order_item(item_id),
  FOREIGN KEY (topping_id) REFERENCES topping(topping_id),
  CHECK (price_at_order >= 0)
);
-- 041：不用錢的客製選項
CREATE TABLE custom_option (
  option_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(30) NOT NULL UNIQUE,
  max_qty INT NOT NULL DEFAULT 1,
  sort_order INT NOT NULL DEFAULT 0,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  price_delta DECIMAL(10,2) NOT NULL DEFAULT 0,
  sizes VARCHAR(30) NULL,
  option_group VARCHAR(20) NULL,
  CHECK (max_qty BETWEEN 1 AND 5)
);
CREATE TABLE order_item_option (
  order_option_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  item_id BIGINT NOT NULL,
  option_id BIGINT NOT NULL,
  option_name VARCHAR(30) NOT NULL,
  qty INT NOT NULL DEFAULT 1,
  price_at_order DECIMAL(10,2) NOT NULL DEFAULT 0,
  CONSTRAINT uq_order_item_option UNIQUE (item_id, option_id),
  FOREIGN KEY (item_id) REFERENCES order_item(item_id),
  FOREIGN KEY (option_id) REFERENCES custom_option(option_id),
  CHECK (qty >= 1)
);
ALTER TABLE pos_order ADD COLUMN request_hash CHAR(64);
ALTER TABLE order_item ADD COLUMN deducted_inventory_json JSON;

ALTER TABLE order_item ADD material_cost DECIMAL(10,2);
ALTER TABLE order_item ADD refund_amount DECIMAL(10,2) DEFAULT 0 NOT NULL;

CREATE TABLE checklist_item (
  item_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NULL,
  name VARCHAR(50) NOT NULL,
  frequency ENUM('DAILY','WEEKLY') NOT NULL,
  target_count INT NOT NULL DEFAULT 1,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  created_by BIGINT NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  FOREIGN KEY (created_by) REFERENCES staff_account(staff_id),
  CONSTRAINT fk_checklist_item_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CHECK (target_count >= 1)
);

CREATE TABLE checklist_record (
  record_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  item_id BIGINT NOT NULL,
  staff_id BIGINT NOT NULL,
  period VARCHAR(10) NOT NULL,
  done_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  FOREIGN KEY (item_id) REFERENCES checklist_item(item_id),
  FOREIGN KEY (staff_id) REFERENCES staff_account(staff_id),
  CONSTRAINT fk_checklist_record_store FOREIGN KEY (store_id) REFERENCES store(store_id)
);
CREATE INDEX idx_checklist_record_period ON checklist_record(store_id, item_id, period);

CREATE TABLE shift_staff (
  shift_staff_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  business_date DATE NOT NULL,
  staff_id BIGINT NOT NULL,
  clock_in_at DATETIME(6) NOT NULL,
  clock_out_at DATETIME(6) NULL,
  clock_out_source VARCHAR(24) NULL,
  updated_by BIGINT NULL,
  updated_at DATETIME(6) NULL,
  CONSTRAINT fk_shift_staff_shift FOREIGN KEY (store_id, business_date) REFERENCES daily_shift(store_id, business_date),
  FOREIGN KEY (staff_id) REFERENCES staff_account(staff_id),
  FOREIGN KEY (updated_by) REFERENCES staff_account(staff_id),
  CHECK (clock_out_at IS NULL OR clock_out_at >= clock_in_at)
);
CREATE INDEX idx_shift_staff_on_duty ON shift_staff(store_id, business_date, staff_id, clock_out_at);

-- 064：打卡修改紀錄（店長修改、刪除打卡，重設打卡密碼）
CREATE TABLE shift_staff_audit_log (
  log_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  action VARCHAR(10) NOT NULL,
  shift_staff_id BIGINT NULL,
  staff_id BIGINT NOT NULL,
  business_date DATE NULL,
  old_clock_in_at DATETIME(6) NULL,
  old_clock_out_at DATETIME(6) NULL,
  new_clock_in_at DATETIME(6) NULL,
  new_clock_out_at DATETIME(6) NULL,
  reason VARCHAR(100) NOT NULL,
  changed_by BIGINT NOT NULL,
  changed_at DATETIME(6) NOT NULL,
  CONSTRAINT fk_shift_audit_store FOREIGN KEY (store_id) REFERENCES store (store_id),
  CONSTRAINT fk_shift_audit_staff FOREIGN KEY (staff_id) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_shift_audit_by FOREIGN KEY (changed_by) REFERENCES staff_account (staff_id),
  CONSTRAINT chk_shift_audit_action CHECK (action IN ('UPDATE', 'DELETE', 'PIN_RESET'))
);
CREATE INDEX idx_shift_audit_store ON shift_staff_audit_log(store_id, changed_at);

CREATE TABLE shift_template (
  template_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NULL,
  name VARCHAR(20) NOT NULL,
  start_time TIME NOT NULL,
  end_time TIME NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  CONSTRAINT fk_shift_template_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CHECK (end_time <> start_time)
);

CREATE TABLE staff_schedule (
  schedule_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  work_date DATE NOT NULL,
  staff_id BIGINT NOT NULL,
  template_id BIGINT NULL,
  start_time TIME NOT NULL,
  end_time TIME NOT NULL,
  note VARCHAR(100) NULL,
  created_by BIGINT NOT NULL,
  updated_at DATETIME(6) NOT NULL,
  FOREIGN KEY (staff_id) REFERENCES staff_account(staff_id),
  FOREIGN KEY (template_id) REFERENCES shift_template(template_id),
  FOREIGN KEY (created_by) REFERENCES staff_account(staff_id),
  CONSTRAINT fk_staff_schedule_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CHECK (end_time <> start_time)
);

CREATE TABLE schedule_week (
  week_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  week_start DATE NOT NULL,
  published_by BIGINT NOT NULL,
  published_at DATETIME(6) NOT NULL,
  modified_after_publish BOOLEAN NOT NULL DEFAULT FALSE,
  FOREIGN KEY (published_by) REFERENCES staff_account(staff_id),
  CONSTRAINT fk_schedule_week_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT uq_schedule_week_store UNIQUE (store_id, week_start)
);
CREATE INDEX idx_staff_schedule_date ON staff_schedule(store_id, work_date, staff_id);

CREATE TABLE staff_schedule_published (
  published_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  work_date DATE NOT NULL,
  staff_id BIGINT NOT NULL,
  template_id BIGINT NULL,
  start_time TIME NOT NULL,
  end_time TIME NOT NULL,
  note VARCHAR(100) NULL,
  FOREIGN KEY (staff_id) REFERENCES staff_account(staff_id),
  FOREIGN KEY (template_id) REFERENCES shift_template(template_id),
  CONSTRAINT fk_schedule_published_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CHECK (end_time <> start_time)
);
CREATE INDEX idx_schedule_published_date ON staff_schedule_published(store_id, work_date);

-- 015：排班標籤
CREATE TABLE schedule_tag (
  tag_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(20) NOT NULL,
  description VARCHAR(100) NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE
);
ALTER TABLE staff_schedule ADD COLUMN tag_ids VARCHAR(200) NULL;
ALTER TABLE staff_schedule_published ADD COLUMN tag_ids VARCHAR(200) NULL;
-- 僅由資料庫負責人確認後升級；本次未在 Aiven 執行。不要忽略錯誤重跑。
-- 原料損耗與訂單棄單分開：每次事件保存當時數量、成本、原因與操作者。
CREATE TABLE raw_material_wastage (
  wastage_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  business_date DATE NOT NULL,
  inventory_id BIGINT NOT NULL,
  quantity DECIMAL(12,2) NOT NULL,
  unit_cost DECIMAL(10,2) NULL,
  material_cost DECIMAL(10,2) NULL,
  reason VARCHAR(255) NOT NULL,
  from_warehouse BOOLEAN NOT NULL DEFAULT FALSE,
  reported_by BIGINT NOT NULL,
  reported_at DATETIME(6) NOT NULL,
  CONSTRAINT fk_raw_wastage_shift FOREIGN KEY (store_id, business_date) REFERENCES daily_shift(store_id, business_date),
  FOREIGN KEY (inventory_id) REFERENCES inventory(inventory_id),
  FOREIGN KEY (reported_by) REFERENCES staff_account(staff_id),
  CHECK (quantity > 0),
  CHECK ((unit_cost IS NULL AND material_cost IS NULL) OR
         (unit_cost >= 0 AND material_cost >= 0 AND unit_cost IS NOT NULL AND material_cost IS NOT NULL)),
  INDEX idx_raw_wastage_date (store_id, business_date)
);

-- 016／017：原料盤點紀錄（表頭／明細）
-- 018：盤點類型
CREATE TABLE inventory_count_type (
  type_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NULL,
  name VARCHAR(20) NOT NULL,
  input_mode VARCHAR(20) NOT NULL,
  all_items BOOLEAN NOT NULL DEFAULT FALSE,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  updated_by BIGINT NULL,
  updated_at DATETIME(6) NOT NULL,
  CONSTRAINT fk_count_type_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT fk_count_type_staff FOREIGN KEY (updated_by) REFERENCES staff_account(staff_id),
  CONSTRAINT chk_count_type_mode CHECK (input_mode IN ('PACK_AND_LOOSE', 'PACK_ONLY'))
);
CREATE TABLE inventory_count_type_item (
  type_id BIGINT NOT NULL,
  inventory_id BIGINT NOT NULL,
  PRIMARY KEY (type_id, inventory_id),
  CONSTRAINT fk_count_type_item_type FOREIGN KEY (type_id) REFERENCES inventory_count_type(type_id),
  CONSTRAINT fk_count_type_item_inventory FOREIGN KEY (inventory_id) REFERENCES inventory(inventory_id)
);
INSERT INTO inventory_count_type (type_id, name, input_mode, all_items, active, updated_at)
VALUES (1, '大盤', 'PACK_AND_LOOSE', TRUE, TRUE, CURRENT_TIMESTAMP(6));
ALTER TABLE inventory_count_type ALTER COLUMN type_id RESTART WITH 2;

CREATE TABLE inventory_count (
  count_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  request_id CHAR(36) NOT NULL,
  counted_by BIGINT NOT NULL,
  counted_at DATETIME(6) NOT NULL,
  note VARCHAR(255) NULL,
  type_id BIGINT NOT NULL,
  type_name VARCHAR(20) NOT NULL,
  input_mode VARCHAR(20) NOT NULL,
  CONSTRAINT uq_inventory_count_request_v2 UNIQUE (request_id),
  CONSTRAINT fk_inventory_count_staff FOREIGN KEY (counted_by) REFERENCES staff_account(staff_id),
  CONSTRAINT fk_inventory_count_type FOREIGN KEY (type_id) REFERENCES inventory_count_type(type_id),
  CONSTRAINT fk_inventory_count_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT chk_inventory_count_mode CHECK (input_mode IN ('PACK_AND_LOOSE', 'PACK_ONLY')),
  INDEX idx_inventory_count_at (store_id, counted_at)
);
CREATE TABLE inventory_count_line (
  count_id BIGINT NOT NULL,
  inventory_id BIGINT NOT NULL,
  counted_qty DECIMAL(12,2) NOT NULL,
  book_qty DECIMAL(12,2) NOT NULL,
  diff_qty DECIMAL(12,2) NOT NULL,
  unit_cost DECIMAL(10,2) NULL,
  PRIMARY KEY (count_id, inventory_id),
  CONSTRAINT fk_count_line_count FOREIGN KEY (count_id) REFERENCES inventory_count(count_id),
  CONSTRAINT fk_count_line_inventory FOREIGN KEY (inventory_id) REFERENCES inventory(inventory_id),
  CONSTRAINT chk_count_line_counted CHECK (counted_qty >= 0),
  CONSTRAINT chk_count_line_diff CHECK (diff_qty = counted_qty - book_qty),
  CONSTRAINT chk_count_line_cost CHECK (unit_cost IS NULL OR unit_cost >= 0)
);
-- 019：用大單位＋小單位顯示
ALTER TABLE inventory ADD COLUMN display_by_pack BOOLEAN NOT NULL DEFAULT FALSE;
-- 050：備料紀錄（只記錄，不扣庫存）
CREATE TABLE prep_batch (
  batch_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  business_date DATE NOT NULL,
  prep_id BIGINT NOT NULL,
  qty DECIMAL(10,2) NOT NULL,
  made_by BIGINT NOT NULL,
  recorded_by BIGINT NOT NULL,
  made_at DATETIME(6) NOT NULL,
  note VARCHAR(200) NULL,
  CONSTRAINT fk_prep_batch_prep FOREIGN KEY (prep_id) REFERENCES prep_item(prep_id),
  CONSTRAINT fk_prep_batch_made_by FOREIGN KEY (made_by) REFERENCES staff_account(staff_id),
  CONSTRAINT fk_prep_batch_recorded_by FOREIGN KEY (recorded_by) REFERENCES staff_account(staff_id),
  CONSTRAINT fk_prep_batch_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT chk_prep_batch_qty CHECK (qty > 0)
);
CREATE INDEX idx_prep_batch_date ON prep_batch (store_id, business_date, made_at);
-- 051：半成品報廢紀錄（只記錄，不扣庫存）
CREATE TABLE prep_waste (
  waste_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  store_id BIGINT NOT NULL,
  business_date DATE NOT NULL,
  prep_id BIGINT NOT NULL,
  qty DECIMAL(10,2) NOT NULL,
  wasted_by BIGINT NOT NULL,
  recorded_by BIGINT NOT NULL,
  wasted_at DATETIME(6) NOT NULL,
  note VARCHAR(200) NOT NULL,
  CONSTRAINT fk_prep_waste_prep FOREIGN KEY (prep_id) REFERENCES prep_item(prep_id),
  CONSTRAINT fk_prep_waste_wasted_by FOREIGN KEY (wasted_by) REFERENCES staff_account(staff_id),
  CONSTRAINT fk_prep_waste_recorded_by FOREIGN KEY (recorded_by) REFERENCES staff_account(staff_id),
  CONSTRAINT fk_prep_waste_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT chk_prep_waste_qty CHECK (qty > 0)
);
CREATE INDEX idx_prep_waste_date ON prep_waste (store_id, business_date, wasted_at);

-- 052：各店庫存與售完。沒有資料列＝照預設（帳面 0、販售中）。
-- 063：sold_out_until＝售完到哪一天（今日售完）；NULL＝永久售完。過了那一天自動算販售中。
CREATE TABLE store_inventory (
  store_id BIGINT NOT NULL,
  inventory_id BIGINT NOT NULL,
  book_qty DECIMAL(12,2) NOT NULL DEFAULT 0,
  safety_stock DECIMAL(12,2) NOT NULL DEFAULT 0,
  reported_qty DECIMAL(12,2) NULL,
  reported_by BIGINT NULL,
  reported_at DATETIME(6) NULL,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  sold_out_until DATE NULL,
  PRIMARY KEY (store_id, inventory_id),
  CONSTRAINT fk_store_inventory_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT fk_store_inventory_inventory FOREIGN KEY (inventory_id) REFERENCES inventory(inventory_id),
  CONSTRAINT fk_store_inventory_reported_by FOREIGN KEY (reported_by) REFERENCES staff_account(staff_id),
  CONSTRAINT chk_store_inventory_safety CHECK (safety_stock >= 0),
  CONSTRAINT chk_store_inventory_reported CHECK ((reported_qty IS NULL AND reported_by IS NULL AND reported_at IS NULL)
    OR (reported_qty IS NOT NULL AND reported_qty >= 0 AND reported_by IS NOT NULL AND reported_at IS NOT NULL))
);
CREATE TABLE store_prep (
  store_id BIGINT NOT NULL,
  prep_id BIGINT NOT NULL,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  sold_out_until DATE NULL,
  PRIMARY KEY (store_id, prep_id),
  CONSTRAINT fk_store_prep_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT fk_store_prep_prep FOREIGN KEY (prep_id) REFERENCES prep_item(prep_id)
);
CREATE TABLE store_product (
  store_id BIGINT NOT NULL,
  product_id BIGINT NOT NULL,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  sold_out_until DATE NULL,
  sold_out BOOLEAN NOT NULL DEFAULT FALSE,
  PRIMARY KEY (store_id, product_id),
  CONSTRAINT fk_store_product_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT fk_store_product_product FOREIGN KEY (product_id) REFERENCES product(product_id)
);
CREATE TABLE store_topping (
  store_id BIGINT NOT NULL,
  topping_id BIGINT NOT NULL,
  on_sale BOOLEAN NOT NULL DEFAULT TRUE,
  sold_out_until DATE NULL,
  PRIMARY KEY (store_id, topping_id),
  CONSTRAINT fk_store_topping_store FOREIGN KEY (store_id) REFERENCES store(store_id),
  CONSTRAINT fk_store_topping_topping FOREIGN KEY (topping_id) REFERENCES topping(topping_id)
);

-- 060：冰量表
CREATE TABLE liquid_setting (
  setting_key VARCHAR(20) PRIMARY KEY,
  amount DECIMAL(11,3) NOT NULL,
  CONSTRAINT chk_liquid_setting_amount CHECK (amount >= 0)
);

-- 065：進貨申請
CREATE TABLE purchase_request (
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
  closed_by BIGINT NULL,
  closed_at DATETIME(6) NULL,
  close_note VARCHAR(200) NULL,
  CONSTRAINT fk_purchase_store FOREIGN KEY (store_id) REFERENCES store (store_id),
  CONSTRAINT fk_purchase_requested_by FOREIGN KEY (requested_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_purchase_reviewed_by FOREIGN KEY (reviewed_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_purchase_shipped_by FOREIGN KEY (shipped_by) REFERENCES staff_account (staff_id),
  CONSTRAINT fk_purchase_received_by FOREIGN KEY (received_by) REFERENCES staff_account (staff_id),
  CONSTRAINT chk_purchase_status CHECK (status IN ('PENDING', 'APPROVED', 'PARTIAL', 'SHIPPED', 'RECEIVED', 'REJECTED', 'CANCELLED', 'CLOSED'))
);
CREATE INDEX idx_purchase_store ON purchase_request(store_id, requested_at);
CREATE INDEX idx_purchase_status ON purchase_request(status, requested_at);
CREATE TABLE purchase_request_line (
  line_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  request_id BIGINT NOT NULL,
  inventory_id BIGINT NOT NULL,
  requested_qty DECIMAL(12,2) NOT NULL,
  approved_qty DECIMAL(12,2) NULL,
  shipped_qty DECIMAL(12,2) NULL,
  received_qty DECIMAL(12,2) NULL,
  CONSTRAINT fk_purchase_line_request FOREIGN KEY (request_id) REFERENCES purchase_request (request_id),
  CONSTRAINT fk_purchase_line_inventory FOREIGN KEY (inventory_id) REFERENCES inventory (inventory_id),
  CONSTRAINT uq_purchase_line UNIQUE (request_id, inventory_id),
  CONSTRAINT chk_purchase_line_qty CHECK (requested_qty > 0 AND (approved_qty IS NULL OR approved_qty >= 0)
    AND (received_qty IS NULL OR received_qty >= 0))
);
-- 076：分批出貨（出貨單）
CREATE TABLE purchase_shipment (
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
  CONSTRAINT chk_shipment_status CHECK (status IN ('SHIPPED', 'RECEIVED'))
);
CREATE INDEX idx_shipment_request ON purchase_shipment(request_id);
CREATE TABLE purchase_shipment_line (
  shipment_line_id BIGINT PRIMARY KEY AUTO_INCREMENT,
  shipment_id BIGINT NOT NULL,
  request_line_id BIGINT NOT NULL,
  inventory_id BIGINT NOT NULL,
  shipped_qty DECIMAL(12,2) NOT NULL,
  received_qty DECIMAL(12,2) NULL,
  CONSTRAINT fk_shipment_line_shipment FOREIGN KEY (shipment_id) REFERENCES purchase_shipment (shipment_id),
  CONSTRAINT fk_shipment_line_request_line FOREIGN KEY (request_line_id) REFERENCES purchase_request_line (line_id),
  CONSTRAINT uq_shipment_line UNIQUE (shipment_id, request_line_id),
  CONSTRAINT chk_shipment_line_qty CHECK (shipped_qty > 0 AND (received_qty IS NULL OR received_qty >= 0))
);

-- 067：取料登記
CREATE TABLE material_withdrawal (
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
    OR (voided_at IS NOT NULL AND voided_by IS NOT NULL AND void_reason IS NOT NULL))
);
CREATE INDEX idx_withdrawal_store_date ON material_withdrawal(store_id, business_date);

-- 068：帳面異動紀錄
CREATE TABLE inventory_movement (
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
    ('WITHDRAW', 'WITHDRAW_VOID', 'PURCHASE_RECEIVE', 'COUNT', 'MANUAL_SET', 'MANUAL_DEDUCT', 'WASTAGE')),
  CONSTRAINT chk_movement_math CHECK (book_after = book_before + qty_change)
);
CREATE INDEX idx_movement_item ON inventory_movement (store_id, inventory_id, created_at);

-- 072：模擬電子發票
CREATE TABLE invoice_counter (
  track CHAR(2) PRIMARY KEY,
  next_no INT NOT NULL,
  CONSTRAINT chk_invoice_counter_no CHECK (next_no > 0)
);
CREATE TABLE invoice (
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
  CONSTRAINT chk_invoice_buyer CHECK (NOT (donate_code IS NOT NULL AND (carrier IS NOT NULL OR buyer_ban IS NOT NULL)))
);
CREATE INDEX idx_invoice_order ON invoice (order_id);
