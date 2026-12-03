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

// 總部分店管理（055）：新增、修改、停用、修改紀錄；停用的分店帳號不能登入，總部報表照樣看得到。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:store_admin;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class StoreAdminApiTest {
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
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (NULL,70,'s_hq',?,'總部小陳','HQ',TRUE)",passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,71,'s_mgr',?,'前鎮店長','MANAGER',TRUE)",passwords.encode(PASSWORD));
    }

    private String createBody(String code, String name, String city) {
        return "{\"code\":\""+code+"\",\"name\":\""+name+"\",\"city\":\""+city+"\",\"address\":\"高雄市鳳山區光復路一段1號\",\"phone\":\"07-1234567\",\"posPassword\":\"tea2026ok\"}";
    }

    @Test
    void createUpdateAndAuditLog() throws Exception {
        mvc.perform(post("/api/hq-stores").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content(createBody("fs","鳳山店","高雄市")))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.store.code").value("FS"))
            .andExpect(jsonPath("$.store.region").value("南部"))
            .andExpect(jsonPath("$.store.active").value(true))
            .andExpect(jsonPath("$.logs[0].action").value("CREATE"))
            .andExpect(jsonPath("$.logs[0].staffName").value("總部小陳"));
        long id=jdbc.queryForObject("SELECT store_id FROM store WHERE code='FS'",Long.class);
        // POS 前台、後台帳號跟著建（071）
        assertEquals("POS",jdbc.queryForObject("SELECT level FROM staff_account WHERE username='fs_pos' AND store_id=?",String.class,id));
        assertEquals("POS_BACK",jdbc.queryForObject("SELECT level FROM staff_account WHERE username='fs_back' AND store_id=?",String.class,id));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"fs_pos\",\"password\":\"tea2026ok\"}")).andExpect(status().isOk());

        // 代碼、名稱不能重複；縣市要在清單裡；座標要一起給
        mvc.perform(post("/api/hq-stores").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content(createBody("FS","另一間","高雄市"))).andExpect(status().isConflict());
        mvc.perform(post("/api/hq-stores").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content(createBody("XX","鳳山店","高雄市"))).andExpect(status().isConflict());
        mvc.perform(post("/api/hq-stores").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content(createBody("YY","火星店","火星市"))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/hq-stores").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"ZZ\",\"name\":\"半座標店\",\"city\":\"臺中市\",\"lat\":24.1}")).andExpect(status().isBadRequest());

        // 修改：記下改了哪些欄位
        mvc.perform(put("/api/hq-stores/"+id).with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"鳳山中山店\",\"city\":\"高雄市\",\"address\":\"高雄市鳳山區光復路一段1號\",\"phone\":\"07-7654321\",\"lat\":22.6270000,\"lng\":120.3590000}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.store.name").value("鳳山中山店"))
            .andExpect(jsonPath("$.store.lat").value(22.627))
            .andExpect(jsonPath("$.logs[0].action").value("UPDATE"))
            .andExpect(jsonPath("$.logs[0].detail",containsString("名稱：鳳山店 → 鳳山中山店")))
            .andExpect(jsonPath("$.logs[0].detail",containsString("電話：07-1234567 → 07-7654321")))
            .andExpect(jsonPath("$.logs[0].detail",containsString("座標：（空） → 22.627, 120.359")));
        // 沒有改東西：不記錄
        mvc.perform(put("/api/hq-stores/"+id).with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"鳳山中山店\",\"city\":\"高雄市\",\"address\":\"高雄市鳳山區光復路一段1號\",\"phone\":\"07-7654321\",\"lat\":22.627,\"lng\":120.359}"))
            .andExpect(jsonPath("$.logs.length()").value(2));
        // 沒給座標、地址沒改：沿用原本（地圖上微調過）的座標，不會被清掉
        mvc.perform(put("/api/hq-stores/"+id).with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"鳳山中山店\",\"city\":\"高雄市\",\"address\":\"高雄市鳳山區光復路一段1號\",\"phone\":\"07-1112222\"}"))
            .andExpect(jsonPath("$.store.lat").value(22.627))
            .andExpect(jsonPath("$.store.lng").value(120.359));
        // 地址改了又沒給座標：後端自動找；找不到（測試沒有地圖 key）就留空，不擋儲存
        mvc.perform(put("/api/hq-stores/"+id).with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"鳳山中山店\",\"city\":\"高雄市\",\"address\":\"鳳山區中山路2號\",\"phone\":\"07-1112222\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.store.address").value("鳳山區中山路2號"))
            .andExpect(jsonPath("$.store.lat").value((Object) null));

        mvc.perform(get("/api/hq-stores").with(login("s_hq",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[?(@.code=='QZ')].staffCount",contains(1)));
        mvc.perform(get("/api/hq-stores/cities").with(login("s_hq",PASSWORD)))
            .andExpect(jsonPath("$.length()").value(22))
            .andExpect(jsonPath("$[?(@.city=='澎湖縣')].region",contains("離島")));
    }

    @Test
    void deactivatedStoreCannotLoginButHqStillSeesIt() throws Exception {
        String loginBody="{\"username\":\"s_mgr\",\"password\":\""+PASSWORD+"\"}";
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(loginBody)).andExpect(status().isOk());

        // 停用一定要寫原因
        mvc.perform(put("/api/hq-stores/1/active").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":false}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/hq-stores/1/active").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":false,\"reason\":\"店面整修\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.store.active").value(false))
            .andExpect(jsonPath("$.logs[0].action").value("DEACTIVATE"))
            .andExpect(jsonPath("$.logs[0].detail").value("店面整修"));

        // 該店帳號：不能登入；已經登入的也被擋
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(loginBody))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.message",containsString("已停用")));
        mvc.perform(get("/api/auth/me").with(login("s_mgr",PASSWORD))).andExpect(status().isForbidden());
        mvc.perform(get("/api/orders").with(login("s_mgr",PASSWORD))).andExpect(status().isForbidden());

        // 總部：報表、分店管理照樣看得到
        mvc.perform(get("/api/hq-reports?mode=day&date=2026-10-28").with(login("s_hq",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.summary.revenue").value(185.0))
            .andExpect(jsonPath("$.byStore[0].active").value(false));
        mvc.perform(get("/api/hq-stores/1").with(login("s_hq",PASSWORD))).andExpect(status().isOk());

        // 重新啟用
        mvc.perform(put("/api/hq-stores/1/active").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":true}"))
            .andExpect(jsonPath("$.store.active").value(true))
            .andExpect(jsonPath("$.logs[0].action").value("ACTIVATE"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(loginBody)).andExpect(status().isOk());
    }

    @Test
    void onlyHq() throws Exception {
        mvc.perform(get("/api/hq-stores").with(login("s_mgr",PASSWORD))).andExpect(status().isForbidden());
        mvc.perform(post("/api/hq-stores").with(login("s_mgr",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content(createBody("FS","鳳山店","高雄市"))).andExpect(status().isForbidden());
    }

    @Test
    void hqCreatesManagerAccountForStore() throws Exception {
        // 密碼要有英文和數字、不能包含帳號；帳號不分大小寫不能重複
        for (String bad : java.util.List.of(
                "{\"username\":\"qz_boss\",\"name\":\"新店長\",\"password\":\"abcdefgh\"}",
                "{\"username\":\"qz_boss\",\"name\":\"新店長\",\"password\":\"qz_boss123\"}",
                "{\"username\":\"q\",\"name\":\"新店長\",\"password\":\"Tea2026ok\"}")) {
            mvc.perform(post("/api/hq-stores/1/managers").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/hq-stores/1/managers").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"S_MGR\",\"name\":\"撞名\",\"password\":\"Tea2026ok\"}")).andExpect(status().isConflict());
        mvc.perform(post("/api/hq-stores/1/managers").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"qz_boss\",\"name\":\"新店長\",\"password\":\"Tea2026ok\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.managers[*].username",hasItem("qz_boss")))
            .andExpect(jsonPath("$.logs[0].detail").value("新增店長帳號：qz_boss（新店長）"));
        // 新帳號可以登入，是這間店的店長
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"qz_boss\",\"password\":\"Tea2026ok\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.staff.level").value("MANAGER"))
            .andExpect(jsonPath("$.staff.storeId").value(1));
        // 停用店長帳號：要寫原因，停用後不能登入、已登入的 token 也失效；可以重新啟用
        long boss=jdbc.queryForObject("SELECT staff_id FROM staff_account WHERE username='qz_boss'",Long.class);
        mvc.perform(put("/api/hq-stores/1/managers/"+boss+"/active").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":false}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/hq-stores/2/managers/"+boss+"/active").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":false,\"reason\":\"離職\"}")).andExpect(status().isNotFound());
        mvc.perform(put("/api/hq-stores/1/managers/"+boss+"/active").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":false,\"reason\":\"離職\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.managers[?(@.username=='qz_boss')].active").value(false))
            .andExpect(jsonPath("$.logs[0].detail").value("停用店長帳號：qz_boss（新店長）；原因：離職"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"qz_boss\",\"password\":\"Tea2026ok\"}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(put("/api/hq-stores/1/managers/"+boss+"/active").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.logs[0].detail").value("重新啟用店長帳號：qz_boss（新店長）"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"qz_boss\",\"password\":\"Tea2026ok\"}"))
            .andExpect(status().isOk());
        // 店長不能用這支 API；停用的分店不能新增
        mvc.perform(post("/api/hq-stores/1/managers").with(login("s_mgr",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"qz_boss2\",\"name\":\"x\",\"password\":\"Tea2026ok\"}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/hq-stores/1/active").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"active\":false,\"reason\":\"整修\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/hq-stores/1/managers").with(login("s_hq",PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"qz_boss3\",\"name\":\"x\",\"password\":\"Tea2026ok\"}")).andExpect(status().isConflict());
    }
}
