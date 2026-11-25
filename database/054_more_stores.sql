-- 054：新增 9 間分店，加上前鎮店共 10 間，分散在各區域：
--   北部：基隆店（基隆市）、板橋店（新北市）
--   中部：逢甲店（臺中市）、西螺店（雲林縣）
--   南部：前鎮店（已有）、鳳山店（高雄市）、安平店（臺南市）
--   東部：花蓮店（花蓮縣）、臺東店（臺東縣）
--   離島：馬公店（澎湖縣）
-- 僅由資料庫負責人確認後執行；需要先執行 053（要用 store.city）。可以重複執行（代碼已存在就跳過）。
--
-- 分店代碼會放在新訂單編號前面（例如 FS-…），不能重複。
-- 座標 lat／lng 是外送路線起點，還沒確認先留空（沒填會用後端設定的 pos.store.lat／lng），之後請用正確座標更新：
--   UPDATE store SET lat = …, lng = … WHERE code = 'FS';
-- 新分店沒有庫存、停售資料列＝帳面 0、照常販售。員工帳號要另外新增，並設定 store_id。

SET NAMES utf8mb4;

INSERT INTO store (code, name, city)
SELECT 'FS', '鳳山店', '高雄市' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM store WHERE code = 'FS');

INSERT INTO store (code, name, city)
SELECT 'XL', '西螺店', '雲林縣' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM store WHERE code = 'XL');

INSERT INTO store (code, name, city)
SELECT 'KL', '基隆店', '基隆市' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM store WHERE code = 'KL');

INSERT INTO store (code, name, city)
SELECT 'BQ', '板橋店', '新北市' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM store WHERE code = 'BQ');

INSERT INTO store (code, name, city)
SELECT 'FJ', '逢甲店', '臺中市' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM store WHERE code = 'FJ');

INSERT INTO store (code, name, city)
SELECT 'AP', '安平店', '臺南市' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM store WHERE code = 'AP');

INSERT INTO store (code, name, city)
SELECT 'HL', '花蓮店', '花蓮縣' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM store WHERE code = 'HL');

INSERT INTO store (code, name, city)
SELECT 'TT', '臺東店', '臺東縣' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM store WHERE code = 'TT');

INSERT INTO store (code, name, city)
SELECT 'MG', '馬公店', '澎湖縣' FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM store WHERE code = 'MG');

SELECT store_id, code, name, city, active FROM store ORDER BY store_id;
