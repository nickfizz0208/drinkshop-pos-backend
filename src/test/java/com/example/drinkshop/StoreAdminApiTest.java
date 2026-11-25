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
        return "{\"code\":\""+code+"\",\"name\":\""+name+"\",\"city\":\""+city+"\",\"address\":\"高雄市鳳山區光復路一段1號\",\"phone\":\"07-1234567\"}";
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
}
