package com.example.drinkshop.controller;

import com.example.drinkshop.exception.ApiException;
import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.service.CurrentStore;
import com.example.drinkshop.security.JwtService;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/** 登入：帳密正確就發 token，之後每個請求帶 Authorization: Bearer &lt;token&gt;。目前登入者資料仍用 GET /api/auth/me。 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    public record LoginRequest(@NotBlank(message = "請輸入帳號") String username,
                               @NotBlank(message = "請輸入密碼") String password) {}
    /** storeId、storeName、storeCode（052）：所屬分店；總部帳號是 null。 */
    /** closeTime（069）：這間店的結算時間（HH:mm，也是營業日的分界）；沒設定或總部是 null。 */
    public record StaffInfo(long staffId, String username, String name, String level,
                            Long storeId, String storeName, String storeCode, String closeTime) {}
    public record LoginResponse(String token, Instant expiresAt, StaffInfo staff) {}

    private final AuthenticationManager authenticationManager;
    private final JwtService jwt;
    private final PosRepository repo;
    private final CurrentStore stores;

    public AuthController(AuthenticationManager authenticationManager, JwtService jwt, PosRepository repo, CurrentStore stores) {
        this.authenticationManager = authenticationManager;
        this.jwt = jwt;
        this.repo = repo;
        this.stores = stores;
    }

    /** POST /api/auth/login */
    @PostMapping("/login")
    @SecurityRequirements
    LoginResponse login(@Valid @RequestBody LoginRequest request) {
        try {
            // BCrypt 比對密碼、檢查是否停用，都交給 Spring Security
            authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(request.username(), request.password()));
        } catch (AuthenticationException e) {
            // 帳號不存在、密碼錯、已停用都回同一句話，不讓人試出哪些帳號存在
            throw ApiException.unauthorized("帳號或密碼錯誤");
        }
        var staff = repo.staff(request.username()).orElseThrow(() -> ApiException.unauthorized("帳號或密碼錯誤"));
        var token = jwt.issue(staff.username(), staff.level());
        var store = staff.storeId() == null ? null : stores.store(staff.storeId());
        // 總部停用的分店（055）：帳號密碼正確也不能登入
        if (store != null && !store.active()) throw ApiException.forbidden(CurrentStore.DEACTIVATED);
        return new LoginResponse(token.value(), token.expiresAt(),
            new StaffInfo(staff.id(), staff.username(), staff.name(), staff.level(),
                staff.storeId(), store == null ? null : store.name(), store == null ? null : store.code(), closeTime(store)));
    }

    /** 營業日（069）。 */
    @org.springframework.beans.factory.annotation.Autowired
    private com.example.drinkshop.service.BusinessDay days;
    private String closeTime(CurrentStore.Store store) {
        if (store == null) return null;
        var t = days.cutoff(store.id());
        return t == null ? null : t.toString().substring(0, 5);
    }
}
