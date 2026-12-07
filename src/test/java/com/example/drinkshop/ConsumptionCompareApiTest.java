package com.example.drinkshop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import javax.sql.DataSource;
import static com.example.drinkshop.TestLogin.login;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// 消耗分析：預估用量（照配方）vs 實際取料（作廢的不算）、報廢；只限店長、只算自己店。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false", "pos.auto-close.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:consumptioncompare;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class ConsumptionCompareApiTest {
    private static final String PASSWORD="Test-password-123";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PasswordEncoder passwords;
    @Autowired ObjectMapper json;

    @BeforeEach
    void setup() {
        jdbc.execute("DROP ALL OBJECTS");
        new ResourceDatabasePopulator(new ClassPathResource("schema-h2.sql"),new ClassPathResource("data-h2.sql")).execute(dataSource);
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,90,'c_mgr',?,'店長','MANAGER',TRUE),(1,91,'c_staff',?,'店員','STAFF',TRUE)",
            passwords.encode(PASSWORD),passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO material_withdrawal(store_id,business_date,inventory_id,qty,taken_by,recorded_by,taken_at) VALUES (1,DATE '2026-10-15',3,5,91,90,TIMESTAMP '2026-10-15 10:00:00')");
        jdbc.update("INSERT INTO material_withdrawal(store_id,business_date,inventory_id,qty,taken_by,recorded_by,taken_at,voided_by,voided_at,void_reason) VALUES (1,DATE '2026-10-16',3,99,91,90,TIMESTAMP '2026-10-16 10:00:00',90,TIMESTAMP '2026-10-16 10:05:00','打錯')");
    }

    @Test
    void comparesEstimatedUsageWithWithdrawals() throws Exception {
        String body=mvc.perform(get("/api/inventory-consumption/compare").param("year","2026").param("month","10").with(login("c_mgr",PASSWORD)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode tea=null;
        for (JsonNode r : json.readTree(body).get("rows")) if (r.get("inventory_id").asLong()==3) tea=r;
        assertNotNull(tea);
        assertEquals(0,new java.math.BigDecimal("5").compareTo(tea.get("withdrawn").decimalValue())); // 作廢的 99 不算
        assertEquals(0,tea.get("withdrawn").decimalValue().subtract(tea.get("estimated").decimalValue()).compareTo(tea.get("diff").decimalValue()));
        mvc.perform(get("/api/inventory-consumption/compare").param("year","2026").param("month","10").with(login("c_staff",PASSWORD)))
            .andExpect(status().isForbidden());
    }
}
