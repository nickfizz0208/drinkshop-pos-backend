package com.example.drinkshop;

import com.example.drinkshop.service.DailyShiftService;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import static com.example.drinkshop.TestLogin.login;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// 店面管理（069）：店長設自動關店時間、管自己店的店員與 POS 帳號；時間到系統關班並打卡下班。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false", "pos.auto-close.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:storemanage;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class StoreManageApiTest {
    private static final String PASSWORD="Test-password-123";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PasswordEncoder passwords;
    @Autowired DailyShiftService shifts;

    @BeforeEach
    void setup() {
        jdbc.execute("DROP ALL OBJECTS");
        new ResourceDatabasePopulator(new ClassPathResource("schema-h2.sql")).execute(dataSource);
        jdbc.update("INSERT INTO store(store_id,code,name) VALUES (2,'TS','測試店')");
        add(1,90,"m_mgr","店長","MANAGER"); add(1,91,"m_staff","店員小王","STAFF"); add(1,92,"m_new","新進小李","TRAINEE");
        add(1,93,"m_front","POS 前台","POS"); add(2,94,"m_mgr2","別店店長","MANAGER"); add(2,95,"m_other","別店店員","STAFF");
    }
    private void add(long store,int id,String username,String name,String level) {
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (?,?,?,?,?,?,TRUE)",
            store,id,username,passwords.encode(PASSWORD),name,level);
    }
    private ResultActions send(String user, MockHttpServletRequestBuilder req, String body) throws Exception {
        return mvc.perform(req.with(login(user,PASSWORD)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void managerSetsAutoCloseTime() throws Exception {
        mvc.perform(get("/api/store-manage/settings").with(login("m_mgr",PASSWORD)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.storeId").value(1)).andExpect(jsonPath("$.autoCloseTime").value((Object) null));
        send("m_mgr",put("/api/store-manage/settings"),"{\"autoCloseTime\":\"25:00\"}").andExpect(status().isBadRequest());
        send("m_mgr",put("/api/store-manage/settings"),"{\"autoCloseTime\":\"22:30\"}").andExpect(status().isOk()).andExpect(jsonPath("$.autoCloseTime").value("22:30"));
        // 一定要有時間（時間到一定自動關店）
        send("m_mgr",put("/api/store-manage/settings"),"{\"autoCloseTime\":null}").andExpect(status().isBadRequest());
        send("m_mgr",put("/api/store-manage/settings"),"{\"autoCloseTime\":\"08:00\"}").andExpect(status().isOk()).andExpect(jsonPath("$.autoCloseTime").value("08:00"));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM store_audit_log WHERE store_id=1 AND detail LIKE '結算時間%'",Integer.class));
        for (String user : new String[]{"m_staff","m_front"})
            mvc.perform(get("/api/store-manage/settings").with(login(user,PASSWORD))).andExpect(status().isForbidden());
    }

    @Test
    void managerManagesOwnStoreAccounts() throws Exception {
        mvc.perform(get("/api/store-manage/staff").with(login("m_mgr",PASSWORD)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3)); // 店員、新進、POS；不含店長、別店
        // 新增：不能設成新進、店長；密碼要英數；帳號不能重複
        send("m_mgr",post("/api/store-manage/staff"),"{\"username\":\"newbie\",\"name\":\"小陳\",\"level\":\"TRAINEE\",\"password\":\"abc12345\"}").andExpect(status().isBadRequest());
        send("m_mgr",post("/api/store-manage/staff"),"{\"username\":\"boss2\",\"name\":\"小陳\",\"level\":\"MANAGER\",\"password\":\"abc12345\"}").andExpect(status().isBadRequest());
        send("m_mgr",post("/api/store-manage/staff"),"{\"username\":\"chen\",\"name\":\"小陳\",\"level\":\"STAFF\",\"password\":\"12345678\"}").andExpect(status().isBadRequest());
        send("m_mgr",post("/api/store-manage/staff"),"{\"username\":\"M_STAFF\",\"name\":\"小陳\",\"level\":\"STAFF\",\"password\":\"abc12345\"}").andExpect(status().isConflict());
        send("m_mgr",post("/api/store-manage/staff"),"{\"username\":\"chen\",\"name\":\"小陳\",\"level\":\"STAFF\",\"password\":\"abc12345\"}")
            .andExpect(status().isCreated()).andExpect(jsonPath("$.level").value("STAFF")).andExpect(jsonPath("$.active").value(true));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"chen\",\"password\":\"abc12345\"}")).andExpect(status().isOk());
        long chen=jdbc.queryForObject("SELECT staff_id FROM staff_account WHERE username='chen'",Long.class);
        assertEquals(1L,jdbc.queryForObject("SELECT store_id FROM staff_account WHERE staff_id=?",Long.class,chen));
        // 只能新增店員；POS 帳號只能重設密碼
        send("m_mgr",post("/api/store-manage/staff"),"{\"username\":\"pos2\",\"name\":\"x\",\"level\":\"POS\",\"password\":\"abc12345\"}").andExpect(status().isBadRequest());
        send("m_mgr",put("/api/store-manage/staff/92"),"{\"name\":\"李小明\",\"level\":\"STAFF\"}").andExpect(status().isOk()).andExpect(jsonPath("$.level").value("STAFF"));
        send("m_mgr",put("/api/store-manage/staff/91"),"{\"name\":\"店員小王\",\"level\":\"POS\"}").andExpect(status().isBadRequest());
        send("m_mgr",put("/api/store-manage/staff/93"),"{\"name\":\"改名\",\"level\":\"POS\"}").andExpect(status().isForbidden());
        send("m_mgr",put("/api/store-manage/staff/93/active"),"{\"active\":false,\"reason\":\"x\"}").andExpect(status().isForbidden());
        send("m_mgr",put("/api/store-manage/staff/93/password"),"{\"password\":\"front2026a\"}").andExpect(status().isOk());
        // 別店、店長帳號：當作找不到
        send("m_mgr",put("/api/store-manage/staff/95"),"{\"name\":\"x\",\"level\":\"STAFF\"}").andExpect(status().isNotFound());
        send("m_mgr",put("/api/store-manage/staff/90"),"{\"name\":\"x\",\"level\":\"STAFF\"}").andExpect(status().isNotFound());
        // 重設密碼
        send("m_mgr",put("/api/store-manage/staff/"+chen+"/password"),"{\"password\":\"chen9999\"}").andExpect(status().isBadRequest()); // 含帳號
        send("m_mgr",put("/api/store-manage/staff/"+chen+"/password"),"{\"password\":\"newpass99\"}").andExpect(status().isOk());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"chen\",\"password\":\"newpass99\"}")).andExpect(status().isOk());
        // 停用要原因；停用後登不進去；恢復
        send("m_mgr",put("/api/store-manage/staff/91/active"),"{\"active\":false}").andExpect(status().isBadRequest());
        send("m_mgr",put("/api/store-manage/staff/91/active"),"{\"active\":false,\"reason\":\"離職\"}").andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"m_staff\",\"password\":\""+PASSWORD+"\"}")).andExpect(status().isUnauthorized());
        send("m_mgr",put("/api/store-manage/staff/91/active"),"{\"active\":true}").andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
        // 紀錄記在分店修改紀錄，不記密碼
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM store_audit_log WHERE store_id=1",Integer.class) >= 6);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM store_audit_log WHERE detail LIKE '%newpass99%' OR detail LIKE '%abc12345%'",Integer.class));
        // 別人不能用
        mvc.perform(get("/api/store-manage/staff").with(login("m_staff",PASSWORD))).andExpect(status().isForbidden());
        mvc.perform(get("/api/store-manage/staff").with(login("m_front","front2026a"))).andExpect(status().isForbidden());
    }

    @Test
    void autoCloseClosesTheShiftAndClocksEveryoneOut() throws Exception {
        LocalDate day=LocalDate.of(2026,12,3);
        jdbc.update("UPDATE store SET auto_close_time=TIME '22:00' WHERE store_id=1");
        jdbc.update("INSERT INTO daily_shift(store_id,business_date,status,opened_by,opened_at,petty_cash,roles_json) VALUES (1,?,'OPEN',90,?,2000,'[]')",day,day.atTime(9,0));
        jdbc.update("INSERT INTO shift_staff(store_id,business_date,staff_id,clock_in_at) VALUES (1,?,91,?)",day,day.atTime(14,0));
        // 時間還沒到不動
        assertEquals(0,shifts.closeScheduledShifts(day.atTime(21,59)));
        assertEquals(1,shifts.closeScheduledShifts(day.atTime(22,1)));
        assertEquals("CLOSED",jdbc.queryForObject("SELECT status FROM daily_shift WHERE store_id=1 AND business_date=?",String.class,day));
        assertEquals(DailyShiftService.AUTO_CLOSE_TIMED_REASON,jdbc.queryForObject("SELECT diff_reason FROM daily_shift WHERE store_id=1 AND business_date=?",String.class,day));
        assertEquals(day.atTime(22,0),jdbc.queryForObject("SELECT clock_out_at FROM shift_staff WHERE staff_id=91",LocalDateTime.class));
        assertEquals("AUTO_SHIFT_CLOSE",jdbc.queryForObject("SELECT clock_out_source FROM shift_staff WHERE staff_id=91",String.class));
        // 店長事後補記實點
        send("m_mgr",post("/api/daily-shifts/"+day+"/reconcile"),"{\"countedCash\":2000}").andExpect(status().isOk());
        assertTrue(jdbc.queryForObject("SELECT diff_reason FROM daily_shift WHERE store_id=1 AND business_date=?",String.class,day).startsWith(DailyShiftService.AUTO_CLOSE_TIMED_REASON));
        // 時間到之後才重新開班的，那天不再自動關
        jdbc.update("UPDATE daily_shift SET status='OPEN',closed_by=NULL,closed_at=NULL,cups=NULL,expected_cash=NULL,counted_cash=NULL,diff_reason=NULL,revenue_by_payment=NULL,reopened_at=? WHERE store_id=1 AND business_date=?",day.atTime(22,10),day);
        assertEquals(0,shifts.closeScheduledShifts(day.atTime(23,0)));
    }

    @Test
    void closeTimeIsTheBusinessDayBoundary() {
        var eight=java.time.LocalTime.of(8,0); var ten=java.time.LocalTime.of(22,0);
        // 設 08:00：還沒到 8 點都算前一天
        assertEquals(LocalDate.of(2026,12,3),com.example.drinkshop.service.BusinessDay.dateOf(LocalDateTime.of(2026,12,4,7,59),eight));
        assertEquals(LocalDate.of(2026,12,4),com.example.drinkshop.service.BusinessDay.dateOf(LocalDateTime.of(2026,12,4,8,0),eight));
        assertEquals(LocalDateTime.of(2026,12,4,8,0),com.example.drinkshop.service.BusinessDay.settleAt(LocalDate.of(2026,12,3),eight));
        // 設 22:00：22 點以後算明天
        assertEquals(LocalDate.of(2026,12,3),com.example.drinkshop.service.BusinessDay.dateOf(LocalDateTime.of(2026,12,3,21,59),ten));
        assertEquals(LocalDate.of(2026,12,4),com.example.drinkshop.service.BusinessDay.dateOf(LocalDateTime.of(2026,12,3,22,0),ten));
        // 沒設定照日曆
        assertEquals(LocalDate.of(2026,12,4),com.example.drinkshop.service.BusinessDay.dateOf(LocalDateTime.of(2026,12,4,7,59),null));
    }

    @Test
    void lateNightCloseTimeMeansTheNextMorning() {
        LocalDate day=LocalDate.of(2026,12,3);
        assertEquals(day.plusDays(1).atTime(1,0),DailyShiftService.autoCloseAt(day,java.time.LocalTime.of(1,0)));
        assertEquals(day.atTime(22,0),DailyShiftService.autoCloseAt(day,java.time.LocalTime.of(22,0)));
        jdbc.update("UPDATE store SET auto_close_time=TIME '01:00' WHERE store_id=1");
        jdbc.update("INSERT INTO daily_shift(store_id,business_date,status,opened_by,opened_at,petty_cash,roles_json) VALUES (1,?,'OPEN',90,?,2000,'[]')",day,day.atTime(9,0));
        assertEquals(0,shifts.closeScheduledShifts(day.atTime(23,30)));
        // 啟動時的午夜收班也不會搶先關掉（交給定時關店）
        assertEquals(0,shifts.closeOverdueShifts(day.plusDays(1)));
        assertEquals(1,shifts.closeScheduledShifts(day.plusDays(1).atTime(1,5)));
    }
}
