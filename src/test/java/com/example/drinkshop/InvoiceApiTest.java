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

// 模擬電子發票（072）：結帳開立、稍後收款才開、取消一杯作廢重開、全部取消只作廢、號碼依序不重複。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:invoice_api;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
    "pos.order.complete-on-checkout=true", "pos.invoice.track=TS"
})
@AutoConfigureMockMvc
class InvoiceApiTest {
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

    private JsonNode send(org.springframework.test.web.servlet.RequestBuilder request) throws Exception {
        return json.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
    private JsonNode create(boolean unpaid,InvoiceInfo invoice) throws Exception {
        var request=new Create(UUID.randomUUID(),Source.TAKE_OUT,unpaid?null:Payment.LINE_PAY,null,null,null,null,null,null,
            List.of(item(1,1),item(3,1)),unpaid,invoice);
        return send(post("/api/orders").with(login("test_staff",PASSWORD)).contentType("application/json").content(json.writeValueAsBytes(request)));
    }
    private JsonNode cancel(long orderId,Long itemId) throws Exception {
        String path=itemId==null?"/api/orders/"+orderId+"/cancel":"/api/orders/"+orderId+"/items/"+itemId+"/cancel";
        return send(post(path).with(login("test_staff",PASSWORD)).contentType("application/json").content("{\"reason\":\"客人改單\"}"));
    }

    @Test void paidOrderIssuesInvoiceWithBuyerBanAndNumbersAreSequential() throws Exception {
        var first=create(false,new InvoiceInfo("12345678",null,null));
        var invoices=first.get("invoices");
        assertEquals(1,invoices.size());
        var invoice=invoices.get(0);
        assertEquals("ISSUED",invoice.get("status").asText());
        assertEquals("TS00000001",invoice.get("invoice_no").asText());
        assertEquals("11510",invoice.get("period").asText()); // 115 年 9～10 月
        assertEquals(first.get("total").asInt(),invoice.get("amount").asInt());
        assertEquals(invoice.get("amount").asInt(),invoice.get("sales_amount").asInt()+invoice.get("tax_amount").asInt());
        assertEquals("12345678",invoice.get("buyer_ban").asText());
        assertTrue(invoice.get("printed").asBoolean());
        assertEquals(2,invoice.get("items_json").size());
        assertEquals(4,invoice.get("random_code").asText().length());

        var second=create(false,null);
        assertEquals("TS00000002",second.get("invoices").get(0).get("invoice_no").asText());
        assertTrue(second.get("invoices").get(0).get("buyer_ban").isNull());
    }

    @Test void carrierInvoiceIsNotPrintedAndInvalidCombinationIsRejected() throws Exception {
        var order=create(false,new InvoiceInfo(null,"/ABC1234",null));
        assertFalse(order.get("invoices").get(0).get("printed").asBoolean());
        assertEquals("/ABC1234",order.get("invoices").get(0).get("carrier").asText());
        // 統編＋捐贈不行：不建單
        int before=jdbc.queryForObject("SELECT COUNT(*) FROM pos_order",Integer.class);
        var bad=new Create(UUID.randomUUID(),Source.TAKE_OUT,Payment.LINE_PAY,null,null,null,null,null,null,List.of(item(1,1)),false,
            new InvoiceInfo("12345678",null,"919"));
        mvc.perform(post("/api/orders").with(login("test_staff",PASSWORD)).contentType("application/json").content(json.writeValueAsBytes(bad)))
            .andExpect(status().isBadRequest());
        assertEquals(before,jdbc.queryForObject("SELECT COUNT(*) FROM pos_order",Integer.class));
    }

    @Test void unpaidOrderGetsInvoiceOnlyWhenCollected() throws Exception {
        var order=create(true,null);
        assertEquals(0,order.get("invoices").size());
        long id=order.get("order_id").asLong();
        var paid=send(post("/api/orders/"+id+"/collect").with(login("test_staff",PASSWORD)).contentType("application/json")
            .content("{\"payment\":\"LINE_PAY\",\"invoice\":{\"donateCode\":\"919\"}}"));
        var invoice=paid.get("invoices").get(0);
        assertEquals("919",invoice.get("donate_code").asText());
        assertFalse(invoice.get("printed").asBoolean());
        assertEquals(paid.get("total").asInt(),invoice.get("amount").asInt());
    }

    @Test void cancellingOneCupVoidsAndReissuesAndCancellingAllOnlyVoids() throws Exception {
        var order=create(false,new InvoiceInfo("12345678",null,null));
        long id=order.get("order_id").asLong();
        long firstItem=order.get("items").get(0).get("item_id").asLong();
        var afterOne=cancel(id,firstItem);
        var invoices=afterOne.get("invoices");
        assertEquals(2,invoices.size());
        var reissued=invoices.get(0); var voided=invoices.get(1);
        assertEquals("ISSUED",reissued.get("status").asText());
        assertEquals("VOID",voided.get("status").asText());
        assertEquals("客人改單",voided.get("void_reason").asText());
        assertEquals(reissued.get("invoice_id").asLong(),voided.get("replaced_by").asLong());
        assertEquals(afterOne.get("total").asInt(),reissued.get("amount").asInt());
        assertEquals("12345678",reissued.get("buyer_ban").asText()); // 重開沿用原本的統編
        assertEquals(1,reissued.get("items_json").size());

        var afterAll=cancel(id,null);
        for(var invoice:afterAll.get("invoices")) assertEquals("VOID",invoice.get("status").asText());
        assertEquals(2,afterAll.get("invoices").size());
        // 重送取消不會再多開或多作廢
        assertEquals(2,cancel(id,null).get("invoices").size());
    }
}
