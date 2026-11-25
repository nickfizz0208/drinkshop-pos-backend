package com.example.drinkshop.service;

import com.example.drinkshop.entity.Staff;
import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.Optional;

/**
 * 目前登入的人是哪一間分店（052）。門市的資料（訂單、日結、打卡、班表、庫存、停售……）一律只看、只改這間店的。
 * 總部帳號沒有分店：門市功能一律回 403，總部只看報表。
 * 排程（自動下班、逾時收班）沒有登入的人，要自己一間一間店跑，不會用到這裡。
 */
@Component
public class CurrentStore {
    /** 分店的基本資料；code 是訂單編號的前綴；lat、lng 是外送路線的起點（沒設定是 null）；active＝FALSE 是總部停用（055）。 */
    public record Store(long id, String code, String name, java.math.BigDecimal lat, java.math.BigDecimal lng, boolean active) {}

    /** 停用分店的帳號：不能登入、門市功能一律拒絕。 */
    public static final String DEACTIVATED = "這間分店已停用，無法使用門市功能，請聯絡總部";

    private static final String CACHE = CurrentStore.class.getName() + ".store";
    private final PosRepository repo;

    public CurrentStore(PosRepository repo) { this.repo = repo; }

    /** 目前分店；總部或沒有分店的帳號 → 403。 */
    public Store require() {
        return find().orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "總部帳號沒有門市，請到總部報表查看各店資料"));
    }

    /** 這位員工的分店；總部帳號 → 403。服務直接拿登入帳號名稱時用這個（不必經過 HTTP 請求）。 */
    public Store of(Staff staff) {
        if (staff.storeId() == null) throw new ApiException(HttpStatus.FORBIDDEN, "總部帳號沒有門市，請到總部報表查看各店資料");
        return requireActive(store(staff.storeId()));
    }

    /** 目前分店編號；總部 → 403。 */
    public long id() { return require().id(); }

    /** 目前分店；總部帳號回傳 empty。同一個請求只查一次資料庫。 */
    public Optional<Store> find() {
        var attributes = RequestContextHolder.getRequestAttributes();
        if (attributes != null && attributes.getAttribute(CACHE, RequestAttributes.SCOPE_REQUEST) instanceof Store cached)
            return Optional.of(cached);
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null) throw new ApiException(HttpStatus.UNAUTHORIZED, "請重新登入");
        var store = repo.staff(auth.getName()).map(Staff::storeId).map(this::store).map(CurrentStore::requireActive);
        if (store.isPresent() && attributes != null) attributes.setAttribute(CACHE, store.get(), RequestAttributes.SCOPE_REQUEST);
        return store;
    }

    /**
     * 「總部統一＋各店自訂」的項目（檢查表項目、班別樣板、盤點類型）新增時記在誰名下：
     * 總部帳號 → null（總部共用，每間店都看得到）；店長 → 自己的店。其他人 → 403。
     */
    public Long ownerForManaging(Staff staff) {
        if ("HQ".equals(staff.level())) return null;
        if ("MANAGER".equals(staff.level()) && staff.storeId() != null) return staff.storeId();
        throw ApiException.forbidden("只有店長或總部可以執行這個操作");
    }

    /** 只能改自己名下的：總部改總部共用的，店長改自己店的；店長不能改總部共用的。 */
    public void requireOwner(Long itemStoreId, Staff staff, String what) {
        Long owner = ownerForManaging(staff);
        if (java.util.Objects.equals(owner, itemStoreId)) return;
        if (itemStoreId == null) throw ApiException.forbidden("這是總部共用的" + what + "，只有總部可以修改");
        throw ApiException.missing("找不到這個" + what);
    }

    /** 停用的分店 → 403。 */
    private static Store requireActive(Store store) {
        if (!store.active()) throw ApiException.forbidden(DEACTIVATED);
        return store;
    }

    /** 依編號查分店（不檢查停用；登入、報表等要自己判斷）。 */
    public Store store(long storeId) {
        var row = repo.one("SELECT store_id, code, name, lat, lng, active FROM store WHERE store_id=?", storeId);
        return new Store(storeId, (String) row.get("code"), (String) row.get("name"),
            decimal(row.get("lat")), decimal(row.get("lng")), Boolean.TRUE.equals(row.get("active")) || Integer.valueOf(1).equals(row.get("active")));
    }

    private static java.math.BigDecimal decimal(Object value) {
        return value == null ? null : new java.math.BigDecimal(value.toString());
    }
}
