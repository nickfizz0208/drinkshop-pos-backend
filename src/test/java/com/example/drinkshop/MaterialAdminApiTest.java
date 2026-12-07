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

// 總部原料、半成品主檔。data-h2.sql：原料 1～8（3 紅茶包、5 奶料、6 珍珠）、半成品 1 茶凍（紅茶包做成）。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:material_admin;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class MaterialAdminApiTest {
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
    void inventoryCreateUpdateAndValidation() throws Exception {
        mvc.perform(get("/api/hq-materials/inventories").with(login("m_hq",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(8))
            .andExpect(jsonPath("$[?(@.name=='紅茶包')].usedInPreps",contains(1)));

        send(post("/api/hq-materials/inventories"),
                "{\"name\":\" 檸檬 \",\"category\":\"水果\",\"baseUnit\":\"顆\",\"unitNote\":\" 一顆約 100 克 \",\"packUnit\":\"箱\",\"perPack\":40,\"displayByPack\":true,\"unitCost\":4.5}")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.name").value("檸檬"))
            .andExpect(jsonPath("$.unitNote").value("一顆約 100 克"))
            .andExpect(jsonPath("$.perPack").value(40.0))
            .andExpect(jsonPath("$.displayByPack").value(true))
            .andExpect(jsonPath("$.onSale").value(true));
        long id=jdbc.queryForObject("SELECT inventory_id FROM inventory WHERE name='檸檬'",Long.class);

        // 每單位大小：數字和單位要一起填，單位只能 g、ml
        send(put("/api/hq-materials/inventories/"+id),"{\"name\":\"檸檬\",\"baseUnit\":\"顆\",\"unitSize\":120,\"unitSizeUnit\":\"g\"}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.unitSize").value(120.0)).andExpect(jsonPath("$.unitSizeUnit").value("g"));
        send(put("/api/hq-materials/inventories/"+id),"{\"name\":\"檸檬\",\"baseUnit\":\"顆\",\"unitSize\":120}")
            .andExpect(status().isBadRequest());
        send(put("/api/hq-materials/inventories/"+id),"{\"name\":\"檸檬\",\"baseUnit\":\"顆\",\"unitSize\":120,\"unitSizeUnit\":\"kg\"}")
            .andExpect(status().isBadRequest());

        // 名稱重複、包裝單位只填一半、沒有包裝卻要用包裝顯示、成本負數
        send(post("/api/hq-materials/inventories"),"{\"name\":\"檸檬\",\"baseUnit\":\"顆\"}").andExpect(status().isConflict());
        send(post("/api/hq-materials/inventories"),"{\"name\":\"柳橙\",\"baseUnit\":\"顆\",\"packUnit\":\"箱\"}").andExpect(status().isBadRequest());
        send(post("/api/hq-materials/inventories"),"{\"name\":\"柳橙\",\"baseUnit\":\"顆\",\"displayByPack\":true}").andExpect(status().isBadRequest());
        send(post("/api/hq-materials/inventories"),"{\"name\":\"柳橙\",\"baseUnit\":\"顆\",\"unitCost\":-1}").andExpect(status().isBadRequest());

        // 修改：改名、拿掉包裝；onSale=false 就當封存（總部只有使用中／封存）
        send(put("/api/hq-materials/inventories/"+id),
                "{\"name\":\"黃檸檬\",\"category\":\"水果\",\"baseUnit\":\"顆\",\"unitCost\":5,\"onSale\":false,\"showInSale\":true}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("黃檸檬"))
            .andExpect(jsonPath("$.packUnit").value(nullValue()))
            .andExpect(jsonPath("$.unitNote").value(nullValue()))
            .andExpect(jsonPath("$.onSale").value(false))
            .andExpect(jsonPath("$.showInSale").value(false));
        // 封存（showInSale=false）兩個欄位都存 false，就算傳 onSale=true
        send(put("/api/hq-materials/inventories/"+id),
                "{\"name\":\"黃檸檬\",\"baseUnit\":\"顆\",\"onSale\":true,\"showInSale\":false}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.showInSale").value(false))
            .andExpect(jsonPath("$.onSale").value(false));
        send(post("/api/hq-materials/preps"),"{\"name\":\"封存半成品\",\"onSale\":true,\"showInSale\":false,\"ingredients\":[]}")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.onSale").value(false));
        send(put("/api/hq-materials/inventories/"+id),"{\"name\":\"紅茶包\",\"baseUnit\":\"顆\"}").andExpect(status().isConflict());
        send(put("/api/hq-materials/inventories/9999"),"{\"name\":\"x\",\"baseUnit\":\"顆\"}").andExpect(status().isNotFound());
        // 帳面數量不受影響
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM store_inventory WHERE inventory_id=?",Integer.class,id));
    }

    @Test
    void prepWithIngredientsAndSubPreps() throws Exception {
        // 珍珠茶凍：茶凍（半成品）0.5 份＋珍珠（原料）1 份，珍珠不連動
        send(post("/api/hq-materials/preps"),
                "{\"name\":\"珍珠茶凍\",\"category\":\"底料\",\"unitNote\":\"一份約 300 克\",\"steps\":\"混合\",\"ingredients\":[{\"subPrepId\":1,\"qty\":0.5},{\"inventoryId\":6,\"qty\":1,\"link\":false}]}")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.unitNote").value("一份約 300 克"))
            .andExpect(jsonPath("$.ingredients.length()").value(2))
            .andExpect(jsonPath("$.ingredients[0].name").value("茶凍"))
            .andExpect(jsonPath("$.ingredients[0].unit").value("份"))
            .andExpect(jsonPath("$.ingredients[0].qty").value(0.5))
            .andExpect(jsonPath("$.ingredients[1].unit").value("份"))
            .andExpect(jsonPath("$.ingredients[1].link").value(false));
        long id=jdbc.queryForObject("SELECT prep_id FROM prep_item WHERE name='珍珠茶凍'",Long.class);

        mvc.perform(get("/api/hq-materials/preps").with(login("m_hq",PASSWORD)))
            .andExpect(jsonPath("$[?(@.name=='茶凍')].usedInPreps",contains(1)));

        // 材料整份換掉
        send(put("/api/hq-materials/preps/"+id),"{\"name\":\"珍珠茶凍\",\"category\":\"底料\",\"steps\":\"新做法\",\"ingredients\":[{\"inventoryId\":3,\"qty\":2}]}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.steps").value("新做法"))
            .andExpect(jsonPath("$.unitNote").value(nullValue()))
            .andExpect(jsonPath("$.ingredients.length()").value(1))
            .andExpect(jsonPath("$.ingredients[0].name").value("紅茶包"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM prep_item_ingredient WHERE prep_id=?",Integer.class,id));

        // 驗證沒過時說出哪裡不對，不是通用提示；多了不認得的欄位也說出欄位名稱
        send(put("/api/hq-materials/preps/"+id),"{\"name\":\"珍珠茶凍\",\"ingredients\":[{\"inventoryId\":3,\"qty\":0.3333}]}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("用量最多小數 3 位"));
        send(put("/api/hq-materials/preps/"+id),"{\"name\":\"珍珠茶凍\",\"ingredients\":[{\"inventoryId\":3,\"qty\":0.125}]}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ingredients[0].qty").value(0.125));
        send(put("/api/hq-materials/preps/"+id),"{\"name\":\"珍珠茶凍\",\"color\":\"red\",\"ingredients\":[]}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("「color」")));

        // 不能用自己、不能重複、不能原料和半成品都填、用量要大於 0
        send(put("/api/hq-materials/preps/"+id),"{\"name\":\"珍珠茶凍\",\"ingredients\":[{\"subPrepId\":"+id+",\"qty\":1}]}").andExpect(status().isBadRequest());
        send(put("/api/hq-materials/preps/"+id),"{\"name\":\"珍珠茶凍\",\"ingredients\":[{\"inventoryId\":3,\"qty\":1},{\"inventoryId\":3,\"qty\":2}]}").andExpect(status().isBadRequest());
        send(put("/api/hq-materials/preps/"+id),"{\"name\":\"珍珠茶凍\",\"ingredients\":[{\"inventoryId\":3,\"subPrepId\":1,\"qty\":1}]}").andExpect(status().isBadRequest());
        send(put("/api/hq-materials/preps/"+id),"{\"name\":\"珍珠茶凍\",\"ingredients\":[{\"inventoryId\":3,\"qty\":0}]}").andExpect(status().isBadRequest());
        send(post("/api/hq-materials/preps"),"{\"name\":\"茶凍\",\"ingredients\":[]}").andExpect(status().isConflict());
    }

    @Test
    void noLoopsAndAtMostThreeLevels() throws Exception {
        // A（茶凍 1）← B 用 A ← C 用 B：3 層 OK
        send(post("/api/hq-materials/preps"),"{\"name\":\"B\",\"ingredients\":[{\"subPrepId\":1,\"qty\":1}]}").andExpect(status().isCreated());
        long b=jdbc.queryForObject("SELECT prep_id FROM prep_item WHERE name='B'",Long.class);
        send(post("/api/hq-materials/preps"),"{\"name\":\"C\",\"ingredients\":[{\"subPrepId\":"+b+",\"qty\":1}]}").andExpect(status().isCreated());
        long c=jdbc.queryForObject("SELECT prep_id FROM prep_item WHERE name='C'",Long.class);
        // D 用 C：第 4 層，不行
        send(post("/api/hq-materials/preps"),"{\"name\":\"D\",\"ingredients\":[{\"subPrepId\":"+c+",\"qty\":1}]}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message",containsString("最多 3 層")));
        // 茶凍改用 C：繞圈
        send(put("/api/hq-materials/preps/1"),"{\"name\":\"茶凍\",\"ingredients\":[{\"subPrepId\":"+c+",\"qty\":1}]}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message",containsString("循環引用")));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM prep_item_ingredient WHERE prep_id=1",Integer.class));
    }

    @Test
    void onlyHq() throws Exception {
        mvc.perform(get("/api/hq-materials/inventories").with(login("m_mgr",PASSWORD))).andExpect(status().isForbidden());
        mvc.perform(put("/api/hq-materials/preps/1").with(login("m_mgr",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"茶凍\",\"ingredients\":[]}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/hq-materials/categories").with(login("m_hq",PASSWORD)))
            .andExpect(jsonPath("$.inventory",hasItems("包材","茶葉","底料")))
            .andExpect(jsonPath("$.prep",contains("底料")));
    }
}
