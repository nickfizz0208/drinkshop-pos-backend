package com.example.drinkshop;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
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

// 總部加料主檔、衝突規則。data-h2.sql：加料 1 珍珠（原料 6）、2 茶凍（半成品 1）；規則 1～4 是舊格式。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:hq_menu;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class HqMenuApiTest {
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
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (NULL,80,'m_hq',?,'總部','HQ',TRUE)",passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,81,'m_mgr',?,'店長','MANAGER',TRUE)",passwords.encode(PASSWORD));
    }

    private org.springframework.test.web.servlet.ResultActions send(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, String body) throws Exception {
        return mvc.perform(req.with(login("m_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void toppingCreateUpdateAndValidation() throws Exception {
        mvc.perform(get("/api/hq-materials/toppings").with(login("m_hq",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].name").value("珍珠"))
            .andExpect(jsonPath("$[0].materialName").value("珍珠"))
            .andExpect(jsonPath("$[1].prepId").value(1))
            .andExpect(jsonPath("$[1].materialUnit").value("份"))
            .andExpect(jsonPath("$[1].materialQty").value(1.0));

        send(post("/api/hq-materials/toppings"),"{\"name\":\" 測試料 \",\"price\":15,\"prepId\":1,\"materialQty\":0.25,\"liquidDeduct\":50,\"maxQty\":3,\"free\":true}")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.materialQty").value(0.25))
            .andExpect(jsonPath("$.liquidDeduct").value(50.0))
            .andExpect(jsonPath("$.name").value("測試料"))
            .andExpect(jsonPath("$.materialName").value("茶凍"))
            .andExpect(jsonPath("$.free").value(true))
            .andExpect(jsonPath("$.onSale").value(true));

        // 用料只能選一個、每杯上限 1～5、名稱不能重複
        send(post("/api/hq-materials/toppings"),"{\"name\":\"壞料\",\"price\":15,\"prepId\":1,\"inventoryId\":3,\"maxQty\":3}")
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("請選擇一項原料或半成品作為用料"));
        send(post("/api/hq-materials/toppings"),"{\"name\":\"壞料\",\"price\":15,\"inventoryId\":3,\"maxQty\":9}")
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("每杯最多 5 份"));
        send(post("/api/hq-materials/toppings"),"{\"name\":\"珍珠\",\"price\":15,\"inventoryId\":3,\"maxQty\":1}")
            .andExpect(status().isConflict());
        send(post("/api/hq-materials/toppings"),"{\"name\":\"壞料\",\"price\":15,\"inventoryId\":3,\"materialQty\":0.0001,\"maxQty\":1}")
            .andExpect(status().isBadRequest());

        // 封存：兩個欄位都存 false
        send(put("/api/hq-materials/toppings/1"),"{\"name\":\"珍珠\",\"price\":10,\"inventoryId\":6,\"maxQty\":2,\"onSale\":true,\"showInSale\":false}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.onSale").value(false))
            .andExpect(jsonPath("$.showInSale").value(false));
    }

    @Test
    void hqEditsProductPricesAndEmptyMeansNotSold() throws Exception {
        mvc.perform(get("/api/hq-materials/products/1/prices").with(login("m_hq",PASSWORD)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.productId").value(1));
        send(put("/api/hq-materials/products/1/prices"),"{\"priceM\":30,\"priceL\":40,\"priceBottle\":null}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.priceM").value(30)).andExpect(jsonPath("$.priceL").value(40))
            .andExpect(jsonPath("$.priceBottle").value(nullValue()));
        assertEquals(0,new java.math.BigDecimal("40").compareTo(jdbc.queryForObject("SELECT price_l FROM product WHERE product_id=1",java.math.BigDecimal.class)));
        // 全部不賣、負數、小數、不存在的飲品
        send(put("/api/hq-materials/products/1/prices"),"{\"priceM\":null,\"priceL\":null,\"priceBottle\":null}").andExpect(status().isBadRequest());
        send(put("/api/hq-materials/products/1/prices"),"{\"priceM\":-1}").andExpect(status().isBadRequest());
        send(put("/api/hq-materials/products/1/prices"),"{\"priceM\":30.5}").andExpect(status().isBadRequest());
        send(put("/api/hq-materials/products/99999/prices"),"{\"priceM\":30}").andExpect(status().isNotFound());
        // 只限總部
        mvc.perform(put("/api/hq-materials/products/1/prices").with(login("m_mgr",PASSWORD))
            .contentType(MediaType.APPLICATION_JSON).content("{\"priceM\":1}")).andExpect(status().isForbidden());
    }

    @Test
    void hqSetsCategoryMain() throws Exception {
        send(put("/api/hq-materials/products/1/main"),"{\"main\":true}").andExpect(status().isOk()).andExpect(jsonPath("$.main").value(true));
        assertTrue(jdbc.queryForObject("SELECT main FROM product WHERE product_id=1",Boolean.class));
        mvc.perform(get("/api/hq-materials/products/1/prices").with(login("m_hq",PASSWORD))).andExpect(jsonPath("$.main").value(true));
        send(put("/api/hq-materials/products/1/main"),"{\"main\":false}").andExpect(status().isOk()).andExpect(jsonPath("$.main").value(false));
        send(put("/api/hq-materials/products/1/main"),"{}").andExpect(status().isBadRequest());
        send(put("/api/hq-materials/products/99999/main"),"{\"main\":true}").andExpect(status().isNotFound());
        mvc.perform(put("/api/hq-materials/products/1/main").with(login("m_mgr",PASSWORD))
            .contentType(MediaType.APPLICATION_JSON).content("{\"main\":true}")).andExpect(status().isForbidden());
    }

    @Test
    void rulesCreateUpdateToggleDelete() throws Exception {
        // 舊格式規則照樣列出，但標成不能編輯
        mvc.perform(get("/api/hq-materials/rules").with(login("m_hq",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.rules[0].editable").value(false))
            .andExpect(jsonPath("$.categories",hasItem("奶茶")))
            .andExpect(jsonPath("$.toppings[0].name").value("珍珠"));

        send(post("/api/hq-materials/rules"),"{\"type\":\"FORBID\",\"tempIceIn\":[\"HOT\",\"WARM\"],\"toppingIds\":[1,2],\"message\":\"熱飲不能加珍珠、茶凍\"}")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.editable").value(true))
            .andExpect(jsonPath("$.tempIceIn",contains("HOT","WARM")))
            .andExpect(jsonPath("$.toppingIds",contains(1,2)));
        long id=jdbc.queryForObject("SELECT MAX(rule_id) FROM conflict_rule",Long.class);

        // 點餐用的規則清單讀得懂新規則
        mvc.perform(get("/api/rules").with(login("m_hq",PASSWORD)))
            .andExpect(jsonPath("$[?(@.rule_id=="+id+")].condition_json.tempIceIn[0]",contains("HOT")))
            .andExpect(jsonPath("$[?(@.rule_id=="+id+")].action_json.forbidToppingIds[1]",contains(2)));

        // 驗證：互斥至少 2 種、上限 1～5、固定的溫度冰量要在條件裡、分類和加料要存在
        send(post("/api/hq-materials/rules"),"{\"type\":\"MUTEX\",\"toppingIds\":[1],\"message\":\"x\"}")
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("互斥規則至少須選擇 2 種加料"));
        send(post("/api/hq-materials/rules"),"{\"type\":\"MAX_COUNT\",\"maxDistinct\":9,\"message\":\"x\"}")
            .andExpect(status().isBadRequest());
        send(post("/api/hq-materials/rules"),"{\"type\":\"AUTO_ADJUST\",\"tempIceIn\":[\"HOT\"],\"setTempIce\":\"NORMAL\",\"message\":\"x\"}")
            .andExpect(status().isBadRequest());
        send(post("/api/hq-materials/rules"),"{\"type\":\"AUTO_ADJUST\",\"category\":\"不存在\",\"setSugar\":\"S5\",\"message\":\"x\"}")
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("查無飲品分類「不存在」"));
        send(post("/api/hq-materials/rules"),"{\"type\":\"FORBID\",\"toppingIds\":[999],\"message\":\"x\"}")
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("查無所選加料"));

        // 修改（換類型）、停用、啟用、刪除
        send(put("/api/hq-materials/rules/"+id),"{\"type\":\"MAX_COUNT\",\"maxDistinct\":2,\"message\":\"最多兩種\",\"enabled\":false}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.type").value("MAX_COUNT"))
            .andExpect(jsonPath("$.maxDistinct").value(2))
            .andExpect(jsonPath("$.enabled").value(false));
        send(put("/api/hq-materials/rules/"+id+"/enabled"),"{\"enabled\":true}").andExpect(jsonPath("$.enabled").value(true));
        send(put("/api/hq-materials/rules/1/enabled"),"{\"enabled\":false}").andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(delete("/api/hq-materials/rules/"+id).with(login("m_hq",PASSWORD))).andExpect(status().isNoContent());
        mvc.perform(delete("/api/hq-materials/rules/"+id).with(login("m_hq",PASSWORD))).andExpect(status().isNotFound());
    }

    @Test
    void archiveAndRestoreProduct() throws Exception {
        send(put("/api/hq-materials/products/1/state"),"{\"active\":false}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.archived").value(true));
        assertEquals(Boolean.FALSE,jdbc.queryForObject("SELECT on_sale FROM product WHERE product_id=1",Boolean.class));
        assertEquals(Boolean.FALSE,jdbc.queryForObject("SELECT show_in_sale FROM product WHERE product_id=1",Boolean.class));
        send(put("/api/hq-materials/products/1/state"),"{\"active\":true}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.archived").value(false));
        assertEquals(Boolean.TRUE,jdbc.queryForObject("SELECT on_sale FROM product WHERE product_id=1",Boolean.class));
        send(put("/api/hq-materials/products/999/state"),"{\"active\":true}").andExpect(status().isNotFound());
        mvc.perform(put("/api/hq-materials/products/1/state").with(login("m_mgr",PASSWORD)).contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
            .andExpect(status().isForbidden());
    }

    @Test
    void liquidTableAndLiquidLines() throws Exception {
        send(put("/api/hq-materials/liquid-settings"),"{\"amounts\":{\"LESS\":350,\"NORMAL\":300,\"HOT\":null}}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.amounts.LESS").value(350.0))
            .andExpect(jsonPath("$.amounts.HOT").doesNotExist());
        send(put("/api/hq-materials/liquid-settings"),"{\"amounts\":{\"COLD\":1}}")
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("不支援的溫度冰量：COLD"));
        send(put("/api/hq-materials/liquid-settings"),"{\"amounts\":{\"LESS\":1.2345}}")
            .andExpect(status().isBadRequest());

        // 經典奶茶（3）：紅茶包、奶料都隨冰量；不在配方裡的材料不行，而且整筆不生效
        send(put("/api/hq-materials/products/3/liquid"),"{\"materials\":[{\"kind\":\"INVENTORY\",\"id\":3},{\"kind\":\"INVENTORY\",\"id\":5}]}")
            .andExpect(status().isNoContent());
        send(put("/api/hq-materials/products/3/liquid"),"{\"materials\":[{\"kind\":\"INVENTORY\",\"id\":8}]}")
            .andExpect(status().isBadRequest());
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM product_recipe WHERE product_id=3 AND liquid=TRUE",Integer.class));
        mvc.perform(get("/api/recipes/3").with(login("m_hq",PASSWORD)))
            .andExpect(jsonPath("$.materials[0].liquid").value(true));
    }

    @Test
    void liquidPortionsFollowIceAndToppings() throws Exception {
        // 示範訂單：經典紅茶 2 杯少冰＋珍珠、經典奶茶 1 杯正常冰＋茶凍
        jdbc.update("UPDATE product_recipe SET portions=2, liquid=TRUE WHERE product_id=3 AND inventory_id=3");
        jdbc.update("UPDATE product_recipe SET portions=1, liquid=TRUE WHERE product_id=3 AND inventory_id=5");
        jdbc.update("UPDATE product_recipe SET liquid=TRUE WHERE product_id=1 AND inventory_id=3");
        jdbc.update("INSERT INTO liquid_setting VALUES ('LESS',350),('NORMAL',300)");
        jdbc.update("UPDATE topping SET liquid_deduct=100 WHERE topping_id IN (1,2)");
        // 每單位大小（061）：紅茶包 1 包＝1000 ml、奶料 1 份＝500 ml；毫升換回各自的單位
        jdbc.update("UPDATE inventory SET unit_size=1000, unit_size_unit='ml' WHERE inventory_id=3");
        jdbc.update("UPDATE inventory SET unit_size=500, unit_size_unit='ml' WHERE inventory_id=5");
        String sql = "SELECT pr.inventory_id, SUM(oi.qty * " + com.example.drinkshop.repository.LiquidSql.PORTIONS + ") AS qty"
            + " FROM order_item oi JOIN product_recipe pr ON pr.product_id = oi.product_id WHERE oi.item_id IN (1,2)"
            + " GROUP BY pr.inventory_id ORDER BY pr.inventory_id";
        var rows = jdbc.queryForList(sql);
        // 紅茶包：[2 ×（350 − 100）＋（300 − 100）× 2/3] ml ÷ 1000；奶料：（300 − 100）× 1/3 ml ÷ 500
        assertEquals(0, new java.math.BigDecimal("0.633").compareTo(((java.math.BigDecimal) rows.get(0).get("qty")).setScale(3, java.math.RoundingMode.HALF_UP)));
        assertEquals(0, new java.math.BigDecimal("0.133").compareTo(((java.math.BigDecimal) rows.get(1).get("qty")).setScale(3, java.math.RoundingMode.HALF_UP)));
        // 沒填每單位大小：紅茶 2 杯 × 1 份 + 奶茶 1 杯 × 2 份；奶料仍是 1 份。
        jdbc.update("UPDATE inventory SET unit_size=NULL, unit_size_unit=NULL WHERE inventory_id IN (3,5)");
        rows = jdbc.queryForList(sql);
        assertEquals(0, new java.math.BigDecimal("4").compareTo((java.math.BigDecimal) rows.get(0).get("qty")));
        assertEquals(0, new java.math.BigDecimal("1").compareTo((java.math.BigDecimal) rows.get(1).get("qty")));
    }

    @Test
    void onlyHq() throws Exception {
        mvc.perform(get("/api/hq-materials/toppings").with(login("m_mgr",PASSWORD))).andExpect(status().isForbidden());
        mvc.perform(get("/api/hq-materials/rules").with(login("m_mgr",PASSWORD))).andExpect(status().isForbidden());
    }
}
