package com.example.drinkshop;

import com.example.drinkshop.dto.CloseShiftRequest;
import com.example.drinkshop.dto.OpenShiftRequest;
import com.example.drinkshop.dto.RawMaterialWastageRequest;
import com.example.drinkshop.dto.StockQuantityRequest;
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
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static com.example.drinkshop.TestLogin.login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 新增模組（庫存、配料、報廢、日結班次）整合測試
 */
@SpringBootTest(properties = {
        "spring.config.import=",
        "pos.demo.enabled=false",
        "pos.raw-wastage.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:pos_new_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "pos.photo-directory=build/test-photos-new"
})
@AutoConfigureMockMvc
public class NewModulesIntegrationTest {

    private static final String TEST_USER = "test_staff";
    private static final String TEST_PASS = "staff123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private Clock clock;

    @org.springframework.boot.test.context.TestConfiguration
    static class TestClock {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        Clock fixedClock() {
            return Clock.fixed(java.time.Instant.parse("2026-10-28T03:00:00Z"),java.time.ZoneId.of("Asia/Taipei"));
        }
    }

    @BeforeEach
    void resetDatabase() {
        try (var connection=dataSource.getConnection()) {
            org.junit.jupiter.api.Assertions.assertTrue(connection.getMetaData().getURL().startsWith("jdbc:h2:mem:"));
        } catch (java.sql.SQLException ex) { throw new RuntimeException(ex); }
        jdbc.execute("DROP ALL OBJECTS");
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator(
                new ClassPathResource("schema-h2.sql"),
                new ClassPathResource("data-h2.sql")
        );
        populator.execute(dataSource);

        // 新增具備合法密碼 hash 的測試員工
        jdbc.update("INSERT INTO staff_account(store_id,staff_id, username, password_hash, name, level, active) " +
                "VALUES (1,10, ?, ?, '門市 POS', 'POS', TRUE)",
                TEST_USER, passwordEncoder.encode(TEST_PASS));
        // 開班人員：在職員工本人（POS 帳號不能當開班人員）
        jdbc.update("INSERT INTO staff_account(store_id,staff_id, username, password_hash, name, level, active) " +
                "VALUES (1,11, 'opener', ?, '開班店員', 'STAFF', TRUE)", passwordEncoder.encode(TEST_PASS));
        jdbc.update("INSERT INTO staff_account(store_id,staff_id, username, password_hash, name, level, active) " +
                "VALUES (1,12, 'left_staff', ?, '離職店員', 'STAFF', FALSE)", passwordEncoder.encode(TEST_PASS));
    }

    @Autowired com.example.drinkshop.repository.PosRepository pos;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

