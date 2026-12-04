package com.example.drinkshop;

import com.example.drinkshop.dto.OrderRequests.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import javax.sql.DataSource;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.example.drinkshop.TestLogin.login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// 非飲料商品（073）：購物袋等照樣能點、算錢、開發票；但不能加料、不進製作區、發票不寫杯型，總部改價至少 1 元。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:goods_api;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
    "pos.order.complete-on-checkout=true", "pos.invoice.track=TS"
})
@AutoConfigureMockMvc
class GoodsApiTest {
    private static final String PASSWORD="Test-password-123";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder passwords;

    @TestConfiguration
    static class TestClock {
        @Bean @Primary Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-10-28T03:00:00Z"),ZoneId.of("Asia/Taipei"));
        }
    }

    @BeforeEach
    void setup() throws Exception {
        try(var connection=dataSource.getConnection()) {
            assertTrue(connection.getMetaData().getURL().startsWith("jdbc:h2:mem:"));
        }
        jdbc.execute("DROP ALL OBJECTS");
        new ResourceDatabasePopulator(new ClassPathResource("schema-h2.sql"),new ClassPathResource("data-h2.sql")).execute(dataSource);
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,10,'test_staff',?,'門市 POS','POS',TRUE)",passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (NULL,11,'test_hq',?,'總部','HQ',TRUE)",passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO product(product_id,name,category,price_m,hot_allowed,recipe_steps,kind) VALUES (900,'購物袋','其他',1,FALSE,'','GOODS')");
    }

    // 飲料照一般點法；商品的溫度甜度只是送單格式需要（前端固定送常溫、無糖），後端不檢查
    private Item item(long product,int qty,List<Long> toppings) {
        return product==900 ? new Item(product,Size.M,TempIce.ROOM,Sugar.NONE,qty,toppings,null)
            : new Item(product,Size.M,TempIce.LESS,Sugar.S5,qty,toppings,null);
    }
    private org.springframework.test.web.servlet.ResultActions order(List<Item> items) throws Exception {
        var request=new Create(UUID.randomUUID(),Source.TAKE_OUT,Payment.LINE_PAY,null,null,null,null,null,null,items,false,null);
        return mvc.perform(post("/api/orders").with(login("test_staff",PASSWORD)).contentType("application/json").content(json.writeValueAsBytes(request)));
    }

    @Test void goodsAreChargedAndInvoicedWithoutSizeButNotOnBoard() throws Exception {
        var created=json.readTree(order(List.of(item(1,1,List.of()),item(900,2,List.of()))).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        // 明細帶 kind；購物袋 2 個 × 1 元算進總額
        var kinds=new java.util.ArrayList<String>();
        for(var i:created.get("items")) kinds.add(i.get("kind").asText());
        assertEquals(List.of("DRINK","GOODS"),kinds);
        // 發票：購物袋那行沒有杯型
        var lines=created.get("invoices").get(0).get("items_json");
        assertTrue(lines.get(0).has("size"));
        assertEquals("購物袋",lines.get(1).get("name").asText());
        assertFalse(lines.get(1).has("size"));
        assertEquals(created.get("total").asInt(),created.get("invoices").get(0).get("amount").asInt());
        // 製作區只有飲料
        var board=json.readTree(mvc.perform(get("/api/orders/board").with(login("test_staff",PASSWORD)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1,board.get(0).get("items").size());
        // 菜單帶 kind
        mvc.perform(get("/api/menu").with(login("test_staff",PASSWORD)))
            .andExpect(jsonPath("$.products[?(@.product_id==900)].kind").value("GOODS"));
    }

    @Test void goodsCannotHaveToppings() throws Exception {
        order(List.of(item(900,1,List.of(1L)))).andExpect(status().isBadRequest());
    }

    @Test void goodsPriceMustBeAtLeastOneDollar() throws Exception {
        mvc.perform(put("/api/hq-materials/products/900/prices").with(login("test_hq",PASSWORD)).contentType("application/json")
            .content("{\"priceM\":0}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/hq-materials/products/900/prices").with(login("test_hq",PASSWORD)).contentType("application/json")
            .content("{\"priceM\":2}")).andExpect(status().isOk()).andExpect(jsonPath("$.kind").value("GOODS"));
        // 飲料可以 0 元（例如活動贈飲），不受這個限制
        mvc.perform(put("/api/hq-materials/products/1/prices").with(login("test_hq",PASSWORD)).contentType("application/json")
            .content("{\"priceM\":0}")).andExpect(status().isOk());
    }
}
