# POS 點餐與棄單 API（第一階段）

最新收退款與成本約定見 [PAYMENT_AND_WASTAGE.md](PAYMENT_AND_WASTAGE.md)，以下早期範例以現在收款為主。

本階段只做你負責的 POS 流程。會員地圖、菜單編輯、員工管理、手機配方及正式日結介面由其他模組後續接入。
技術：Spring Boot 3.5.16、Java 21、Gradle 8.14.3、Spring JDBC、MySQL。
使用 Controller → Service → Repository 分層，SQL 對應既有表；沒有 JPA/Hibernate 自動建表，也沒有分散式元件。
Package 為 `com.example.drinkshop`，專案僅包含 POS 程式與測試。

## 啟動

於後端根目錄執行：

```powershell
& .\scripts\start-pos.ps1 -Build
```

或 Eclipse 重新整理 Gradle 專案後執行 `DrinkshopApplication`，工作目錄須為後端根目錄。
預設只監聽 `127.0.0.1:8083`。`GET http://localhost:8083/api/health` 應回傳 `status=UP`。

本機 `.pos-local.properties` 已排除於 Git，包含本機資料庫設定與本機測試密碼及 PIN。
請自行在本機查看，不要把檔案貼上 GitHub。組員請依 TEAM_QUICKSTART.md 設定自己的環境。

- 店員：`staff`
- 店長：`manager`
- 兩個帳號的測試密碼：本機檔案的 `pos.demo.password`。
- 目前取消／棄單不使用 PIN 或店長授權，記錄有效登入的操作員工。
- 原本 `demo_staff`、`demo_manager` 仍停用，不會被啟用或覆寫。

目前使用 **HTTP Basic**，每個請求帶員工帳密；Postman 選 Authorization → Basic Auth。
這是可獨立測試的帳號介面，尚未實作 JWT 登入／登出頁，後續可和帳號組員整合。
伺服器每次查資料庫檢查帳號與在職狀態，身份不接受 request body 指定。
目前只供本機開發；外部部署前須加入 HTTPS、合適的登入機制與嘗試次數限制。

本機開啟 `pos.demo.enabled=true` 時，第一次啟動只新增不存在的兩個測試帳號，使用 BCrypt 密碼雜湊。
不覆寫既有帳號、不重新啟用離職帳號。若今天沒有開班紀錄，建立底金 2000 的測試開班；已關帳的日期不重新開啟。
這個選項預設為 false，不能當成正式開班 API。

## 資料庫

既有 `drinkshop_pos` 已套用 `004_pos_api.sql` 及 `005_team_er_alignment.sql`，不需再執行。
最新 ER 圖在 [database-er.mmd](database-er.mmd)，可直接貼到 Mermaid Live Editor。
ID 保留 BIGINT，避免縮小既有主鍵；金額與關聯依團隊 ER 圖調整。
它保留 10 張表，新增兩欄：

- `pos_order.request_hash`：檢查同 requestId 是否帶不同內容。
- `order_item.deducted_inventory_json`：記錄此筆明細實際總扣料量，取消時精確回補。

005 將各金額改為 `DECIMAL(10,2)`；明細加料使用 `order_topping_id` 自增主鍵，另保留 `(item_id,topping_id)` 唯一限制。
距離改名為 `distance`（公尺，最多兩位小數），時間為 `duration`（整數秒）。
新環境依序執行 `001_schema.sql`、`002_demo_data.sql`、`004_pos_api.sql`、`005_team_er_alignment.sql`、`006_demo_ingredient_costs.sql`，再依新文件套用 007。各支只執行一次，已存在資料庫不可重跑 001。
程式不自動執行建表或 migration，只連線至設定的 POS 資料庫。
資料庫帳號密碼可用 `POS_DB_USERNAME`、`POS_DB_PASSWORD`；URL 可用 `POS_DB_URL`。本機忽略檔的直接設定會覆蓋這些預設值，臨時覆蓋可用 `SPRING_DATASOURCE_*`。

## API 清單

