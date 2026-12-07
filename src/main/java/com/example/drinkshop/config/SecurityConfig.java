package com.example.drinkshop.config;

import com.example.drinkshop.repository.PosRepository;
import com.example.drinkshop.security.JwtAuthenticationFilter;
import com.example.drinkshop.security.JwtService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.*;
import java.util.List;

/**
 * 員工登入與 API 權限：POST /api/auth/login 用帳密換 JWT，之後每次請求帶 Authorization: Bearer
 * <token>。
 */
@Configuration
public class SecurityConfig {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    // 從員工資料表載入密碼雜湊、等級與在職狀態；明文密碼由 BCrypt 比對。
    @Bean
    UserDetailsService users(PosRepository repo) {
        return username -> {
            var staff = repo.staff(username).orElseThrow(() -> new UsernameNotFoundException("帳號不存在"));
            return User.withUsername(staff.username()).password(staff.passwordHash())
                    .roles(staff.level()).disabled(!staff.active()).build();
        };
    }

    // 登入 API 用：以員工資料表 + BCrypt 驗證帳密（只在登入時比對一次，之後靠 token）
    @Bean
    AuthenticationManager authenticationManager(UserDetailsService users, PasswordEncoder encoder) {
        var provider = new DaoAuthenticationProvider(users);
        provider.setPasswordEncoder(encoder);
        return new ProviderManager(provider);
    }

    /**
     * 允許哪些前端網址跨來源呼叫；CORS 不等於登入授權，每個請求仍要帶 token。
     * 預設是本機和區網（192.168.x.x、10.x.x.x、172.x.x.x）的 4200 埠：櫃台電腦用 npm run start:lan 開前端，
     * 平板、手機在同一個 Wi-Fi 打 http://櫃台電腦IP:4200 就能連（前端再轉給本機後端，後端仍只聽 127.0.0.1）。
     * 要改就在 .pos-local.properties 設 pos.cors.allowed-origin-patterns，逗號分隔，* 可代表任意字元。
     */
    @org.springframework.beans.factory.annotation.Value("${pos.cors.allowed-origin-patterns:"
            + "http://localhost:4200,http://127.0.0.1:4200,http://192.168.*:4200,http://10.*:4200,http://172.*:4200}")
    private List<String> allowedOriginPatterns;

    @Bean
    CorsConfigurationSource cors() {
        var cors = new CorsConfiguration();
        cors.setAllowedOriginPatterns(allowedOriginPatterns.stream().map(String::trim).filter(p -> !p.isEmpty()).toList());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        cors.setAllowCredentials(false);
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }

