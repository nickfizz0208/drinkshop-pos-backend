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

// 結帳就完成（pos.order.complete-on-checkout=true）：已收款直接完成、未收款收款後完成、取消一律直接取消（含已完成）。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:complete_on_checkout;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
    "pos.order.complete-on-checkout=true"
})
@AutoConfigureMockMvc
class CompleteOnCheckoutTest {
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
    }

    private Item item(long product,int qty) { return new Item(product,Size.M,TempIce.LESS,Sugar.S5,qty,List.of(),null); }

    private JsonNode create(boolean unpaid) throws Exception {
        var request=new Create(UUID.randomUUID(),Source.TAKE_OUT,unpaid?null:Payment.LINE_PAY,null,null,null,null,null,null,List.of(item(1,1),item(3,1)),unpaid);
        return json.readTree(mvc.perform(post("/api/orders").with(login("test_staff",PASSWORD))
            .contentType("application/json").content(json.writeValueAsBytes(request)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    @Test void paidOrderIsCompletedRightAway() throws Exception {
        var order=create(false);
        assertEquals("PICKED_UP",order.get("status").asText());
        for(var i:order.get("items")) assertEquals("PICKED_UP",i.get("status").asText());
    }

    @Test void unpaidOrderCompletesWhenCollected() throws Exception {
        var order=create(true);
        long id=order.get("order_id").asLong();
        assertEquals("PENDING",order.get("status").asText());
        // 沒收錢不能直接完成
        mvc.perform(post("/api/orders/"+id+"/complete").with(login("test_staff",PASSWORD))).andExpect(status().isConflict());
        mvc.perform(post("/api/orders/"+id+"/collect").with(login("test_staff",PASSWORD)).contentType("application/json")
                .content("{\"payment\":\"LINE_PAY\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PICKED_UP"))
            .andExpect(jsonPath("$.items[0].status").value("PICKED_UP"));
    }

    @Test void completedOrderCanBeCancelledWithRefundAndIsNotWasted() throws Exception {
        var order=create(false);
        long id=order.get("order_id").asLong();
        long line=order.get("items").get(0).get("item_id").asLong();
        mvc.perform(post("/api/orders/"+id+"/items/"+line+"/cancel").with(login("test_staff",PASSWORD)).contentType("application/json")
                .content(json.writeValueAsBytes(new Cancel("顧客取消",null,null))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("CANCELLED"))
            .andExpect(jsonPath("$.items[0].approved_by").value(10))
            .andExpect(jsonPath("$.items[1].status").value("PICKED_UP"))
            .andExpect(jsonPath("$.status").value("PICKED_UP"));
        assertTrue(jdbc.queryForObject("SELECT refunded_amount FROM pos_order WHERE order_id=?",java.math.BigDecimal.class,id).signum()>0);
        // 整單取消：剩下的也取消，整單變 CANCELLED，沒有 WASTED
        mvc.perform(post("/api/orders/"+id+"/cancel").with(login("test_staff",PASSWORD)).contentType("application/json")
                .content(json.writeValueAsBytes(new Cancel("顧客取消",null,null))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM order_item WHERE order_id=? AND status='WASTED'",Integer.class,id));
    }

    @Test void completeFinishesOldPaidOrdersStillInProgress() throws Exception {
        var order=create(false);
        long id=order.get("order_id").asLong();
        // 模擬改版前留下來的訂單：還在待製作、製作中
        jdbc.update("UPDATE order_item SET status='MAKING' WHERE order_id=?",id);
        jdbc.update("UPDATE pos_order SET status='MAKING' WHERE order_id=?",id);
        mvc.perform(post("/api/orders/"+id+"/complete").with(login("test_staff",PASSWORD)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PICKED_UP"));
    }
}