除 health 外都需要有效員工的 Basic Auth。
請求欄位採 camelCase，既有資料列回應採 snake_case；金額為新台幣元、最多兩位小數，Java 使用 BigDecimal 精確計算；距離公尺、時間秒。
金額上限為 99999999.99，超過範圍或精度會拒絕，不自動四捨五入。
成功直接回傳物件或陣列（HTTP 200）；失敗為 `{"success":false,"message":"中文原因"}`。

| 方法與路徑 | 用途 |
| --- | --- |
| GET `/api/health` | 應用與資料庫連線檢查 |
| GET `/api/auth/me` | 取得目前員工 ID、姓名、等級；不回傳密碼／PIN |
| GET `/api/menu` | 已上架飲料及加料，不回傳配方 |
| GET `/api/rules` | 前端需要的規則、條件、動作、提示 |
| GET `/api/orders?date=2026-10-28` | 營業日訂單列表；未帶日期預設台灣今天 |
| GET `/api/orders/{id}` | 訂單、明細與加料 |
| POST `/api/orders/{id}/collect` | 未付款單稍後收款 |
| POST `/api/orders` | 結帳、後端計價、儲存訂單與扣料 |
| POST `/api/orders/{id}/items/{itemId}/status` | 推進製作狀態 |
| POST `/api/orders/{id}/items/{itemId}/cancel` | 取消整筆明細（包含該筆全部杯數） |
| POST `/api/orders/{id}/cancel` | 取消整張訂單所有尚未取消的明細 |
| POST `/api/orders/{id}/items/{itemId}/photo` | multipart 的 `file` 欄位，上傳一張損耗照片 |
| GET `/api/orders/{id}/items/{itemId}/photo` | 登入後取得 PNG 照片 |

菜單只查詢上架商品，尚未提供菜單編輯或獨立售完欄位。
目前沒有配送運費計價介面，結帳的運費為 0；距離、車程及當次地址備註可傳入，但不保留歷史完整地址。

### 建立訂單

同一張訂單包含多筆明細，每筆相同規格可有多杯。以下兩杯大紅茶加珍珠，每杯 40，再加一杯中奶茶加茶凍 50，總共 130。

```json
{
  "requestId": "bdb1ec14-bb1a-42c0-8e6e-56ab65dcb491",
  "source": "TAKE_OUT",
  "payment": "CASH",
  "receivedCash": 200,
  "note": "測試訂單",
  "items": [
    {"productId": 1, "size": "L", "tempIce": "LESS", "sugar": "S5", "qty": 2, "toppingIds": [1], "note": "兩杯相同"},
    {"productId": 3, "size": "M", "tempIce": "NORMAL", "sugar": "S10", "qty": 1, "toppingIds": [2]}
  ]
}
```

前端每次「新結帳」產生一個 UUID `requestId`，同一次請求逾時重試必須使用原 UUID 及相同內容。
同一員工、同 requestId、同內容只建一張訂單；換內容或員工重用 UUID 回 409。
不要傳 `total`、`unitPrice`、`staffId`；後端不接受未定義欄位，避免誤以為可以指定價格或身份。
`unit_price` 已含加料，不可再將 `price_at_order` 加到小計。
同一種加料可以加多份（039）：`toppingIds` 裡同一個 ID 放兩次，例如 `[1,1]`。上限（040）：每種加料看菜單的 `toppings[].max_qty`，一杯全部加起來最多 5 份，超過回 400。
客製選項（041）：菜單的 `options[]`（`option_id`、`name`、`max_qty`）是不用錢的選項；送單在品項加 `optionIds`（用法跟 `toppingIds` 一樣，可省略）。訂單明細的 `options[]` 有 `option_name`、`qty`。訂單明細的 `toppings[].qty` 是份數，`price_at_order` 是一份的價格。
組合與首份免費（046）：菜單的 `products[].main`、`toppings[].free`；分類是奶茶、鮮奶的飲品，照 `toppingIds` 順序第一份 free 加料不用錢，訂單明細的 `toppings[].free_qty` 是免費的份數。

可選值：

