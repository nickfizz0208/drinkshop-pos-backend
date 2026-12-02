-- 066：門市 POS 分成前台（POS）、後台（POS_BACK）兩種共用帳號
-- 僅由資料庫負責人確認後執行。可以重複執行（已經有 POS_BACK 就等於沒改）。
-- 這版後端需要 066，請先執行再部署。
--
-- POS（前台）：只能點餐、訂單管理（含開關班、訂單報廢）、售完管理。
-- POS_BACK（後台）：打卡上下班、備料、售完管理、外送點餐。
-- 兩種都是共用帳號，不是真人：開關班、備料、打卡時要選在職員工。
-- 有些資料庫已經手動加過 POS_BACK，這支讓每個人的資料庫一致。

SET NAMES utf8mb4;

ALTER TABLE staff_account
  MODIFY level ENUM('TRAINEE','STAFF','POS','POS_BACK','MANAGER','HQ') NOT NULL;
ALTER TABLE product
  MODIFY min_view_level ENUM('TRAINEE','STAFF','POS','POS_BACK','MANAGER','HQ') NOT NULL DEFAULT 'TRAINEE';
