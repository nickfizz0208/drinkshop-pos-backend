package com.example.drinkshop;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import static com.example.drinkshop.TestLogin.login;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// 收銀員（070）：POS 前台選目前在班的人當收銀員（要打卡密碼），結帳時記在訂單上；下班後就沒有收銀員。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false", "pos.auto-close.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:cashier;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class CashierApiTest {
    private static final String PASSWORD="Test-password-123";
    @TestConfiguration
    static class TestClock {
        @Bean @Primary Clock fixedClock() { return Clock.fixed(Instant.parse("2026-10-28T03:00:00Z"),ZoneId.of("Asia/Taipei")); }
    }
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PasswordEncoder passwords;

    @BeforeEach
    void setup() {
        jdbc.execute("DROP ALL OBJECTS");
        new ResourceDatabasePopulator(new ClassPathResource("schema-h2.sql"),new ClassPathResource("data-h2.sql")).execute(dataSource);
        add(80,"k_front","POS 前台","POS",null); add(81,"k_back","POS 後台","POS_BACK",null);
        add(82,"k_wang","小王","STAFF","2468"); add(83,"k_lee","小李","STAFF","1357");
        // 小王在班、小李沒打卡
        jdbc.update("INSERT INTO shift_staff(store_id,business_date,staff_id,clock_in_at) VALUES (1,DATE '2026-10-28',82,TIMESTAMP '2026-10-28 09:00:00')");
    }
    private void add(int id,String username,String name,String level,String pin) {
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active,clock_pin_hash) VALUES (1,?,?,?,?,?,TRUE,?)",
            id,username,passwords.encode(PASSWORD),name,level,pin==null?null:passwords.encode(pin));
    }
    private ResultActions send(String user, MockHttpServletRequestBuilder req, String body) throws Exception {
        return mvc.perform(req.with(login(user,PASSWORD)).contentType(MediaType.APPLICATION_JSON).content(body));
    }
    private String order(String source) {
        return """
            {"requestId":"%s","source":"%s","payment":"CASH","receivedCash":100,
             "items":[{"productId":1,"size":"M","tempIce":"LESS","sugar":"S5","qty":1,"toppingIds":[],"optionIds":[]}]}
            """.formatted(UUID.randomUUID(),source);
    }

    @Test
    void frontPicksOnDutyCashierWithPinAndOrdersRecordIt() throws Exception {
        mvc.perform(get("/api/daily-shifts/cashier").with(login("k_front",PASSWORD)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.shiftOpen").value(true))
            .andExpect(jsonPath("$.cashier").value((Object) null))
            .andExpect(jsonPath("$.onDuty.length()").value(1)).andExpect(jsonPath("$.onDuty[0].name").value("小王"));
        // 沒設定收銀員：照樣可以結帳，收銀員是空的
        send("k_front",post("/api/orders"),order("TAKE_OUT")).andExpect(status().isOk());
        assertNull(jdbc.queryForObject("SELECT cashier_staff_id FROM pos_order ORDER BY order_id DESC LIMIT 1",Long.class));
        // 不在班的人不能選；打卡密碼要對
        send("k_front",post("/api/daily-shifts/cashier"),"{\"staffId\":83,\"pin\":\"1357\"}").andExpect(status().isConflict());
        send("k_front",post("/api/daily-shifts/cashier"),"{\"staffId\":82,\"pin\":\"0000\"}").andExpect(status().is4xxClientError());
        send("k_front",post("/api/daily-shifts/cashier"),"{\"staffId\":82,\"pin\":\"2468\"}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.cashier.name").value("小王")).andExpect(jsonPath("$.since").value("11:00"));
        send("k_front",post("/api/orders"),order("TAKE_OUT")).andExpect(status().isOk());
        assertEquals(82L,jdbc.queryForObject("SELECT cashier_staff_id FROM pos_order ORDER BY order_id DESC LIMIT 1",Long.class));
        long id=jdbc.queryForObject("SELECT MAX(order_id) FROM pos_order",Long.class);
        mvc.perform(get("/api/orders/"+id).with(login("k_front",PASSWORD))).andExpect(jsonPath("$.cashier_name").value("小王"));
        mvc.perform(get("/api/orders").with(login("k_front",PASSWORD))).andExpect(jsonPath("$[0].cashier_name").value("小王"));
        // POS 後台的單不記收銀員
        send("k_back",post("/api/orders"),order("DINE_IN")).andExpect(status().isOk());
        assertNull(jdbc.queryForObject("SELECT cashier_staff_id FROM pos_order ORDER BY order_id DESC LIMIT 1",Long.class));
        // 收銀員下班後就沒有收銀員
        jdbc.update("UPDATE shift_staff SET clock_out_at=TIMESTAMP '2026-10-28 10:30:00',clock_out_source='SELF' WHERE staff_id=82");
        mvc.perform(get("/api/daily-shifts/cashier").with(login("k_front",PASSWORD))).andExpect(jsonPath("$.cashier").value((Object) null));
        send("k_front",post("/api/orders"),order("TAKE_OUT")).andExpect(status().isOk());
        assertNull(jdbc.queryForObject("SELECT cashier_staff_id FROM pos_order ORDER BY order_id DESC LIMIT 1",Long.class));
        // 只有 POS 前台能設定
        send("k_back",post("/api/daily-shifts/cashier"),"{\"staffId\":82,\"pin\":\"2468\"}").andExpect(status().isForbidden());
    }

    @Test
    void browserReservationPayloadIsUnpaidAndNoteSurvivesReadback() throws Exception {
        String note = "[預約 2026-10-29 00:20]";
        String request = """
            {"requestId":"%s","source":"DINE_IN","payment":null,"unpaid":true,"note":"%s",
             "items":[{"productId":1,"size":"M","tempIce":"LESS","sugar":"S5","qty":1,"toppingIds":[],"optionIds":[]}]}
            """.formatted(UUID.randomUUID(),note);
        send("k_back",post("/api/orders"),request).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.payment_status").value("UNPAID"))
            .andExpect(jsonPath("$.note").value(note));
        long orderId=jdbc.queryForObject("SELECT MAX(order_id) FROM pos_order",Long.class);
        mvc.perform(get("/api/orders/"+orderId).with(login("k_front",PASSWORD))).andExpect(status().isOk())
            .andExpect(jsonPath("$.note").value(note));
    }
}
