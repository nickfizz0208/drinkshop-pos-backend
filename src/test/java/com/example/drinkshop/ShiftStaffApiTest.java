package com.example.drinkshop;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.hamcrest.Matchers.hasSize;
import static com.example.drinkshop.TestLogin.login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 上下班打卡 API 整合測試。 */
@SpringBootTest(properties = {
        "spring.config.import=",
        "pos.demo.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:pos_shift_staff_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "pos.photo-directory=build/test-photos-shift-staff"
})
@AutoConfigureMockMvc
class ShiftStaffApiTest {
    private static final String PASSWORD = "pass1234";
    private static final String PIN = "2580";

    @Autowired MockMvc mvc;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwords;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void reset() {
        jdbc.execute("DROP ALL OBJECTS");
        new ResourceDatabasePopulator(new ClassPathResource("schema-h2.sql"), new ClassPathResource("data-h2.sql"))
                .execute(dataSource);
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,10,'s_staff',?,'測試員工','STAFF',TRUE)", passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,11,'s_manager',?,'測試店長','MANAGER',TRUE)", passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,12,'s_left',?,'離職員工','STAFF',FALSE)", passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,13,'s_other',?,'其他員工','STAFF',TRUE)", passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,14,'s_pos',?,'門市 POS 後台','POS_BACK',TRUE)", passwords.encode(PASSWORD));
        // 066：打卡在 POS 後台；POS 前台不能打卡
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,15,'s_front',?,'門市 POS 前台','POS',TRUE)", passwords.encode(PASSWORD));
        // 打卡密碼（064）：測試員工都先設好
        jdbc.update("UPDATE staff_account SET clock_pin_hash=? WHERE staff_id IN (10,11,12,13)", passwords.encode(PIN));
    }

    private void openToday() {
        var now = LocalDateTime.now(ZoneId.of("Asia/Taipei"));
        jdbc.update("INSERT INTO daily_shift(store_id,business_date,status,opened_by,opened_at,petty_cash,roles_json) VALUES (1,?,'OPEN',11,?,2000,'[]')", now.toLocalDate(), now);
    }

    private org.springframework.test.web.servlet.ResultActions clock(String action, long staffId) throws Exception {
        return clock(action, staffId, PIN);
    }

    private org.springframework.test.web.servlet.ResultActions clock(String action, long staffId, String pin) throws Exception {
        // 上下班打卡只限 POS 共用帳號，要輸入本人的打卡密碼
        return mvc.perform(post("/api/shift-staff/" + action).with(login("s_pos", PASSWORD))
                .contentType(MediaType.APPLICATION_JSON).content("{\"staffId\":" + staffId + ",\"pin\":\"" + pin + "\"}"));
    }

    @Test
    void cannotClockInBeforeShiftOpens() throws Exception {
        clock("clock-in", 10).andExpect(status().isConflict());
        mvc.perform(get("/api/shift-staff/today").with(login("s_staff", PASSWORD)))
                .andExpect(jsonPath("$.shiftStatus").value("NONE"))
                .andExpect(jsonPath("$.records", hasSize(0)));
    }

    @Test
    void todayShowsShiftStatusAndRecords() throws Exception {
        openToday();
        clock("clock-in", 10).andExpect(status().isCreated());
        mvc.perform(get("/api/shift-staff/today").with(login("s_staff", PASSWORD)))
                .andExpect(jsonPath("$.shiftStatus").value("OPEN"))
                .andExpect(jsonPath("$.records", hasSize(1)))
                .andExpect(jsonPath("$.records[0].onDuty").value(true));
    }

    @Test
    void clockInOutAndMultipleTimesPerDay() throws Exception {
        openToday();
        clock("clock-in", 10).andExpect(status().isCreated())
                .andExpect(jsonPath("$.staffName").value("測試員工"))
                .andExpect(jsonPath("$.onDuty").value(true));
        // 還在班不能重複上班打卡
        clock("clock-in", 10).andExpect(status().isConflict());
        mvc.perform(get("/api/shift-staff/on-duty").with(login("s_pos", PASSWORD)))
                .andExpect(jsonPath("$", hasSize(1)));

        clock("clock-out", 10).andExpect(status().isOk()).andExpect(jsonPath("$.onDuty").value(false));
        clock("clock-out", 10).andExpect(status().isConflict());
        mvc.perform(get("/api/shift-staff/on-duty").with(login("s_pos", PASSWORD)))
                .andExpect(jsonPath("$", hasSize(0)));

        // 同一天可以再上班
        clock("clock-in", 10).andExpect(status().isCreated());
        mvc.perform(get("/api/shift-staff").with(login("s_staff", PASSWORD)))
                .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    void staffOnlySeeOnDutyAndOwnRecords() throws Exception {
        openToday();
        clock("clock-in", 11).andExpect(status().isCreated());   // 店長：在班
        clock("clock-in", 13).andExpect(status().isCreated());   // 另一位員工：上班後下班
        clock("clock-out", 13).andExpect(status().isOk());
        clock("clock-in", 10).andExpect(status().isCreated());   // 自己

        // 一般員工：看得到在班的店長和自己，看不到已下班的別人
        mvc.perform(get("/api/shift-staff/today").with(login("s_staff", PASSWORD)))
                .andExpect(jsonPath("$.canViewAll").value(false))
                .andExpect(jsonPath("$.records", hasSize(2)))
                .andExpect(jsonPath("$.records[?(@.staffId == 13)]").isEmpty());
        mvc.perform(get("/api/shift-staff").with(login("s_staff", PASSWORD)))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].staffId").value(10));
        mvc.perform(get("/api/shift-staff/mine").with(login("s_staff", PASSWORD)))
                .andExpect(jsonPath("$", hasSize(1)));

        // 店長：全部
        mvc.perform(get("/api/shift-staff/today").with(login("s_manager", PASSWORD)))
                .andExpect(jsonPath("$.canViewAll").value(true))
                .andExpect(jsonPath("$.records", hasSize(3)));
        mvc.perform(get("/api/shift-staff").with(login("s_manager", PASSWORD)))
                .andExpect(jsonPath("$", hasSize(3)));
    }

    // 權限分級：打卡、看在班只限 POS；自己的打卡紀錄 POS 不能看
    @Test
    void clockIsPosOnlyAndRecordsAreForPersonalAccounts() throws Exception {
        openToday();
        for (String user : java.util.List.of("s_staff", "s_manager", "s_front")) {
            mvc.perform(post("/api/shift-staff/clock-in").with(login(user, PASSWORD))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"staffId\":10,\"pin\":\"2580\"}"))
                    .andExpect(status().isForbidden());
            mvc.perform(get("/api/shift-staff/on-duty").with(login(user, PASSWORD)))
                    .andExpect(status().isForbidden());
        }
        for (String path : java.util.List.of("/api/shift-staff/mine", "/api/shift-staff")) {
            mvc.perform(get(path).with(login("s_pos", PASSWORD))).andExpect(status().isForbidden());
            mvc.perform(get(path).with(login("s_staff", PASSWORD))).andExpect(status().isOk());
        }
        // 今日狀態 POS 也要用（打卡畫面判斷開班、在班）
        mvc.perform(get("/api/shift-staff/today").with(login("s_pos", PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shiftStatus").value("OPEN"));
    }

    @Test
    void rejectsUnknownOrInactiveStaff() throws Exception {
        openToday();
        clock("clock-in", 999).andExpect(status().isBadRequest());
        clock("clock-in", 12).andExpect(status().isBadRequest());
    }

    @Test
    void onlyManagerCanEditOrDelete() throws Exception {
        openToday();
        var body = clock("clock-in", 10).andReturn().getResponse().getContentAsString();
        long id = mapper.readTree(body).get("shiftStaffId").asLong();
        var clockIn = mapper.readTree(body).get("clockInAt").asText();
        String update = "{\"clockInAt\":\"" + clockIn + "\",\"clockOutAt\":\"" +
                LocalDateTime.parse(clockIn).plusHours(4) + "\",\"reason\":\"忘記打下班\"}";

        mvc.perform(put("/api/shift-staff/" + id).with(login("s_staff", PASSWORD))
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/shift-staff/" + id).with(login("s_manager", PASSWORD))
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onDuty").value(false))
                .andExpect(jsonPath("$.updatedBy").value(11));

        // 下班早於上班
        String bad = "{\"clockInAt\":\"" + clockIn + "\",\"clockOutAt\":\"" +
                LocalDateTime.parse(clockIn).minusHours(1) + "\",\"reason\":\"x\"}";
        mvc.perform(put("/api/shift-staff/" + id).with(login("s_manager", PASSWORD))
                        .contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(status().isBadRequest());

        mvc.perform(delete("/api/shift-staff/" + id).with(login("s_staff", PASSWORD)).param("reason", "打錯"))
                .andExpect(status().isForbidden());
        // 刪除也要填原因
        mvc.perform(delete("/api/shift-staff/" + id).with(login("s_manager", PASSWORD)))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/api/shift-staff/" + id).with(login("s_manager", PASSWORD)).param("reason", "打錯"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/shift-staff").with(login("s_staff", PASSWORD)))
                .andExpect(jsonPath("$", hasSize(0)));
        // 修改紀錄：新的在前；員工看不到
        mvc.perform(get("/api/shift-staff/audit").with(login("s_manager", PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].action").value("DELETE"))
                .andExpect(jsonPath("$[0].reason").value("打錯"))
                .andExpect(jsonPath("$[1].action").value("UPDATE"))
                .andExpect(jsonPath("$[1].reason").value("忘記打下班"))
                .andExpect(jsonPath("$[1].oldClockOutAt").doesNotExist())
                .andExpect(jsonPath("$[1].changedByName").value("測試店長"));
        mvc.perform(get("/api/shift-staff/audit").with(login("s_staff", PASSWORD))).andExpect(status().isForbidden());
    }

    @Test
    void updateNeedsReason() throws Exception {
        openToday();
        var body = clock("clock-in", 10).andReturn().getResponse().getContentAsString();
        long id = mapper.readTree(body).get("shiftStaffId").asLong();
        var clockIn = mapper.readTree(body).get("clockInAt").asText();
        mvc.perform(put("/api/shift-staff/" + id).with(login("s_manager", PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"clockInAt\":\"" + clockIn + "\",\"clockOutAt\":null}"))
                .andExpect(status().isBadRequest());
        org.junit.jupiter.api.Assertions.assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM shift_staff_audit_log", Integer.class));
    }

    // 打卡密碼（064）：輸錯不能打卡，錯 5 次鎖住；沒設定的人不能打卡
    @Test
    void clockNeedsOwnPin() throws Exception {
        openToday();
        clock("clock-in", 10, "1111").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("打卡密碼錯誤，還可以再試 4 次"));
        mvc.perform(post("/api/shift-staff/clock-in").with(login("s_pos", PASSWORD))
                .contentType(MediaType.APPLICATION_JSON).content("{\"staffId\":10}")).andExpect(status().isBadRequest());
        // 錯的次數不會因為打卡失敗而回滾
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbc.queryForObject("SELECT clock_pin_failed FROM staff_account WHERE staff_id=10", Integer.class));
        clock("clock-in", 10).andExpect(status().isCreated());
        org.junit.jupiter.api.Assertions.assertEquals(0, jdbc.queryForObject("SELECT clock_pin_failed FROM staff_account WHERE staff_id=10", Integer.class));
        for (int i = 0; i < 4; i++) clock("clock-out", 10, "1111").andExpect(status().isBadRequest());
        clock("clock-out", 10, "1111").andExpect(status().isTooManyRequests());
        // 鎖住時密碼對了也不行
        clock("clock-out", 10).andExpect(status().isTooManyRequests());
        // 沒設定打卡密碼
        jdbc.update("UPDATE staff_account SET clock_pin_hash=NULL WHERE staff_id=13");
        clock("clock-in", 13).andExpect(status().isConflict());
    }

    @Test
    void staffSetsOwnPinAndManagerCanOnlyReset() throws Exception {
        openToday();
        jdbc.update("UPDATE staff_account SET clock_pin_hash=NULL WHERE staff_id=13");
        mvc.perform(get("/api/shift-staff/pin").with(login("s_other", PASSWORD))).andExpect(jsonPath("$.set").value(false));
        // 登入密碼不對、太好猜、不是數字都不行
        for (String bad : java.util.List.of("{\"password\":\"wrong\",\"pin\":\"3691\"}", "{\"password\":\"pass1234\",\"pin\":\"1234\"}",
                "{\"password\":\"pass1234\",\"pin\":\"0000\"}", "{\"password\":\"pass1234\",\"pin\":\"12a4\"}")) {
            mvc.perform(put("/api/shift-staff/pin").with(login("s_other", PASSWORD)).contentType(MediaType.APPLICATION_JSON).content(bad))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(put("/api/shift-staff/pin").with(login("s_other", PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"pass1234\",\"pin\":\"3691\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/shift-staff/pin").with(login("s_other", PASSWORD))).andExpect(jsonPath("$.set").value(true));
        clock("clock-in", 13, "3691").andExpect(status().isCreated());
        // POS 共用帳號不能設定
        mvc.perform(put("/api/shift-staff/pin").with(login("s_pos", PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"pass1234\",\"pin\":\"3691\"}")).andExpect(status().isForbidden());
        // 員工不能重設別人的；店長重設要填原因，會留紀錄
        mvc.perform(post("/api/shift-staff/pin/13/reset").with(login("s_staff", PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"忘記\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/shift-staff/pin/13/reset").with(login("s_manager", PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/shift-staff/pin/13/reset").with(login("s_manager", PASSWORD)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"員工忘記密碼\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/shift-staff/pin").with(login("s_other", PASSWORD))).andExpect(jsonPath("$.set").value(false));
        mvc.perform(get("/api/shift-staff/audit").with(login("s_manager", PASSWORD)))
                .andExpect(jsonPath("$[0].action").value("PIN_RESET"))
                .andExpect(jsonPath("$[0].staffName").value("其他員工"));
        // 員工清單標出有沒有設定
        mvc.perform(get("/api/staff").with(login("s_pos", PASSWORD)))
                .andExpect(jsonPath("$[?(@.staffId==13)].clockPinSet").value(false))
                .andExpect(jsonPath("$[?(@.staffId==10)].clockPinSet").value(true));
    }
}