- source：`DINE_IN / TAKE_OUT / PHONE_DELIVERY / UBER_EATS`
- payment：`CASH / CREDIT_CARD / LINE_PAY`；Uber Eats 僅作為訂單來源，新單不可選為付款方式。歷史資料的付款標記仍保留。
- size：`M / L`
- tempIce（溫度冰量，038）：`HOT / WARM / ROOM / ICE_FREE / NO_ICE / LIGHT / LESS / NORMAL / EXTRA`（熱、溫、常溫、完全去冰、去冰、微冰、少冰、正常冰、多冰）
- sugar（038）：`NONE / S0_5 / S1 / S3 / S5 / S7 / S10 / EXTRA`（無糖、0.5～10 分、多糖）
- qty：1～100；每張最多 100 筆明細；額外加料目前每種一次，不支援半份／雙倍。

選填欄位：`memberPhone`、`distance`、`duration`、`addressNote`、`note`。
舊請求名稱 `distanceM`、`durationSeconds` 暫時作為輸入別名保留；回應一律為 `distance`、`duration`。
`receivedCash` 可傳 `200.25`；JSON 金額維持 number，前端顯示時可格式化為兩位小數。
非現金付款不要帶 `receivedCash`。會員電話必須已存在，否則回傳 404「找不到此會員電話，請先建立會員」。會員的新增、查詢、修改見 [MEMBER_API.md](MEMBER_API.md)；地圖查詢尚未實作。
付款方式僅記錄人工收款結果，**沒有實際串接信用卡、LINE Pay 或 UberEats 收款／退款**。

### 狀態與棄單

狀態 API 只接受相鄰推進：`PENDING → MAKING → DONE → PICKED_UP`。

整單操作：POST `/api/orders/{id}/status`，同樣傳 `{"status":"MAKING"}`、`DONE` 或 `PICKED_UP`。
MAKING 只推進待製作品項；DONE 只推進製作中品項。取消、損耗、已完成或已取餐品項不倒退。
整單取餐須所有保留品項皆 DONE／PICKED_UP 且已收款；後端一次交易更新，不會部分成功。逐項狀態 API 繼續保留供分批處理。

```json
{"status":"MAKING"}
```

取消 API：

```json
{"reason":"客人取消","refundAmount":0}
```

若明細是 `PENDING`，取消後變 `CANCELLED` 並依實際扣料快照回補。
`MAKING` 或 `DONE` 由有效登入員工直接轉損耗，不需 PIN：

```json
{"reason":"已製作但客人棄單","refundAmount":0}
```

通過後變 `WASTED`、以 approved_by 記錄實際登入的操作員工，不回補庫存。`PICKED_UP` 不提供本階段退款操作。
同一明細重複取消不重複回補；整單取消中任何一筆不合法，整張操作回滾。
同規格兩杯若只取消其中一杯，尚未提供拆分功能；目前取消的是該明細全部杯數。
已日結的營業日不能新增或修改訂單；跨日退款／補退不在本版。

取消 API 可明確指定不退款（refundAmount=0）或部分／全額退款；正數代表已由店員完成人工退款的記錄。未付款退款只能為零。
取消後 `total` 為保留品項金額；淨收款應用 paid_amount − refunded_amount，不再用 total。原品項價格保存在明細。
現金單的 `received_cash` 保留原實收，`change_cash` 是累計退還現金（原找零＋退款），不要誤認為只含最初找零。
這個簡化版沒有退款交易流水，不能當完整金流帳務。

### 照片

先取消轉成 WASTED，再以 multipart `file` 上傳 JPEG／PNG。
限制原檔 5 MB、1200 萬像素、每筆一張；不支援 HEIC、PDF、SVG 或任意檔案。
後端檢查實際圖片並轉成 PNG，用隨機名稱存於 `uploads/wastage`，不接受使用者提供路徑。
透過有登入驗證的 photo API 讀取，不公開整個 uploads 目錄。
前端已有拍照選圖／預覽／上傳畫面，相機仍需實機測試。

## 交易與驗證

