package com.example.drinkshop;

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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import javax.sql.DataSource;
import java.time.*;
import java.util.UUID;
import static com.example.drinkshop.TestLogin.login;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 分店（052）：兩間店的訂單、日結、會員、停售、庫存、員工、檢查表互不影響；總部帳號不能操作門市功能，只看報表。
 * data-h2.sql 的資料都是前鎮店（store_id 1, QZ）；這裡另外建一間測試店（store_id 2, TS）。
 */
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false", "pos.inventory-count.enabled=true",
    "spring.datasource.url=jdbc:h2:mem:multi_store;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class MultiStoreApiTest {
    private static final String PASSWORD="Test-password-123";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PasswordEncoder passwords;
    @Autowired ObjectMapper json;

    @TestConfiguration
    static class TestClock {
        // 和 data-h2.sql 前鎮店已開班的營業日同一天
        @Bean @Primary Clock fixedClock() { return Clock.fixed(Instant.parse("2026-10-28T03:00:00Z"),ZoneId.of("Asia/Taipei")); }
    }

    @BeforeEach
    void setup() throws Exception {
        try(var connection=dataSource.getConnection()) {
            assertTrue(connection.getMetaData().getURL().startsWith("jdbc:h2:mem:"));
        }
        jdbc.execute("DROP ALL OBJECTS");
        new ResourceDatabasePopulator(new ClassPathResource("schema-h2.sql"),new ClassPathResource("data-h2.sql")).execute(dataSource);
        jdbc.update("INSERT INTO store(store_id,code,name) VALUES (2,'TS','測試店')");
        addStaff(40,1L,"qz_pos","前鎮 POS","POS");
        addStaff(41,1L,"qz_manager","前鎮店長","MANAGER");
        addStaff(42,1L,"qz_staff","前鎮店員","STAFF");
        addStaff(50,2L,"ts_pos","測試 POS","POS");
        addStaff(51,2L,"ts_manager","測試店長","MANAGER");
        addStaff(52,2L,"ts_staff","測試店員","STAFF");
        addStaff(60,null,"hq","總部","HQ");
        // 066：打卡、備料在 POS 後台
        addStaff(43,1L,"qz_back","前鎮 POS 後台","POS_BACK");
        addStaff(53,2L,"ts_back","測試 POS 後台","POS_BACK");
    }
    private void addStaff(long id,Long store,String username,String name,String level) {
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (?,?,?,?,?,?,TRUE)",
            store,id,username,passwords.encode(PASSWORD),name,level);
    }
    private ResultActions as(String user,MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(login(user,PASSWORD)));
    }
    private ResultActions send(String user,MockHttpServletRequestBuilder request,String body) throws Exception {
        return as(user,request.contentType("application/json").content(body));
    }
    private JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
    private void openTestStore() throws Exception {
        send("ts_pos",post("/api/daily-shifts/open"),"{\"pettyCash\":1000,\"rolesJson\":\"[]\",\"staffId\":52}")
            .andExpect(status().isCreated());
    }
    private String order(long productId) {
        return "{\"requestId\":\""+UUID.randomUUID()+"\",\"source\":\"TAKE_OUT\",\"payment\":\"LINE_PAY\",\"items\":[{\"productId\":"
            +productId+",\"size\":\"M\",\"tempIce\":\"LESS\",\"sugar\":\"S5\",\"qty\":1,\"toppingIds\":[]}]}";
    }

    @Test
    void loginShowsStoreAndHqHasNone() throws Exception {
        String body="{\"username\":\"ts_pos\",\"password\":\""+PASSWORD+"\"}";
        mvc.perform(post("/api/auth/login").contentType("application/json").content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.staff.storeId").value(2))
            .andExpect(jsonPath("$.staff.storeName").value("測試店"))
            .andExpect(jsonPath("$.staff.storeCode").value("TS"));
        body="{\"username\":\"hq\",\"password\":\""+PASSWORD+"\"}";
        mvc.perform(post("/api/auth/login").contentType("application/json").content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.staff.storeId").value(nullValue()))
            .andExpect(jsonPath("$.staff.storeName").value(nullValue()));
        as("qz_pos",get("/api/auth/me")).andExpect(jsonPath("$.storeName").value("前鎮店"));
    }

    @Test
    void eachStoreOpensItsOwnShiftAndSeesOnlyItsOwnOrders() throws Exception {
        // 前鎮店今天已開班；測試店同一天也能開班
        openTestStore();
        send("ts_pos",post("/api/daily-shifts/open"),"{\"pettyCash\":1000,\"rolesJson\":\"[]\",\"staffId\":52}")
            .andExpect(status().isConflict());
        // 開班人員必須是自己店的員工
        jdbc.update("DELETE FROM daily_shift WHERE store_id=2");
        send("ts_pos",post("/api/daily-shifts/open"),"{\"pettyCash\":1000,\"rolesJson\":\"[]\",\"staffId\":42}")
            .andExpect(status().isBadRequest());
        openTestStore();

        var created=read(send("ts_pos",post("/api/orders"),order(1)).andExpect(status().isOk()));
        long tsOrder=created.get("order_id").asLong();
        assertTrue(created.get("order_no").asText().startsWith("TS-"));
        var qz=read(send("qz_pos",post("/api/orders"),order(1)).andExpect(status().isOk()));
        assertTrue(qz.get("order_no").asText().startsWith("QZ-"));

        // 前鎮店看不到、也動不了測試店的訂單
        as("qz_pos",get("/api/orders")).andExpect(status().isOk())
            .andExpect(jsonPath("$[*].order_id",not(hasItem((int) tsOrder))))
            .andExpect(jsonPath("$.length()").value(5));
        as("ts_pos",get("/api/orders")).andExpect(jsonPath("$.length()").value(1));
        as("qz_pos",get("/api/orders/"+tsOrder)).andExpect(status().isNotFound());
        send("qz_pos",post("/api/orders/"+tsOrder+"/cancel"),"{\"reason\":\"不是我的\"}").andExpect(status().isNotFound());
        as("ts_pos",get("/api/orders/"+tsOrder)).andExpect(status().isOk());

        // 測試店關班只算自己的營收，不影響前鎮店
        jdbc.update("INSERT INTO shift_staff(store_id,business_date,staff_id,clock_in_at) VALUES (2,'2026-10-28',52,'2026-10-28 09:00:00')");
        send("ts_pos",post("/api/daily-shifts/close"),"{\"countedCash\":1000,\"staffId\":52}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.totalRevenue").value(25.0));
        assertEquals("OPEN",jdbc.queryForObject("SELECT status FROM daily_shift WHERE store_id=1",String.class));
        // 前鎮店的打卡人員沒被測試店關班時一起打下班
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM shift_staff WHERE store_id=1 AND clock_out_source='AUTO_SHIFT_CLOSE'",Integer.class));
    }

    @Test
    void membersAreSeparatePerStore() throws Exception {
        // 同一支電話可以分別是兩間店的會員
        send("ts_pos",post("/api/members"),"{\"phone\":\"0900000001\",\"name\":\"測試店會員\"}").andExpect(status().isOk());
        send("ts_pos",post("/api/members"),"{\"phone\":\"0900000001\",\"name\":\"重複\"}").andExpect(status().isConflict());
        as("ts_pos",get("/api/members/0900000001")).andExpect(jsonPath("$.name").value("測試店會員"));
        as("qz_pos",get("/api/members/0900000001")).andExpect(jsonPath("$.name").value("測試會員甲"));
        as("ts_pos",get("/api/members")).andExpect(jsonPath("$.length()").value(1));
        send("ts_pos",post("/api/members"),"{\"phone\":\"0911111111\",\"name\":\"只在測試店\"}").andExpect(status().isOk());
        as("qz_pos",get("/api/members/0911111111")).andExpect(status().isNotFound());
        // 會員訂單要用自己店的會員
        openTestStore();
        String withMember=order(1).replace("\"payment\"","\"memberPhone\":\"0911111111\",\"payment\"");
        send("qz_pos",post("/api/orders"),withMember).andExpect(status().isNotFound());
        send("ts_pos",post("/api/orders"),withMember).andExpect(status().isOk());
    }

    @Test
    void stopSaleAndSoldOutArePerStore() throws Exception {
        openTestStore();
        send("ts_pos",put("/api/sale-status"),"{\"products\":[{\"id\":1,\"onSale\":false},{\"id\":2,\"onSale\":false,\"todayOnly\":true}],"
            +"\"inventories\":[{\"id\":6,\"onSale\":false}]}").andExpect(status().isOk());
        // 測試店：飲品 1 永久售完、飲品 2 今日售完、原料 6（珍珠）售完 → 珍珠奶茶與加料珍珠不能賣
        as("ts_pos",get("/api/menu"))
            .andExpect(jsonPath("$.products[*].product_id",not(hasItems(1,2,4))))
            .andExpect(jsonPath("$.unavailableProducts[?(@.product_id==1)].availability").value("SOLD_OUT"))
            .andExpect(jsonPath("$.unavailableProducts[?(@.product_id==2)].availability").value("SOLD_OUT"))
            .andExpect(jsonPath("$.unavailableProducts[?(@.product_id==4)].availability").value("STOPPED"))
            .andExpect(jsonPath("$.toppings[*].topping_id",not(hasItem(1))));
        // 總部封存的飲品：可售、不可售清單都不列（點餐頁不顯示）
        jdbc.update("UPDATE product SET on_sale=FALSE WHERE product_id=3");
        as("ts_pos",get("/api/menu"))
            .andExpect(jsonPath("$.products[*].product_id",not(hasItem(3))))
            .andExpect(jsonPath("$.unavailableProducts[*].product_id",not(hasItem(3))));
        jdbc.update("UPDATE product SET on_sale=TRUE WHERE product_id=3");
        send("ts_pos",post("/api/orders"),order(1)).andExpect(status().isConflict());
        send("ts_pos",post("/api/orders"),order(2)).andExpect(status().isConflict());
        // 前鎮店照常賣
        as("qz_pos",get("/api/menu"))
            .andExpect(jsonPath("$.products[*].product_id",hasItems(1,2,4)))
            .andExpect(jsonPath("$.toppings[*].topping_id",hasItem(1)));
        send("qz_pos",post("/api/orders"),order(1)).andExpect(status().isOk());
        as("qz_pos",get("/api/sale-status"))
            .andExpect(jsonPath("$.products[?(@.productId==1)].onSale").value(true))
            .andExpect(jsonPath("$.products[?(@.productId==2)].onSale").value(true));
        as("ts_manager",get("/api/sale-status"))
            .andExpect(jsonPath("$.products[?(@.productId==1)].onSale").value(false))
            .andExpect(jsonPath("$.products[?(@.productId==1)].soldOutUntil").value((Object) null))
            .andExpect(jsonPath("$.products[?(@.productId==2)].soldOutUntil").value("2026-10-28"))
            .andExpect(jsonPath("$.inventories[?(@.inventoryId==6)].onSale").value(false));
        // 主檔（總部上架）沒有被改
        assertTrue(jdbc.queryForObject("SELECT on_sale FROM product WHERE product_id=1",Boolean.class));
        // 今日售完過了那一天自動恢復：把飲品 2 改成昨天到期，菜單又出現；永久售完的飲品 1 還是不能賣
        jdbc.update("UPDATE store_product SET sold_out_until='2026-10-27' WHERE store_id=2 AND product_id=2");
        as("ts_pos",get("/api/menu"))
            .andExpect(jsonPath("$.products[*].product_id",hasItem(2)))
            .andExpect(jsonPath("$.products[*].product_id",not(hasItem(1))));
        as("ts_pos",get("/api/sale-status")).andExpect(jsonPath("$.products[?(@.productId==2)].onSale").value(true));
    }

    @Test
    void stockAndCountsArePerStore() throws Exception {
        as("ts_manager",get("/api/inventories/1")).andExpect(jsonPath("$.bookQty").value(0));
        as("qz_manager",get("/api/inventories/1")).andExpect(jsonPath("$.bookQty").value(98.0));
        send("ts_manager",put("/api/inventories/1/stock"),"{\"quantity\":40}").andExpect(jsonPath("$.bookQty").value(40.0));
        as("qz_manager",get("/api/inventories/1")).andExpect(jsonPath("$.bookQty").value(98.0));
        // 盤點紀錄各店分開
        String count="{\"requestId\":\""+UUID.randomUUID()+"\",\"typeId\":1,\"lines\":[{\"inventoryId\":1,\"countedQty\":35}]}";
        send("ts_manager",post("/api/inventory-counts"),count).andExpect(status().isCreated())
            .andExpect(jsonPath("$[0].bookQty").value(40.0));
        assertEquals(0,new java.math.BigDecimal("35").compareTo(
            jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=2 AND inventory_id=1",java.math.BigDecimal.class)));
        assertEquals(0,new java.math.BigDecimal("98").compareTo(
            jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",java.math.BigDecimal.class)));
        as("ts_manager",get("/api/inventory-counts")).andExpect(jsonPath("$.rows.length()").value(1));
        as("qz_manager",get("/api/inventory-counts")).andExpect(jsonPath("$.rows.length()").value(0));
    }

    @Test
    void staffAndClockInStayInTheirOwnStore() throws Exception {
        as("ts_pos",get("/api/staff")).andExpect(jsonPath("$[*].staffId",containsInAnyOrder(51,52)));
        openTestStore();
        jdbc.update("UPDATE staff_account SET clock_pin_hash=? WHERE staff_id IN (42,52)",passwords.encode("2580"));
        // 測試店的 POS 不能幫前鎮店員工打卡
        send("ts_back",post("/api/shift-staff/clock-in"),"{\"staffId\":42,\"pin\":\"2580\"}").andExpect(status().isBadRequest());
        send("ts_back",post("/api/shift-staff/clock-in"),"{\"staffId\":52,\"pin\":\"2580\"}").andExpect(status().isCreated());
        send("qz_back",post("/api/shift-staff/clock-in"),"{\"staffId\":42,\"pin\":\"2580\"}").andExpect(status().isCreated());
        as("ts_back",get("/api/shift-staff/on-duty")).andExpect(jsonPath("$[*].staffId",contains(52)));
        as("qz_back",get("/api/shift-staff/on-duty")).andExpect(jsonPath("$[*].staffId",contains(42)));
        // 店長只看得到、改得到自己店的打卡紀錄
        long qzRecord=jdbc.queryForObject("SELECT shift_staff_id FROM shift_staff WHERE staff_id=42",Long.class);
        as("ts_manager",delete("/api/shift-staff/"+qzRecord)).andExpect(status().isNotFound());
        as("ts_manager",get("/api/shift-staff/monthly").param("month","2026-10")).andExpect(jsonPath("$[*].staffId",contains(52)));
    }

    @Test
    void checklistHasHqSharedItemsAndStoreOwnItems() throws Exception {
        long shared=read(send("hq",post("/api/checklist/items"),"{\"name\":\"總部：擦櫃台\",\"frequency\":\"DAILY\",\"targetCount\":1}")
            .andExpect(status().isCreated())).get("itemId").asLong();
        long own=read(send("ts_manager",post("/api/checklist/items"),"{\"name\":\"測試店：倒垃圾\",\"frequency\":\"DAILY\",\"targetCount\":1}")
            .andExpect(status().isCreated())).get("itemId").asLong();
        as("ts_manager",get("/api/checklist/items"))
            .andExpect(jsonPath("$[?(@.itemId=="+shared+")].shared").value(true))
            .andExpect(jsonPath("$[?(@.itemId=="+own+")].shared").value(false));
        as("qz_manager",get("/api/checklist/items")).andExpect(jsonPath("$[*].itemId",contains((int) shared)));
        as("hq",get("/api/checklist/items")).andExpect(jsonPath("$[*].itemId",contains((int) shared)));
        // 店長不能改總部的；別間店的當作找不到；總部可以改總部的
        String update="{\"name\":\"改名\",\"frequency\":\"DAILY\",\"targetCount\":1,\"active\":true}";
        send("ts_manager",put("/api/checklist/items/"+shared),update).andExpect(status().isForbidden());
        send("qz_manager",put("/api/checklist/items/"+own),update).andExpect(status().isNotFound());
        send("hq",put("/api/checklist/items/"+shared),update).andExpect(status().isOk());
        send("ts_staff",post("/api/checklist/items"),"{\"name\":\"不行\",\"frequency\":\"DAILY\",\"targetCount\":1}").andExpect(status().isForbidden());
    }

    @Test
    void countTypesAndShiftTemplatesHaveHqSharedAndStoreOwn() throws Exception {
        String type="{\"name\":\"週盤\",\"inputMode\":\"PACK_AND_LOOSE\",\"allItems\":true}";
        send("ts_manager",post("/api/inventory-counts/types"),type).andExpect(status().isCreated())
            .andExpect(jsonPath("$.shared").value(false));
        // 名字只要不和自己看得到的重複：別間店可以用同一個名字
        send("ts_manager",post("/api/inventory-counts/types"),type).andExpect(status().isConflict());
        send("qz_manager",post("/api/inventory-counts/types"),type).andExpect(status().isCreated());
        // 總部共用的「大盤」大家都看得到，店長不能改
        as("ts_manager",get("/api/inventory-counts/types")).andExpect(jsonPath("$[*].name",containsInAnyOrder("大盤","週盤")));
        send("ts_manager",put("/api/inventory-counts/types/1"),"{\"name\":\"大盤\",\"inputMode\":\"PACK_ONLY\",\"allItems\":true}")
            .andExpect(status().isForbidden());

        String template="{\"name\":\"早班\",\"startTime\":\"09:00\",\"endTime\":\"15:00\"}";
        send("hq",post("/api/schedule/templates"),template).andExpect(status().isCreated());
        send("ts_manager",post("/api/schedule/templates"),"{\"name\":\"晚班\",\"startTime\":\"15:00\",\"endTime\":\"22:00\"}")
            .andExpect(status().isCreated());
        as("ts_manager",get("/api/schedule/templates")).andExpect(jsonPath("$[*].name",containsInAnyOrder("早班","晚班")));
        as("qz_manager",get("/api/schedule/templates")).andExpect(jsonPath("$[*].name",contains("早班")));
    }

    @Test
    void hqCannotUseStorePagesButReportsFilterByStore() throws Exception {
        // 登入後前端會先讀菜單：總部帳號看得到總部上架的菜單，不受各店停售影響
        send("ts_pos",put("/api/sale-status"),"{\"products\":[{\"id\":3,\"onSale\":false}]}").andExpect(status().isOk());
        as("hq",get("/api/menu")).andExpect(status().isOk()).andExpect(jsonPath("$.products[*].product_id",hasItem(3)));
        as("hq",get("/api/rules")).andExpect(status().isOk());
        as("hq",get("/api/config")).andExpect(status().isOk());
        as("hq",get("/api/recipes")).andExpect(status().isOk());
        for (String path : new String[]{"/api/inventories","/api/shift-staff/mine","/api/inventory-consumption","/api/inventory-counts/items"})
            as("hq",get(path)).andExpect(status().isForbidden());
        openTestStore();
        send("ts_pos",post("/api/orders"),order(1)).andExpect(status().isOk());
        send("ts_pos",post("/api/orders"),order(1)).andExpect(status().isOk());
        send("qz_pos",post("/api/orders"),order(1)).andExpect(status().isOk());
        as("hq",get("/api/hq-reports/stores")).andExpect(jsonPath("$[*].name",contains("前鎮店","測試店")));
        // 前鎮店：測試資料原本 4 張＋今天 1 張；測試店：2 張
        as("hq",get("/api/hq-reports").param("mode","day").param("date","2026-10-28").param("storeId","2"))
            .andExpect(jsonPath("$.summary.orderCount").value(2))
            .andExpect(jsonPath("$.byStore[0].storeName").value("測試店"))
            .andExpect(jsonPath("$.orders").doesNotExist());
        as("hq",get("/api/hq-reports").param("mode","day").param("date","2026-10-28").param("storeId","1"))
            .andExpect(jsonPath("$.summary.orderCount").value(3));
        as("hq",get("/api/hq-reports").param("mode","day").param("date","2026-10-28"))
            .andExpect(jsonPath("$.summary.orderCount").value(5));
        as("hq",get("/api/hq-reports/details").param("from","2026-10-28").param("to","2026-10-28").param("storeId","2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.products[0].cups").value(2));
        // 店長的門市營收頁：和總部報表同格式，只看得到自己的店（帶別間店的 storeId 也沒用）
        as("ts_manager",get("/api/store-reports").param("mode","day").param("date","2026-10-28").param("storeId","1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.summary.orderCount").value(2))
            .andExpect(jsonPath("$.byStore.length()").value(1))
            .andExpect(jsonPath("$.byStore[0].storeName").value("測試店"));
        as("qz_manager",get("/api/store-reports").param("mode","day").param("date","2026-10-28"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.summary.orderCount").value(3));
        as("ts_manager",get("/api/store-reports/details").param("from","2026-10-28").param("to","2026-10-28").param("storeId","1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.products[0].cups").value(2));
        for (String user : new String[]{"hq","qz_staff","qz_pos","qz_back"})
            as(user,get("/api/store-reports").param("mode","day").param("date","2026-10-28")).andExpect(status().isForbidden());
    }
}
