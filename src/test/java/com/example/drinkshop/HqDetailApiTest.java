package com.example.drinkshop;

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
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// 總部報表細項（飲品、冷熱、甜度）。測試資料 data-h2.sql 2026-10-28 的有效杯數：
//   經典紅茶 L 少冰 5 分糖 ×2（$40）、經典奶茶 M 正常冰 10 分糖 ×1（$50）、芒果冰沙 M 正常冰 10 分糖 ×1（$55），都在 10 點；
//   取消的綠茶、報廢的珍奶不算。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:hq_detail;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class HqDetailApiTest {
    private static final String PASSWORD="Test-password-123";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PasswordEncoder passwords;

    @BeforeEach
    void setup() throws Exception {
        try(var connection=dataSource.getConnection()) {
            assertTrue(connection.getMetaData().getURL().startsWith("jdbc:h2:mem:"));
        }
        jdbc.execute("DROP ALL OBJECTS");
        new ResourceDatabasePopulator(new ClassPathResource("schema-h2.sql"),new ClassPathResource("data-h2.sql")).execute(dataSource);
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (NULL,40,'h_hq',?,'總部','HQ',TRUE)",passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,41,'h_mgr',?,'店長','MANAGER',TRUE)",passwords.encode(PASSWORD));
    }

    @Test
    void productsTempIceAndSugarForOneDay() throws Exception {
        mvc.perform(get("/api/hq-reports/details?from=2026-10-28&to=2026-10-28").with(login("h_hq",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalCups").value(4))
            .andExpect(jsonPath("$.totalRevenue").value(185.0))
            .andExpect(jsonPath("$.prevFrom").value("2026-10-27"))
            .andExpect(jsonPath("$.prevTotalCups").value(0))
            .andExpect(jsonPath("$.products[0].productName").value("經典紅茶"))
            .andExpect(jsonPath("$.products[0].cups").value(2))
            .andExpect(jsonPath("$.products[0].sizes[?(@.key=='L')].cups",contains(2)))
            .andExpect(jsonPath("$.products.length()").value(3))
            .andExpect(jsonPath("$.tempIce.length()").value(9))
            .andExpect(jsonPath("$.tempIce[?(@.key=='LESS')].cups",contains(2)))
            .andExpect(jsonPath("$.tempIce[?(@.key=='NORMAL')].cups",contains(2)))
            .andExpect(jsonPath("$.tempIce[?(@.key=='HOT')].cups",contains(0)))
            .andExpect(jsonPath("$.sugar[?(@.key=='S10')].cups",contains(2)))
            .andExpect(jsonPath("$.cross.length()").value(2))
            .andExpect(jsonPath("$.trendBy").value("hour"))
            .andExpect(jsonPath("$.trend[0].label").value("10:00"))
            .andExpect(jsonPath("$.trend[0].cups").value(4))
            .andExpect(jsonPath("$.categories",hasItems("奶茶","茶類")));
    }

    @Test
    void toppingsWithFreePortions() throws Exception {
        // 測試資料：經典紅茶 ×2 各加 1 份珍珠（$10），經典奶茶 ×1 加 1 份茶凍（$10）；把茶凍改成首份免費（046）
        jdbc.update("UPDATE order_item_topping SET free_qty=1 WHERE item_id=2");
        mvc.perform(get("/api/hq-reports/details?from=2026-10-28&to=2026-10-28").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.toppings.toppedCups").value(3))
            .andExpect(jsonPath("$.toppings.totalPortions").value(3))
            .andExpect(jsonPath("$.toppings.revenue").value(20.0))
            .andExpect(jsonPath("$.toppings.freePortions").value(1))
            .andExpect(jsonPath("$.toppings.freeValue").value(10.0))
            .andExpect(jsonPath("$.toppings.items[0].name").value("珍珠"))
            .andExpect(jsonPath("$.toppings.items[0].portions").value(2))
            .andExpect(jsonPath("$.toppings.items[0].topProducts[0].productName").value("經典紅茶"))
            .andExpect(jsonPath("$.toppings.items[1].name").value("茶凍"))
            .andExpect(jsonPath("$.toppings.items[1].revenue").value(0.0))
            .andExpect(jsonPath("$.toppings.items[1].freePortions").value(1));
        // 篩選也套用在加料：只看奶茶
        mvc.perform(get("/api/hq-reports/details?from=2026-10-28&to=2026-10-28").param("category","奶茶").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.toppings.toppedCups").value(1))
            .andExpect(jsonPath("$.toppings.items.length()").value(1));
    }

    @Test
    void customOptionsShowWhichDrinksUsedThem() throws Exception {
        // 041：經典紅茶 ×2、經典奶茶 ×1 都選了「加酸」（例如換茶底也是客製選項），經典紅茶另外選了「加梅子」
        jdbc.update("INSERT INTO order_item_option(item_id,option_id,option_name,qty) VALUES (1,1,'加酸',1),(2,1,'加酸',1),(1,3,'加梅子',1)");
        jdbc.update("UPDATE custom_option SET name='換綠茶' WHERE option_id=1");   // 改名：照編號統計，顯示目前的名稱
        mvc.perform(get("/api/hq-reports/details?from=2026-10-28&to=2026-10-28").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.options.optionCups").value(3))
            .andExpect(jsonPath("$.options.items.length()").value(2))
            .andExpect(jsonPath("$.options.items[0].name").value("換綠茶"))
            .andExpect(jsonPath("$.options.items[0].cups").value(3))
            .andExpect(jsonPath("$.options.items[0].products[0].productName").value("經典紅茶"))
            .andExpect(jsonPath("$.options.items[0].products[0].cups").value(2))
            .andExpect(jsonPath("$.options.items[0].products[0].productCups").value(2))
            .andExpect(jsonPath("$.options.items[0].products[1].productName").value("經典奶茶"))
            .andExpect(jsonPath("$.options.items[0].trend[0].key").value("10:00"))
            .andExpect(jsonPath("$.options.items[0].trend[0].cups").value(3))
            .andExpect(jsonPath("$.products[0].options[*].key",containsInAnyOrder("換綠茶","加梅子")));
    }

    @Test
    void filtersAndRange() throws Exception {
        mvc.perform(get("/api/hq-reports/details?from=2026-10-28&to=2026-10-28").param("category","奶茶").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.totalCups").value(1))
            .andExpect(jsonPath("$.products[0].productName").value("經典奶茶"));
        mvc.perform(get("/api/hq-reports/details?from=2026-10-28&to=2026-10-28&size=L").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.totalCups").value(2));
        // 多天：每天一格，沒賣也是 0；上一期往前同樣天數
        mvc.perform(get("/api/hq-reports/details?from=2026-10-27&to=2026-10-29").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.trendBy").value("date"))
            .andExpect(jsonPath("$.trend.length()").value(3))
            .andExpect(jsonPath("$.trend[1].cups").value(4))
            .andExpect(jsonPath("$.prevFrom").value("2026-10-24"))
            .andExpect(jsonPath("$.prevTo").value("2026-10-26"));
        mvc.perform(get("/api/hq-reports/details?from=2026-10-29&to=2026-10-28").with(login("h_hq",PASSWORD))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/hq-reports/details?from=2026-01-01&to=2026-12-31").with(login("h_hq",PASSWORD))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/hq-reports/details?size=XL").with(login("h_hq",PASSWORD))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/hq-reports/details").with(login("h_mgr",PASSWORD))).andExpect(status().isForbidden());
    }

    @Test
    void reportListsEveryStoreSideBySide() throws Exception {
        jdbc.update("INSERT INTO store(store_id,code,name,city) VALUES (2,'TS','測試店','台北市')");
        jdbc.update("INSERT INTO store(store_id,code,name) VALUES (3,'NC','沒縣市店')");
        // 分店清單：依區域（北部→南部→未設定）排，台→臺
        mvc.perform(get("/api/hq-reports/stores").with(login("h_hq",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].storeId").value(2))
            .andExpect(jsonPath("$[0].city").value("臺北市"))
            .andExpect(jsonPath("$[0].region").value("北部"))
            .andExpect(jsonPath("$[1].city").value("高雄市"))
            .andExpect(jsonPath("$[1].region").value("南部"))
            .andExpect(jsonPath("$[2].region").value("未設定"));
        // 區域、縣市篩選：storeIds 給多間店
        mvc.perform(get("/api/hq-reports?mode=day&date=2026-10-28&storeIds=1,2").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.byStore.length()").value(2))
            .andExpect(jsonPath("$.summary.revenue").value(185.0));
        mvc.perform(get("/api/hq-reports/details?from=2026-10-28&to=2026-10-28&storeIds=2,3").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.totalCups").value(0));
        mvc.perform(get("/api/hq-reports?mode=day&date=2026-10-28").with(login("h_hq",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.byStore.length()").value(3))
            .andExpect(jsonPath("$.byStore[0].storeId").value(1))
            .andExpect(jsonPath("$.byStore[0].region").value("南部"))
            .andExpect(jsonPath("$.byStore[0].revenue").value(185.0))
            .andExpect(jsonPath("$.byStore[0].totalCups").value(4))
            .andExpect(jsonPath("$.byStore[1].storeName").value("測試店"))
            .andExpect(jsonPath("$.byStore[1].city").value("臺北市"))
            .andExpect(jsonPath("$.byStore[1].revenue").value(0))
            .andExpect(jsonPath("$.byStore[1].orderCount").value(0))
            .andExpect(jsonPath("$.summary.revenue").value(185.0));
        mvc.perform(get("/api/hq-reports?mode=day&date=2026-10-28&storeId=2").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.byStore.length()").value(1))
            .andExpect(jsonPath("$.summary.revenue").value(0));
        mvc.perform(get("/api/hq-reports?mode=day&date=2026-10-28").with(login("h_mgr",PASSWORD)))
            .andExpect(status().isForbidden());
    }

    @Test
    void reportSupportsDateRange() throws Exception {
        mvc.perform(get("/api/hq-reports?mode=range&from=2026-10-27&to=2026-10-29").with(login("h_hq",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.mode").value("range"))
            .andExpect(jsonPath("$.from").value("2026-10-27"))
            .andExpect(jsonPath("$.to").value("2026-10-29"))
            .andExpect(jsonPath("$.summary.revenue").value(185.0))
            .andExpect(jsonPath("$.trend.length()").value(1))
            .andExpect(jsonPath("$.trend[0].label").value("10/28"));
        // 只有一天：走勢圖改成各時段
        mvc.perform(get("/api/hq-reports?mode=range&from=2026-10-28&to=2026-10-28").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.trend[0].label").value("10:00"));
        // 跨年：日期加年份
        mvc.perform(get("/api/hq-reports?mode=range&from=2025-12-30&to=2026-01-02").with(login("h_hq",PASSWORD)))
            .andExpect(status().isOk());
        mvc.perform(get("/api/hq-reports?mode=range&from=2026-10-29&to=2026-10-28").with(login("h_hq",PASSWORD)))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/api/hq-reports?mode=range&from=2026-01-01&to=2026-12-31").with(login("h_hq",PASSWORD)))
            .andExpect(status().isBadRequest());
        // 月模式照舊
        mvc.perform(get("/api/hq-reports?mode=month&year=2026&month=10").with(login("h_hq",PASSWORD)))
            .andExpect(jsonPath("$.from").value("2026-10-01"))
            .andExpect(jsonPath("$.to").value("2026-10-31"))
            .andExpect(jsonPath("$.summary.revenue").value(185.0));
    }
}