- 同一營業日鎖定 `daily_shift` 再操作，先採簡單序列化結帳；相關日結／盤點組員未來也必須遵守共同鎖定順序。
- 庫存依 ID 排序鎖定後檢查，**本階段庫存不足回 409、阻擋結帳**；這是目前避免負庫存的實作選擇，團隊若採只提醒需一致調整資料庫限制。
- 訂單、明細、加料及扣料在同一交易，任何失敗全部回滾。
- 前端依規則反灰／退選，後端遇到違規內容回 400，不在結帳時偷偷改客人的選項。
- 不支援的條件／規則不會靜默跳過，回 409 請檢查規則資料。JSON 規則契約參照目前 seed。

測試指令：

```powershell
.\gradlew.bat --gradle-user-home "$env:USERPROFILE\.gradle" test bootJar
```

整合測試使用 H2 記憶體資料庫，不修改本機 MySQL。
`scripts/verify_mysql_api.py` 額外以隨機名稱建立獨立 MySQL 測試庫，啟動實際 HTTP 服務驗證後清除該測試庫；不操作現有 POS 訂單。
H2 DDL 是基礎 schema 加 004／005 的測試用鏡像，未來修改 MySQL DDL 也要同步測試檔。
目前 36 項 H2 整合測試通過；實際 MySQL／HTTP 檢查亦涵蓋小數計價、現金找零與退款、獨立加料主鍵和距離／時間改名。
`100`、`100.0`、`100.00` 的現金值會正規化為相同請求身份；保留舊欄位雜湊格式，避免原有重送識別失效。