    @Test
    void scheduledClockOutUsesPublishedEndAndKeepsUnmatchedPunchForReview() {
        var day = LocalDate.of(2026, 10, 28);
        jdbc.update("INSERT INTO staff_schedule_published(store_id,work_date,staff_id,start_time,end_time) VALUES (1,?,?,?,?)",
            day, 11L, java.time.LocalTime.of(22, 0), java.time.LocalTime.of(2, 0));
        jdbc.update("INSERT INTO shift_staff(store_id,business_date,staff_id,clock_in_at) VALUES (1,?,?,?),(1,?,?,?),(1,?,?,?)",
            day, 11L, day.atTime(21, 55), day, 10L, day.atTime(23, 0), day, 12L, day.atTime(3, 0));
        jdbc.update("""
            UPDATE daily_shift SET status='CLOSED', closed_by=11, closed_at=?, cups=0,
                expected_cash=petty_cash, counted_cash=petty_cash, revenue_by_payment='{}'
            WHERE business_date=?
            """, day.atTime(23, 59, 59), day);
        var restart = new org.springframework.transaction.support.TransactionTemplate(transactions);
        var zone = clock.getZone();
        var start = day.atTime(20, 0);
        var cutoff = day.plusDays(1).atTime(4, 0);
        var notYet = Clock.fixed(cutoff.minusSeconds(1).atZone(zone).toInstant(), zone);
        restart.executeWithoutResult(status -> new com.example.drinkshop.service.ScheduledClockOut(
            pos, jdbc, notYet, start.toString()).process());
        org.junit.jupiter.api.Assertions.assertNull(jdbc.queryForObject(
            "SELECT clock_out_at FROM shift_staff WHERE staff_id=11", LocalDateTime.class));

        var restartedClock = Clock.fixed(cutoff.atZone(zone).toInstant(), zone);
        restart.executeWithoutResult(status -> {
            var job = new com.example.drinkshop.service.ScheduledClockOut(pos, jdbc, restartedClock, start.toString());
            job.process();
            job.process();
        });
        org.junit.jupiter.api.Assertions.assertEquals(day.plusDays(1).atTime(2, 0), jdbc.queryForObject(
            "SELECT clock_out_at FROM shift_staff WHERE staff_id=11", LocalDateTime.class));
        org.junit.jupiter.api.Assertions.assertEquals("AUTO_SCHEDULE", jdbc.queryForObject(
            "SELECT clock_out_source FROM shift_staff WHERE staff_id=11", String.class));
        org.junit.jupiter.api.Assertions.assertEquals("REVIEW", jdbc.queryForObject(
            "SELECT clock_out_source FROM shift_staff WHERE staff_id=10", String.class));
        org.junit.jupiter.api.Assertions.assertNull(jdbc.queryForObject(
            "SELECT clock_out_at FROM shift_staff WHERE staff_id=10", LocalDateTime.class));
        org.junit.jupiter.api.Assertions.assertNull(jdbc.queryForObject(
            "SELECT clock_out_source FROM shift_staff WHERE staff_id=12", String.class));
    }