    // STATELESS：後端不靠登入 Session；文件、health、登入與預檢免登入，其餘 /api 都需驗證。
    // 這版 API 由前端明確帶 Authorization，不使用 Cookie Session，CSRF 設定依此設計。
    @Bean
    SecurityFilterChain security(HttpSecurity http, JwtService jwt, UserDetailsService users) throws Exception {
        return http.csrf(c -> c.disable()).cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new JwtAuthenticationFilter(jwt, users), UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(e -> e.authenticationEntryPoint((request, response, ex) -> {
                    // 沒帶 token、token 過期或竄改、帳號已停用
                    response.setStatus(401);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write("{\"success\":false,\"message\":\"請重新登入\"}");
                }).accessDeniedHandler((request, response, ex) -> {
                    response.setStatus(403);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write("{\"success\":false,\"message\":\"沒有操作權限\"}");
                }))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/api/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**",
                                "/v3/api-docs.yaml")
                        .permitAll()
                        // 刪除會員：只限店長、總部（MemberService 也會再檢查一次）
                        .requestMatchers(HttpMethod.DELETE, "/api/members/*").hasAnyRole("MANAGER", "HQ")
                        .requestMatchers(HttpMethod.POST, "/api/wastages/order-item/*").hasRole("POS")
                        // 門市共用帳號分前台、後台（066）：
                        //   POS（前台）：點餐、訂單管理、開關班、售完管理。
                        //   POS_BACK（後台）：打卡上下班、備料、售完管理、外送點餐（下單、會員、外送路線）。
                        // 店長、總部用個人帳號也不行，要到 POS 機上操作。
                        .requestMatchers(HttpMethod.POST, "/api/daily-shifts/*/reconcile").hasRole("MANAGER")
                        // 店長的對帳紀錄（每月清單）
                        .requestMatchers(HttpMethod.GET, "/api/daily-shifts/history").hasRole("MANAGER")
                        .requestMatchers(HttpMethod.GET, "/api/daily-shifts/{date:[0-9]{4}-[0-9]{2}-[0-9]{2}}").hasAnyRole("POS", "POS_BACK", "MANAGER")
                        // 上面那行讓後台查得到今天開班沒（外送點餐、打卡都要先開班）；開關班本身只限前台
                        .requestMatchers("/api/daily-shifts", "/api/daily-shifts/**").hasRole("POS")
                        .requestMatchers("/api/orders", "/api/orders/**",
                                "/api/members", "/api/members/**", "/api/route", "/api/route/address", "/api/geo/reverse")
                        .hasAnyRole("POS", "POS_BACK")
                        .requestMatchers("/api/shift-staff/clock-in", "/api/shift-staff/clock-out", "/api/shift-staff/on-duty")
                        .hasRole("POS_BACK")
                        // 今日打卡狀態：所有登入帳號都能看（POS 機打卡要知道開班沒、誰在班；一般員工只看得到在班的人和自己）
                        .requestMatchers(HttpMethod.GET, "/api/shift-staff/today").authenticated()
                        // 盤點審核、盤點類型的新增修改：只限店長、總部（查看在下面，個人帳號都可以）
                        .requestMatchers(HttpMethod.POST, "/api/inventory-counts/*/approve").hasAnyRole("MANAGER", "HQ")
                        .requestMatchers(HttpMethod.POST, "/api/inventory-counts/types").hasAnyRole("MANAGER", "HQ")
                        .requestMatchers(HttpMethod.PUT, "/api/inventory-counts/types/*").hasAnyRole("MANAGER", "HQ")
                        // 原料報廢回報：原料報廢登記、每日與每月損耗紀錄只限店員、店長的個人帳號（報廢記在員工本人名下；POS 共用帳號不行）
                        .requestMatchers(HttpMethod.POST, "/api/wastages/raw-material").hasAnyRole("STAFF", "MANAGER")
                        .requestMatchers(HttpMethod.GET, "/api/wastages/daily-summary").hasAnyRole("STAFF", "MANAGER")
                        .requestMatchers(HttpMethod.HEAD, "/api/wastages/daily-summary").hasAnyRole("STAFF", "MANAGER")
                        .requestMatchers(HttpMethod.GET, "/api/wastages/monthly-summary")
                        .hasAnyRole("STAFF", "MANAGER", "HQ")
                        // 停售管理：查看與設定都只限門市 POS、店長；原料、半成品的分類（029）只限店長
                        .requestMatchers(HttpMethod.PUT, "/api/sale-status/categories").hasRole("MANAGER")
                        .requestMatchers("/api/sale-status", "/api/sale-status/**").hasAnyRole("POS", "POS_BACK", "MANAGER")
                        // 櫃台與個人帳號可查看配方，店長與總部可編輯，總部可查詢全部半成品與原料以增減配方材料。
                        .requestMatchers(HttpMethod.GET, "/api/recipes/materials").hasRole("HQ")
                        .requestMatchers(HttpMethod.PUT, "/api/recipes/{productId:[0-9]+}").hasAnyRole("MANAGER", "HQ")
                        // 066：POS 前台、後台不看配方頁（清單、分類）；但訂單管理的「看配方」要讀單一飲品，所以單筆照常
                        .requestMatchers(HttpMethod.GET, "/api/recipes/{productId:[0-9]+}")
                        .hasAnyRole("POS", "POS_BACK", "TRAINEE", "STAFF", "MANAGER", "HQ")
                        .requestMatchers(HttpMethod.HEAD, "/api/recipes/{productId:[0-9]+}")
                        .hasAnyRole("POS", "POS_BACK", "TRAINEE", "STAFF", "MANAGER", "HQ")
                        .requestMatchers(HttpMethod.GET, "/api/recipes", "/api/recipes/categories")
                        .hasAnyRole("TRAINEE", "STAFF", "MANAGER", "HQ")
                        .requestMatchers(HttpMethod.HEAD, "/api/recipes", "/api/recipes/categories")
                        .hasAnyRole("TRAINEE", "STAFF", "MANAGER", "HQ")
                        .requestMatchers("/api/recipes", "/api/recipes/**").denyAll()
                        // 打卡紀錄與盤點保留個人帳號權限。
                        .requestMatchers("/api/shift-staff", "/api/shift-staff/**",
                                "/api/inventory-counts", "/api/inventory-counts/**")
                        .hasAnyRole("TRAINEE", "STAFF", "MANAGER", "HQ")
                        // 物料消耗統計：只限店長與總部查看
                        .requestMatchers("/api/inventory-consumption", "/api/inventory-consumption/**")
                        .hasAnyRole("MANAGER", "HQ")
                        // 總部營運報表（日／月營收、熱銷排行）：只限 HQ 總部帳號查看
                        .requestMatchers("/api/hq-reports", "/api/hq-reports/**")
                        .hasRole("HQ")
                        // 門市營收報表：店長看自己店（和總部報表同格式）
                        .requestMatchers("/api/store-reports", "/api/store-reports/**")
                        .hasRole("MANAGER")
                        // 總部分店管理（055）：只限 HQ
                        .requestMatchers("/api/hq-stores", "/api/hq-stores/**")
                        .hasRole("HQ")
                        // 取料登記（067）：POS 後台、店長
                        .requestMatchers("/api/material-withdrawals", "/api/material-withdrawals/**").hasAnyRole("POS_BACK", "MANAGER")
                        // 帳面異動紀錄（068）：店長看自己店的
                        .requestMatchers("/api/inventory-movements", "/api/inventory-movements/**").hasRole("MANAGER")
                        // 店面管理（069）：自動關店時間、員工帳號，只限店長
                        .requestMatchers("/api/store-manage", "/api/store-manage/**").hasRole("MANAGER")
                        // 倉庫・庫存總覽（068）：只限店長
                        .requestMatchers("/api/warehouse", "/api/warehouse/**").hasRole("MANAGER")
                        // 進貨申請（065）：店長申請、取消、收貨；總部核准、退回、出貨、看紀錄
                        .requestMatchers("/api/purchase-requests", "/api/purchase-requests/**").hasRole("MANAGER")
                        .requestMatchers("/api/hq-purchase-requests", "/api/hq-purchase-requests/**").hasRole("HQ")
                        // 總部原料、半成品主檔：只限 HQ
                        .requestMatchers("/api/hq-materials", "/api/hq-materials/**")
                        .hasRole("HQ")
                        // 備料（050）：POS 後台共用帳號與店員、店長等個人帳號都可以登記；POS 前台、總部不用（066）
                        .requestMatchers("/api/prep-batches", "/api/prep-batches/**")
                        .hasAnyRole("POS_BACK", "TRAINEE", "STAFF", "MANAGER")
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().denyAll())
                .build();
    }
}
