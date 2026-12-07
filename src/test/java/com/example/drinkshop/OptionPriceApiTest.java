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
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import static com.example.drinkshop.TestLogin.login;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// 客製選項價格差（075）：環保杯 −5（中、大杯）、回購瓶 −10（瓶裝），同一組只能選一個，每杯最低 0 元；總部管理客製選項。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false", "pos.auto-close.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:optionprice;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class OptionPriceApiTest {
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
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,80,'o_front',?,'POS 前台','POS',TRUE)",passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (NULL,81,'o_hq',?,'總部','HQ',TRUE)",passwords.encode(PASSWORD));
        jdbc.update("UPDATE product SET price_bottle=70 WHERE product_id=1");
        jdbc.update("INSERT INTO custom_option(option_id,name,max_qty,sort_order,price_delta,sizes,option_group) VALUES (10,'環保杯',1,90,-5,'M,L','自備容器'),(11,'回購瓶',1,91,-10,'BOTTLE','自備容器'),(12,'大折扣',1,92,-100,NULL,NULL)");
    }
    private ResultActions send(String user, MockHttpServletRequestBuilder req, String body) throws Exception {
        return mvc.perform(req.with(login(user,PASSWORD)).contentType(MediaType.APPLICATION_JSON).content(body));
    }
    private ResultActions order(String size, int qty, String optionIds) throws Exception {
        return send("o_front",post("/api/orders"),"""
            {"requestId":"%s","source":"TAKE_OUT","payment":"CASH","receivedCash":1000,
             "items":[{"productId":1,"size":"%s","tempIce":"LESS","sugar":"S5","qty":%d,"toppingIds":[],"optionIds":[%s]}]}
            """.formatted(UUID.randomUUID(),size,qty,optionIds));
    }
    private BigDecimal lastUnitPrice() {
        return jdbc.queryForObject("SELECT unit_price FROM order_item ORDER BY item_id DESC LIMIT 1",BigDecimal.class);
    }

    @Test
    void discountsAreChargedPerCupAndRecorded() throws Exception {
        // 中杯 25 − 環保杯 5 ＝ 20，兩杯 40
        order("M",2,"10").andExpect(status().isOk()).andExpect(jsonPath("$.total").value(40.0));
        assertEquals(0,new BigDecimal("20").compareTo(lastUnitPrice()));
        assertEquals(0,new BigDecimal("-5").compareTo(jdbc.queryForObject("SELECT price_at_order FROM order_item_option ORDER BY order_option_id DESC LIMIT 1",BigDecimal.class)));
        // 瓶裝 70 − 回購瓶 10 ＝ 60
        order("BOTTLE",1,"11").andExpect(status().isOk());
        assertEquals(0,new BigDecimal("60").compareTo(lastUnitPrice()));
        // 容量不對、同一組選兩個
        order("BOTTLE",1,"10").andExpect(status().isBadRequest());
        order("M",1,"11").andExpect(status().isBadRequest());
        order("M",1,"10,11").andExpect(status().isBadRequest());
        // 最多折到 0 元
        order("M",1,"12").andExpect(status().isOk());
        assertEquals(0,BigDecimal.ZERO.compareTo(lastUnitPrice()));
        // 菜單帶出價格差、容量、群組
        mvc.perform(get("/api/menu").with(login("o_front",PASSWORD)))
            .andExpect(jsonPath("$.options[?(@.option_id==10)].price_delta").value(-5.0))
            .andExpect(jsonPath("$.options[?(@.option_id==10)].sizes").value("M,L"))
            .andExpect(jsonPath("$.options[?(@.option_id==10)].option_group").value("自備容器"));
    }

    @Test
    void hqManagesOptions() throws Exception {
        mvc.perform(get("/api/hq-materials/options").with(login("o_hq",PASSWORD))).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.optionId==10)].sizes[0]").value("M"));
        send("o_hq",post("/api/hq-materials/options"),"{\"name\":\"自備吸管\",\"priceDelta\":-1,\"maxQty\":1,\"sizes\":[],\"group\":\"\"}")
            .andExpect(status().isCreated()).andExpect(jsonPath("$.priceDelta").value(-1)).andExpect(jsonPath("$.sizes.length()").value(0))
            .andExpect(jsonPath("$.group").value((Object) null)).andExpect(jsonPath("$.active").value(true));
        send("o_hq",post("/api/hq-materials/options"),"{\"name\":\"自備吸管\",\"priceDelta\":0,\"maxQty\":1}").andExpect(status().isConflict());
        send("o_hq",post("/api/hq-materials/options"),"{\"name\":\"x\",\"priceDelta\":1.5,\"maxQty\":1}").andExpect(status().isBadRequest());
        send("o_hq",post("/api/hq-materials/options"),"{\"name\":\"x\",\"priceDelta\":1,\"maxQty\":1,\"sizes\":[\"XL\"]}").andExpect(status().isBadRequest());
        send("o_hq",put("/api/hq-materials/options/10"),"{\"name\":\"環保杯\",\"priceDelta\":-3,\"maxQty\":1,\"sizes\":[\"M\",\"L\",\"BOTTLE\"],\"group\":\"自備容器\",\"active\":false}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.priceDelta").value(-3)).andExpect(jsonPath("$.sizes.length()").value(0)).andExpect(jsonPath("$.active").value(false));
        mvc.perform(get("/api/hq-materials/options").with(login("o_front",PASSWORD))).andExpect(status().isForbidden());
    }
}