Boot 3 與 Gradle 8 的組合依官方需求選定：[Spring Boot 3.5 system requirements](https://docs.spring.io/spring-boot/3.5/system-requirements.html)。

## 既有資料庫升級至團隊 ER 圖

本機已完成，不用再跑。其他同樣使用 001＋004 的環境，先停止 API，再執行 `scripts/align_team_er.py`。
腳本先檢查舊 schema 與金額範圍，以 mysqldump 備份至已被 Git 忽略的 `build/db-backups/`，再套用 005。
會比對所有表的既有資料（只忽略新增代理主鍵，數值依精確值比較）。
MySQL DDL 不支援整批回滾；若遇到非預期的部分升級狀態，腳本會停止，不自行刪除資料或重跑。
資料庫備份包含帳號雜湊，不要提交或公開。

啟動腳本會把 JAR 複製至 build/runtime 的獨立目錄再執行，避免重建 bootJar 破壞舊 JVM 的類別載入。已在執行時會明確拒絕另啟服務，請先停止舊服務再重啟。

已套用 006／007；新單保存成本快照，訂單詳情回傳收款、退款與成本欄位，見 PAYMENT_AND_WASTAGE.md。

目前團隊流程不使用 PIN：舊 Cancel 請求的 managerUsername／managerPin 僅為相容舊客戶端保留，不參與授權或指定操作身份，前端不再傳送。approved_by 是已製作棄單的登入操作人，不能解讀為店長核准。

## 備料（050）

- `GET /api/prep-batches/preps`：可以登記的半成品（`prepId`、`name`、`category`）。
- `GET /api/prep-batches?date=YYYY-MM-DD`：某一天的備料，不給日期＝今天；回傳 `businessDate`、`rows[]`（備料，新的在前）、`wastes[]`（半成品報廢，051）、`summary[]`（各半成品 `made` 做了、`used` 訂單用了、`wasted` 倒掉、`remaining` 剩下，只是參考）。
- `POST /api/prep-batches/waste`：`{ "prepId": 1, "qty": 1, "wastedBy": 31, "note": "放太久" }`，`wastedBy` 規則和 `madeBy` 一樣，`note`（原因）必填。
- `POST /api/prep-batches`：`{ "prepId": 1, "qty": 4, "madeBy": 31, "note": "茶葉換新批" }`。POS 共用帳號必填 `madeBy`（在職員工）；個人帳號不用給，一律記成自己。`qty` 大於 0、最多兩位小數，`note` 最多 200 字。
- 權限：門市 POS、TRAINEE、STAFF、MANAGER；HQ 不行。只做紀錄，不扣庫存。

## 總部報表細項

- `GET /api/hq-reports?mode=day|month|range&date=&year=&month=&from=&to=&storeId=&storeIds=`（只限 HQ）：總覽報表。`mode=range` 用 `from`～`to`（含頭尾，最多 92 天；只有一天時走勢圖是各時段，跨年時日期標籤加年份）；回應都會帶實際期間 `from`、`to`。`storeId`／`storeIds`（逗號分隔）都不給＝全部分店合計。回應的 `byStore` 列出同期間每間分店的 `revenue`、`orderCount`、`totalCups`、`wastedCups`、`rawWastageCost`（依營收由高到低，沒有營業的分店也列出、數字為 0；有給 `storeId` 時只有那間）。
- `GET /api/hq-reports/stores`（只限 HQ）：分店清單（`storeId`、`code`、`name`、`active`），給報表篩選用。
- 總部分店管理（055，只限 HQ）：`GET /api/hq-stores`（清單：員工數 `staffCount`、今天開班 `todayShift`）、`GET /api/hq-stores/{id}`（資料＋修改紀錄 `logs`）、`POST /api/hq-stores`（新增：`code` 2～10 碼英數、`name`、`city` 必填，`address`、`phone`、`lat`、`lng` 選填）、`PUT /api/hq-stores/{id}`（修改，代碼不能改）、`PUT /api/hq-stores/{id}/active`（`{"active":false,"reason":"…"}` 停用要寫原因，`true` 重新啟用）、`GET /api/hq-stores/cities`（22 縣市與區域）、`GET /api/hq-stores/geocode?address=`（HERE 地址轉座標，只回傳不存檔）。停用的分店：該店帳號登入與 `/api/auth/me` 回 403，門市 API 一律 403。
- 總部原料、半成品主檔（只限 HQ）：`GET/POST /api/hq-materials/inventories`、`PUT /api/hq-materials/inventories/{id}`（`name`、`baseUnit` 必填；`packUnit` 和 `perPack` 一起填或一起留空；`displayByPack` 要有包裝單位；`unitCost` 每基本單位；`onSale`＝總部上架、`showInSale`）；`GET/POST /api/hq-materials/preps`、`PUT /api/hq-materials/preps/{id}`（`ingredients` 整份換掉，每列 `inventoryId` 或 `subPrepId` 擇一、`qty` > 0、`link` 停售連動；不能用自己、不能重複、不能繞圈、最多 3 層）；`GET /api/hq-materials/categories`。不提供刪除，不用了就把 `onSale` 改成 false。清單附 `usedInPreps`、`usedInRecipes`、`usedInToppings`。
- `GET /api/hq-reports/details?from=YYYY-MM-DD&to=YYYY-MM-DD&category=&source=&size=`（只限 HQ）：飲品、冷熱、甜度統計。不給日期＝今天，最多 92 天；只算有效的杯（訂單沒取消、品項不是取消或報廢）。（另可加 `storeId` 只看單一分店）
- 回傳：`totalCups`、`totalRevenue`、`prevTotalCups`（上一期＝往前同樣天數）、`products[]`（`cups`、`revenue`、`prevCups`，以及這杯的 `sizes`、`tempIce`、`sugar` 分布）、整體的 `sizes`、`tempIce`、`sugar`、`cross[]`（冷熱 × 甜度，0 杯不列）、`trendBy`（一天＝`hour`，多天＝`date`）、`trend[]`、`categories`，以及 `toppings`（`toppedCups` 有加料的杯數、`totalPortions`、`revenue` 實收、`freePortions`／`freeValue` 首份免費、`prevPortions`，`items[]` 每種加料的份數、實收、首份免費、上一期份數與 `topProducts` 最常加在哪幾杯）。另外 `options`（客製選項，041）：`optionCups` 至少用了一個客製的杯數，`items[]` 每個選項（依 `option_id` 統計、顯示目前名稱）的 `cups`、`prevCups`、`products[]`（是哪些飲品用的：`cups`、`productCups` 那杯飲品的總杯數）與 `trend[]`；`products[].options` 是每杯飲品用了哪些客製。