    @Test
    void monthlyClockRecordsDescendingAndLimitedToSelectedMonth() throws Exception {
        jdbc.update("UPDATE staff_account SET active=TRUE, password_hash=? WHERE staff_id=2", passwordEncoder.encode(TEST_PASS));
        jdbc.update("UPDATE staff_account SET password_hash=? WHERE staff_id=11", passwordEncoder.encode(TEST_PASS));
        for (String date : new String[]{"2026-10-29", "2026-11-01"}) {
            jdbc.update("INSERT INTO daily_shift(store_id,business_date,status,opened_by,opened_at,petty_cash,roles_json) VALUES (1,?,'OPEN',11,?,0,'[]')",
                date, LocalDate.parse(date).atTime(8, 0));
        }
        for (String stamp : new String[]{"2026-10-28T09:00","2026-10-29T10:00","2026-10-29T08:00","2026-11-01T11:00"}) {
            var in = LocalDateTime.parse(stamp);
            jdbc.update("INSERT INTO shift_staff(store_id,business_date,staff_id,clock_in_at,clock_out_at) VALUES (1,?,11,?,?)",
                in.toLocalDate(), in, in.plusHours(1));
        }
        for (String path : new String[]{"mine", "monthly"}) {
            var actor = path.equals("mine") ? "opener" : "demo_manager";
            mockMvc.perform(get("/api/shift-staff/" + path).param("month","2026-10").with(login(actor, TEST_PASS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].clockInAt").value("2026-10-29T10:00:00"))
                .andExpect(jsonPath("$[1].clockInAt").value("2026-10-29T08:00:00"))
                .andExpect(jsonPath("$[2].clockInAt").value("2026-10-28T09:00:00"));
            mockMvc.perform(get("/api/shift-staff/" + path).param("month","2026-11").with(login(actor, TEST_PASS)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].clockInAt").value("2026-11-01T11:00:00"));
        }
    }

    @Test
    void testInventoryFlow() throws Exception {
        // 1. 查詢所有原料
        mockMvc.perform(get("/api/inventories")
                        .with(login(TEST_USER, TEST_PASS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());

        // 2. 依 ID 查特定原料 (ID: 1)
        mockMvc.perform(get("/api/inventories/1")
                        .with(login(TEST_USER, TEST_PASS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").exists());

        // 3. 校正庫存數量 (ID: 1, 數量: 500.00)
        StockQuantityRequest updateReq = new StockQuantityRequest(new BigDecimal("500.00"));
        mockMvc.perform(put("/api/inventories/1/stock")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(updateReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookQty").value(500.0));

        // 4. 手動扣除庫存 (ID: 1, 扣除: 50.00)
        StockQuantityRequest deductReq = new StockQuantityRequest(new BigDecimal("50.00"));
        mockMvc.perform(post("/api/inventories/1/deduct")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(deductReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookQty").value(450.0));

        // 5. 查詢在售加料清單
        mockMvc.perform(get("/api/inventories/toppings")
                        .with(login(TEST_USER, TEST_PASS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());

        // 6. 更新加料狀態為停售
        mockMvc.perform(put("/api/inventories/toppings/1/status")
                        .param("onSale", "false")
                        .with(login(TEST_USER, TEST_PASS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onSale").value(false));
    }

    @Test
    void testDailyShiftFlow() throws Exception {
        LocalDate testDate = LocalDate.of(2027, 5, 20);

        // 1. 開班
        OpenShiftRequest openReq = new OpenShiftRequest(testDate, new BigDecimal("2000.00"), "[]", 11L);
        mockMvc.perform(post("/api/daily-shifts/open")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(openReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.pettyCash").value(2000.0))
                .andExpect(jsonPath("$.openedBy").value(11));

        // 重複開班：409 並給看得懂的訊息
        mockMvc.perform(post("/api/daily-shifts/open")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(openReq)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("今日已開班，不可重複開班"));

        // 2. 查詢班次
        mockMvc.perform(get("/api/daily-shifts/" + testDate)
                        .with(login(TEST_USER, TEST_PASS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"));

        // 3. 關班結算
        // 關班人員不能是 POS 帳號自己
        mockMvc.perform(post("/api/daily-shifts/close")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CloseShiftRequest(testDate, new BigDecimal("2000.00"), "無短溢", 10L))))
                .andExpect(status().isBadRequest());
        // 不在班的人員不能關班
        CloseShiftRequest closeReq = new CloseShiftRequest(testDate, new BigDecimal("2000.00"), "無短溢", 11L);
        mockMvc.perform(post("/api/daily-shifts/close")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(closeReq)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("所選關班人員目前不在班，請選擇在班人員，或先完成上班打卡"));
        // 員工 11 打卡在班後即可關班
        insertClockIn(testDate, LocalDateTime.now(clock).minusHours(1));
        mockMvc.perform(post("/api/daily-shifts/close")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(closeReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.diffAmount").value(0.0));

        // 重複關班、還沒開班就關班：409 並給看得懂的訊息
        mockMvc.perform(post("/api/daily-shifts/close")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(closeReq)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("今日已關班，不可重複關班"));
        mockMvc.perform(post("/api/daily-shifts/close")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CloseShiftRequest(testDate.plusDays(9), new BigDecimal("0"), null, 11L))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("今日尚未開班，無法關班"));
    }

    @Test
    void reopenCancelsClosingAndContinuesBusiness() throws Exception {
        LocalDate testDate = LocalDate.of(2027, 5, 23);
        String reopen = "{\"businessDate\":\"" + testDate + "\"}";
        // 還沒開班：不能重新開班
        mockMvc.perform(post("/api/daily-shifts/reopen").with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON).content(reopen))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("今日尚未開班，請直接執行開班"));
        mockMvc.perform(post("/api/daily-shifts/open").with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new OpenShiftRequest(testDate, new BigDecimal("1500"), "[]", 11L))))
                .andExpect(status().isCreated());
        // 營業中：不用重新開班
        mockMvc.perform(post("/api/daily-shifts/reopen").with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON).content(reopen))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("今日仍在營業中，無須重新開班"));
        insertClockIn(testDate, LocalDateTime.now(clock).minusHours(1));
        mockMvc.perform(post("/api/daily-shifts/close").with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CloseShiftRequest(testDate, new BigDecimal("1500"), null, 11L))))
                .andExpect(status().isOk());
        // 關班後重新開班：回到 OPEN，關班結果清掉，開班人員與零用金不變
        mockMvc.perform(post("/api/daily-shifts/reopen").with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON).content(reopen))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.closedBy").isEmpty())
                .andExpect(jsonPath("$.openedBy").value(11))
                .andExpect(jsonPath("$.pettyCash").value(1500.0));
        // 重新開班並再次打卡上班後，可以再關一次
        insertClockIn(testDate, LocalDateTime.now(clock));
        mockMvc.perform(post("/api/daily-shifts/close").with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CloseShiftRequest(testDate, new BigDecimal("1500"), null, 11L))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"));
    }

    @Test
    void cashShortageRequiresReason() throws Exception {
        LocalDate testDate = LocalDate.of(2027, 5, 22);
        mockMvc.perform(post("/api/daily-shifts/open")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new OpenShiftRequest(testDate, new BigDecimal("2000"), "[]", 11L))))
                .andExpect(status().isCreated());
        insertClockIn(testDate, LocalDateTime.now(clock).minusHours(1));
        // 短少 10 元沒寫原因：400，班次維持 OPEN
        mockMvc.perform(post("/api/daily-shifts/close")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CloseShiftRequest(testDate, new BigDecimal("1990"), "  ", 11L))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("現金短少 $10（應有 $2000），請填寫差異原因"));
        org.junit.jupiter.api.Assertions.assertEquals("OPEN",
                jdbc.queryForObject("SELECT status FROM daily_shift WHERE business_date=?", String.class, testDate));
        // 寫了原因就可以關班
        mockMvc.perform(post("/api/daily-shifts/close")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CloseShiftRequest(testDate, new BigDecimal("1990"), "找錯零錢", 11L))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.diffAmount").value(-10.0));
    }

    private void insertClockIn(LocalDate businessDate, LocalDateTime clockInAt) {
        jdbc.update("INSERT INTO shift_staff(store_id,business_date, staff_id, clock_in_at) VALUES (1,?, 11, ?)",
                businessDate, clockInAt);
    }

    @Test
    void openShiftRequiresActivePersonAsOpener() throws Exception {
        LocalDate testDate = LocalDate.of(2027, 5, 21);
        // 沒選開班人員、選 POS 帳號自己、選離職員工、選不存在的人：都是 400，而且不會開班
        for (Long opener : new Long[]{null, 10L, 12L, 999L}) {
            mockMvc.perform(post("/api/daily-shifts/open")
                            .with(login(TEST_USER, TEST_PASS))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(new OpenShiftRequest(testDate, new BigDecimal("2000"), "[]", opener))))
                    .andExpect(status().isBadRequest());
        }
        org.junit.jupiter.api.Assertions.assertEquals(0,
                jdbc.queryForObject("SELECT COUNT(*) FROM daily_shift WHERE business_date=?", Integer.class, testDate));
    }

    @Test
    void testWastageFlow() throws Exception {
        // POS 共用帳號不能登記原料報廢、不能看損耗紀錄（只限店員、店長的個人帳號）
        mockMvc.perform(post("/api/wastages/raw-material")
                        .with(login(TEST_USER, TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new RawMaterialWastageRequest(1L, new BigDecimal("1.00"), "打翻"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/wastages/daily-summary").with(login(TEST_USER, TEST_PASS)))
                .andExpect(status().isForbidden());
        mockMvc.perform(head("/api/wastages/daily-summary").with(login(TEST_USER, TEST_PASS)))
                .andExpect(status().isForbidden());
        // 1. 原料報廢 (原料 1 號，報廢 10.00)
        RawMaterialWastageRequest wasteReq = new RawMaterialWastageRequest(1L, new BigDecimal("10.00"), "過期變質");
        mockMvc.perform(post("/api/wastages/raw-material")
                        .with(login("opener", TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(wasteReq)))
                .andExpect(status().isOk());
        // 通報人是目前登入的帳號（店員 opener，staff_id 11），不是前端指定的人；記在原料損耗紀錄，不改盤點欄位
        org.junit.jupiter.api.Assertions.assertEquals(11L,
                jdbc.queryForObject("SELECT reported_by FROM raw_material_wastage WHERE inventory_id=1", Long.class));
        // 前端多帶 staffId 想冒用別人：直接拒絕
        mockMvc.perform(post("/api/wastages/raw-material")
                        .with(login("opener", TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":1,\"wastageQty\":1,\"reason\":\"打翻\",\"staffId\":10}"))
                .andExpect(status().isBadRequest());

        // 2. 當日報廢統計
        mockMvc.perform(get("/api/wastages/daily-summary")
                        .with(login("opener", TEST_PASS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalWastedCount").exists())
                // 損耗金額只算原料報廢（飲品不計成本，021）：中杯紙杯 10 個 × 0.80 = 8
                .andExpect(jsonPath("$.costComplete").value(true))
                .andExpect(jsonPath("$.totalWastageCost").value(8.0))
                .andExpect(jsonPath("$.rawMaterialWastages[0].reason").value("過期變質"))
                .andExpect(jsonPath("$.rawMaterialWastages[0].fromWarehouse").value(false));

        // 3. 從倉庫直接報廢（074）：沒勾的不動帳面；勾了照數量扣帳面、寫一筆 WASTAGE 異動（來源＝報廢編號）
        long store = jdbc.queryForObject("SELECT store_id FROM staff_account WHERE username='opener'", Long.class);
        jdbc.update("MERGE INTO store_inventory (store_id,inventory_id,book_qty) KEY (store_id,inventory_id) VALUES (?,1,50)", store);
        mockMvc.perform(post("/api/wastages/raw-material")
                        .with(login("opener", TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":1,\"wastageQty\":2,\"reason\":\"開封過期\",\"fromWarehouse\":false}"))
                .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(0, new BigDecimal("50").compareTo(jdbc.queryForObject(
                "SELECT book_qty FROM store_inventory WHERE store_id=? AND inventory_id=1", BigDecimal.class, store)));
        mockMvc.perform(post("/api/wastages/raw-material")
                        .with(login("opener", TEST_PASS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inventoryId\":1,\"wastageQty\":3,\"reason\":\"整箱過期\",\"fromWarehouse\":true}"))
                .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(0, new BigDecimal("47").compareTo(jdbc.queryForObject(
                "SELECT book_qty FROM store_inventory WHERE store_id=? AND inventory_id=1", BigDecimal.class, store)));
        long wastageId = jdbc.queryForObject("SELECT wastage_id FROM raw_material_wastage WHERE reason='整箱過期'", Long.class);
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM inventory_movement WHERE movement_type='WASTAGE'", Integer.class));
        org.junit.jupiter.api.Assertions.assertEquals(wastageId, jdbc.queryForObject(
                "SELECT ref_id FROM inventory_movement WHERE movement_type='WASTAGE'", Long.class));
        org.junit.jupiter.api.Assertions.assertEquals(0, new BigDecimal("-3").compareTo(jdbc.queryForObject(
                "SELECT qty_change FROM inventory_movement WHERE movement_type='WASTAGE'", BigDecimal.class)));
        mockMvc.perform(get("/api/wastages/daily-summary").with(login("opener", TEST_PASS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rawMaterialWastages[?(@.reason=='整箱過期')].fromWarehouse").value(true))
                .andExpect(jsonPath("$.rawMaterialWastages[?(@.reason=='開封過期')].fromWarehouse").value(false));
    }
}
