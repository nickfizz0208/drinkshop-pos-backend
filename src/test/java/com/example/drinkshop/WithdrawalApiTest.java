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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import javax.sql.DataSource;
import java.math.BigDecimal;
import static com.example.drinkshop.TestLogin.login;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// 取料登記（067）：POS 後台選人登記、店長記自己；作廢留紀錄；不改帳面；各店分開；其他帳號不能用。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:withdrawal;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class WithdrawalApiTest {
    private static final String PASSWORD="Test-password-123";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PasswordEncoder passwords;

    @BeforeEach
    void setup() {
        jdbc.execute("DROP ALL OBJECTS");
        new ResourceDatabasePopulator(new ClassPathResource("schema-h2.sql"),new ClassPathResource("data-h2.sql")).execute(dataSource);
        jdbc.update("INSERT INTO store(store_id,code,name) VALUES (2,'TS','測試店')");
        add(1,90,"w_back","POS 後台","POS_BACK"); add(1,91,"w_front","POS 前台","POS");
        add(1,92,"w_staff","店員小王","STAFF"); add(1,93,"w_mgr","店長","MANAGER");
        add(2,94,"w_back2","別店後台","POS_BACK"); add(2,95,"w_staff2","別店店員","STAFF");
    }
    private void add(long store,int id,String username,String name,String level) {
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (?,?,?,?,?,?,TRUE)",
            store,id,username,passwords.encode(PASSWORD),name,level);
    }
    private ResultActions send(String user, MockHttpServletRequestBuilder req, String body) throws Exception {
        return mvc.perform(req.with(login(user,PASSWORD)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void posBackRecordsForStaffAndVoids() throws Exception {
        // 帳面：紅茶包只剩 1，等一下拿 2 → 帳面不足（-1），照樣登記
        setBook(3,"1"); setBook(6,"100"); setBook(1,"200");
        // 後台一定要選人；不能選共用帳號、別間店的人
        send("w_back",post("/api/material-withdrawals"),"{\"lines\":[{\"inventoryId\":3,\"qty\":2}]}").andExpect(status().isBadRequest());
        send("w_back",post("/api/material-withdrawals"),"{\"staffId\":91,\"lines\":[{\"inventoryId\":3,\"qty\":2}]}").andExpect(status().isBadRequest());
        send("w_back",post("/api/material-withdrawals"),"{\"staffId\":95,\"lines\":[{\"inventoryId\":3,\"qty\":2}]}").andExpect(status().isBadRequest());
        send("w_back",post("/api/material-withdrawals"),"{\"staffId\":92,\"lines\":[{\"inventoryId\":3,\"qty\":2},{\"inventoryId\":3,\"qty\":1}]}").andExpect(status().isBadRequest());
        send("w_back",post("/api/material-withdrawals"),"{\"staffId\":92,\"lines\":[{\"inventoryId\":3,\"qty\":0}]}").andExpect(status().isBadRequest());
        send("w_back",post("/api/material-withdrawals"),"{\"staffId\":92,\"note\":\"補吧台\",\"lines\":[{\"inventoryId\":3,\"qty\":2},{\"inventoryId\":6,\"qty\":10}]}")
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].takenByName").value("店員小王"))
            .andExpect(jsonPath("$[0].recordedByName").value("POS 後台"))
            .andExpect(jsonPath("$[0].note").value("補吧台"));
        // 店長帳號不能登記取料（只能在 POS 後台）；後台可以選店長當拿取的人
        send("w_mgr",post("/api/material-withdrawals"),"{\"lines\":[{\"inventoryId\":1,\"qty\":50}]}").andExpect(status().isForbidden());
        send("w_mgr",post("/api/material-withdrawals"),"{\"staffId\":93,\"lines\":[{\"inventoryId\":1,\"qty\":50}]}").andExpect(status().isForbidden());
        send("w_back",post("/api/material-withdrawals"),"{\"staffId\":93,\"lines\":[{\"inventoryId\":1,\"qty\":50}]}")
            .andExpect(status().isCreated()).andExpect(jsonPath("$[0].takenByName").value("店長"));
        mvc.perform(get("/api/material-withdrawals").with(login("w_back",PASSWORD))).andExpect(jsonPath("$.length()").value(3));
        // 即時帳面：登記就扣，可以扣成負數
        assertBook(3,"-1"); assertBook(6,"90"); assertBook(1,"150");
        // 作廢：要寫原因；作廢過不能再作廢；別間店看不到
        long id=jdbc.queryForObject("SELECT MIN(withdrawal_id) FROM material_withdrawal",Long.class);
        send("w_back",post("/api/material-withdrawals/"+id+"/void"),"{\"reason\":\"\"}").andExpect(status().isBadRequest());
        send("w_back2",post("/api/material-withdrawals/"+id+"/void"),"{\"reason\":\"x\"}").andExpect(status().isNotFound());
        send("w_back",post("/api/material-withdrawals/"+id+"/void"),"{\"reason\":\"數量打錯\"}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.voided").value(true)).andExpect(jsonPath("$.voidReason").value("數量打錯"));
        send("w_back",post("/api/material-withdrawals/"+id+"/void"),"{\"reason\":\"再一次\"}").andExpect(status().isConflict());
        assertBook(3,"1"); // 作廢加回去，重複作廢不會再加
        mvc.perform(get("/api/material-withdrawals").with(login("w_back2",PASSWORD))).andExpect(jsonPath("$.length()").value(0));
        // 後台不能作廢以前的，店長可以
        jdbc.update("UPDATE material_withdrawal SET business_date=DATEADD(DAY,-1,business_date) WHERE withdrawal_id=?",id+1);
        send("w_back",post("/api/material-withdrawals/"+(id+1)+"/void"),"{\"reason\":\"x\"}").andExpect(status().isForbidden());
        send("w_mgr",post("/api/material-withdrawals/"+(id+1)+"/void"),"{\"reason\":\"昨天打錯\"}").andExpect(status().isOk());
        assertBook(6,"100");
        // 帳面異動紀錄：每次變動一筆，新的在前；只有店長看得到
        mvc.perform(get("/api/inventory-movements").param("inventoryId","3").with(login("w_mgr",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].type").value("WITHDRAW_VOID"))
            .andExpect(jsonPath("$[0].bookBefore").value(-1.0))
            .andExpect(jsonPath("$[0].bookAfter").value(1.0))
            .andExpect(jsonPath("$[1].type").value("WITHDRAW"))
            .andExpect(jsonPath("$[1].qtyChange").value(-2.0))
            .andExpect(jsonPath("$[1].staffName").value("POS 後台"))
            .andExpect(jsonPath("$[1].note").value("取料：店員小王"));
        mvc.perform(get("/api/inventory-movements").param("inventoryId","3").with(login("w_back",PASSWORD))).andExpect(status().isForbidden());
        assertEquals(5,jdbc.queryForObject("SELECT COUNT(*) FROM inventory_movement",Integer.class));
        // 全店異動：可以只看一種類型
        mvc.perform(get("/api/inventory-movements").param("type","WITHDRAW").with(login("w_mgr",PASSWORD)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3)).andExpect(jsonPath("$[0].inventoryName").exists());
        mvc.perform(get("/api/inventory-movements").param("type","NOPE").with(login("w_mgr",PASSWORD))).andExpect(status().isBadRequest());
        // 庫存總覽：帳面、最近 7 天取料（作廢的不算）
        mvc.perform(get("/api/warehouse/stock").with(login("w_mgr",PASSWORD)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.inventoryId==1)].bookQty").value(150.0))
            .andExpect(jsonPath("$[?(@.inventoryId==1)].withdrawn7d").value(50.0))
            .andExpect(jsonPath("$[?(@.inventoryId==3)].withdrawn7d").value(0));
        mvc.perform(get("/api/warehouse/stock").with(login("w_back",PASSWORD))).andExpect(status().isForbidden());
    }

    private void setBook(long inventoryId, String qty) {
        jdbc.update("MERGE INTO store_inventory (store_id,inventory_id,book_qty) KEY (store_id,inventory_id) VALUES (1,?,?)",inventoryId,new BigDecimal(qty));
    }
    private void assertBook(long inventoryId, String qty) {
        assertEquals(0,new BigDecimal(qty).compareTo(jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=?",BigDecimal.class,inventoryId)));
    }

    @Test
    void onlyPosBackAndManager() throws Exception {
        for (String user : new String[]{"w_front","w_staff"}) {
            mvc.perform(get("/api/material-withdrawals").with(login(user,PASSWORD))).andExpect(status().isForbidden());
            send(user,post("/api/material-withdrawals"),"{\"staffId\":92,\"lines\":[{\"inventoryId\":3,\"qty\":1}]}").andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/material-withdrawals/items").with(login("w_back",PASSWORD))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(8));
    }
}
