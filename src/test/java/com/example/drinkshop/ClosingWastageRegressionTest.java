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
        "pos.order.complete-on-checkout=false",
        "spring.datasource.url=jdbc:h2:mem:pos_new_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "pos.photo-directory=build/test-photos-new"
})
@AutoConfigureMockMvc
public class ClosingWastageRegressionTest {

    private static final String TEST_USER = "test_staff";
    private static final String TEST_PASS = "staff123";
    private static final String POS_USER = "test_pos";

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

    @Autowired com.example.drinkshop.service.OrderService orders;
    @Autowired com.example.drinkshop.service.DailyShiftService shifts;
    @Autowired com.example.drinkshop.service.WastageService wastes;
    @Autowired com.example.drinkshop.service.RuleService json;
    @Autowired com.example.drinkshop.service.InventoryService inventoryService;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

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
        jdbc.update("DELETE FROM order_item_topping");
        jdbc.update("DELETE FROM order_item");
        jdbc.update("DELETE FROM pos_order");
        jdbc.update("UPDATE daily_shift SET petty_cash=1000 WHERE business_date='2026-10-28'");

        // 新增具備合法密碼 hash 的測試員工
        jdbc.update("INSERT INTO staff_account(store_id,staff_id, username, password_hash, name, level, active) " +
                "VALUES (1,10, ?, ?, '測試店員', 'STAFF', TRUE)",
                TEST_USER, passwordEncoder.encode(TEST_PASS));
        // 門市 POS 共用帳號：開班／關班 API 只限這個帳號呼叫
        jdbc.update("INSERT INTO staff_account(store_id,staff_id, username, password_hash, name, level, active) " +
                "VALUES (1,20, ?, ?, '門市 POS', 'POS', TRUE)",
                POS_USER, passwordEncoder.encode(TEST_PASS));
    }


    @Test void systemClosingRequiresManagerCountAndPreservesSnapshot() throws Exception {
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,30,'cash_manager',?,'清點店長','MANAGER',TRUE)",passwordEncoder.encode(TEST_PASS));
        jdbc.update("INSERT INTO daily_shift(store_id,business_date,status,opened_by,opened_at,petty_cash,roles_json) VALUES (1,'2026-10-27','OPEN',10,'2026-10-27 09:00:00',1000,'[]')");
        org.junit.jupiter.api.Assertions.assertEquals(1, shifts.closeOverdueShifts(day));
        org.junit.jupiter.api.Assertions.assertEquals(0, shifts.closeOverdueShifts(day));
        var before = shifts.getShift(1L,day.minusDays(1));
        org.junit.jupiter.api.Assertions.assertNull(before.getCountedCash());
        org.junit.jupiter.api.Assertions.assertNull(before.getClosedBy());
        String path = "/api/daily-shifts/2026-10-27/reconcile";
        String body = "{\"countedCash\":980,\"diffReason\":\"找零短少\"}";
        for (var user : java.util.List.of(TEST_USER, POS_USER)) {
            mockMvc.perform(post(path).with(login(user,TEST_PASS)).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/daily-shifts/2026-10-27").with(login("cash_manager",TEST_PASS)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.countedCash").doesNotExist());
        mockMvc.perform(post(path).with(login("cash_manager",TEST_PASS)).contentType(MediaType.APPLICATION_JSON).content("{\"countedCash\":980}"))
            .andExpect(status().isBadRequest());
        for (int i=0; i<2; i++)
            mockMvc.perform(post(path).with(login("cash_manager",TEST_PASS)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.countedCash").value(980))
                .andExpect(jsonPath("$.closedBy").value(30)).andExpect(jsonPath("$.expectedCash").value(1000))
                .andExpect(jsonPath("$.closedAt").value("2026-10-27T23:59:59"));
        mockMvc.perform(post(path).with(login("cash_manager",TEST_PASS)).contentType(MediaType.APPLICATION_JSON)
            .content("{\"countedCash\":970,\"diffReason\":\"再改一次\"}")).andExpect(status().isConflict());
        mockMvc.perform(get("/api/orders").with(login("cash_manager",TEST_PASS))).andExpect(status().isForbidden());
        org.junit.jupiter.api.Assertions.assertEquals("OPEN",shifts.getShift(1L,day).getStatus());
    }

    @Test void managerSeesMonthlyCashHistoryWithNames() throws Exception {
        // 對帳紀錄：店長選月份看每一天（新的在前），附開關班員工名字；系統關班還沒補記的標 needsCount
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (1,30,'cash_manager',?,'清點店長','MANAGER',TRUE)",passwordEncoder.encode(TEST_PASS));
        jdbc.update("INSERT INTO daily_shift(store_id,business_date,status,opened_by,opened_at,petty_cash,roles_json,revenue_by_payment,cups,expected_cash,counted_cash,diff_reason,closed_by,closed_at)"
            + " VALUES (1,'2026-10-26','CLOSED',10,'2026-10-26 09:00:00',1000,'[]','{}',0,1000,990,'找零短少',10,'2026-10-26 22:00:00')");
        jdbc.update("INSERT INTO daily_shift(store_id,business_date,status,opened_by,opened_at,petty_cash,roles_json,revenue_by_payment,cups,expected_cash,diff_reason,closed_at)"
            + " VALUES (1,'2026-10-27','CLOSED',10,'2026-10-27 09:00:00',1000,'[]','{}',0,1000,'系統逾午夜自動收班','2026-10-27 23:59:59')");
        String name = jdbc.queryForObject("SELECT name FROM staff_account WHERE staff_id=10", String.class);
        mockMvc.perform(get("/api/daily-shifts/history").param("month","2026-10").with(login("cash_manager",TEST_PASS)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].businessDate").value("2026-10-28"))
            .andExpect(jsonPath("$[0].status").value("OPEN"))
            .andExpect(jsonPath("$[0].revenue").doesNotExist())
            .andExpect(jsonPath("$[1].businessDate").value("2026-10-27"))
            .andExpect(jsonPath("$[1].systemClose").value(true))
            .andExpect(jsonPath("$[1].needsCount").value(true))
            .andExpect(jsonPath("$[1].difference").doesNotExist())
            .andExpect(jsonPath("$[2].businessDate").value("2026-10-26"))
            .andExpect(jsonPath("$[2].needsCount").value(false))
            .andExpect(jsonPath("$[2].difference").value(-10))
            .andExpect(jsonPath("$[2].openedByName").value(name))
            .andExpect(jsonPath("$[2].closedByName").value(name))
            .andExpect(jsonPath("$[2].closedAt").value("2026-10-26 22:00"));
        mockMvc.perform(get("/api/daily-shifts/history").param("month","2026-09").with(login("cash_manager",TEST_PASS)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(get("/api/daily-shifts/history").param("month","2026/10").with(login("cash_manager",TEST_PASS)))
            .andExpect(status().isBadRequest());
        for (var user : java.util.List.of(TEST_USER, POS_USER))
            mockMvc.perform(get("/api/daily-shifts/history").with(login(user,TEST_PASS))).andExpect(status().isForbidden());
    }

    @Test void simultaneousCashCountsOnlyAcceptOneManager() throws Exception {
        jdbc.update("UPDATE daily_shift SET status='CLOSED',closed_at='2026-10-28 23:59:59',cups=0,revenue_by_payment='{}',expected_cash=1000,diff_reason='系統逾午夜自動收班' WHERE business_date=?",day);
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> first = () -> {
                start.await();
                try { shifts.reconcileCash(1L,day,1L,new BigDecimal("980"),"短少"); return true; }
                catch (com.example.drinkshop.exception.ApiException conflict) { return false; }
            };
            java.util.concurrent.Callable<Boolean> second = () -> {
                start.await();
                try { shifts.reconcileCash(1L,day,2L,new BigDecimal("990"),"短少"); return true; }
                catch (com.example.drinkshop.exception.ApiException conflict) { return false; }
            };
            var a = pool.submit(first); var b = pool.submit(second); start.countDown();
            org.junit.jupiter.api.Assertions.assertNotEquals(a.get(10,java.util.concurrent.TimeUnit.SECONDS),b.get(10,java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    @Test void managerCanOnlyReconcileOwnStore() throws Exception {
        // 分店（052）：別間店的店長看不到、也改不到這間店的系統關班
        jdbc.update("INSERT INTO store(store_id,code,name) VALUES (2,'TS','測試店')");
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (2,31,'other_manager',?,'別店店長','MANAGER',TRUE)",passwordEncoder.encode(TEST_PASS));
        jdbc.update("UPDATE daily_shift SET status='CLOSED',closed_at='2026-10-28 23:59:59',cups=0,revenue_by_payment='{}',expected_cash=1000,diff_reason='系統逾午夜自動收班' WHERE store_id=1 AND business_date=?",day);
        mockMvc.perform(post("/api/daily-shifts/"+day+"/reconcile").with(login("other_manager",TEST_PASS)).contentType(MediaType.APPLICATION_JSON)
            .content("{\"countedCash\":1000}")).andExpect(status().isNotFound());
        org.junit.jupiter.api.Assertions.assertNull(jdbc.queryForObject("SELECT counted_cash FROM daily_shift WHERE store_id=1 AND business_date=?",BigDecimal.class,day));
    }

    @Test void legacySystemClosingCanBeConfirmedWithoutAutomaticBackfill() {
        jdbc.update("UPDATE daily_shift SET status='CLOSED',closed_at='2026-10-28 23:59:59',cups=0,revenue_by_payment='{}',expected_cash=1000,counted_cash=1000,closed_by=10,diff_reason='系統逾午夜自動收班' WHERE business_date=?",day);
        var confirmed=shifts.reconcileCash(1L,day,10L,new BigDecimal("1000"),null);
        org.junit.jupiter.api.Assertions.assertTrue(confirmed.getDiffReason().contains("清點確認"));
        org.junit.jupiter.api.Assertions.assertEquals(0,confirmed.getCountedCash().compareTo(new BigDecimal("1000")));
    }

    private final LocalDate day=LocalDate.of(2026,10,28);
    private com.fasterxml.jackson.databind.JsonNode create(com.example.drinkshop.dto.OrderRequests.Payment payment, boolean unpaid) throws Exception {
        var item=new com.example.drinkshop.dto.OrderRequests.Item(1L, com.example.drinkshop.dto.OrderRequests.Size.M,
            com.example.drinkshop.dto.OrderRequests.TempIce.LESS,com.example.drinkshop.dto.OrderRequests.Sugar.S5,
            1,java.util.List.of(),null);
        var request=new com.example.drinkshop.dto.OrderRequests.Create(java.util.UUID.randomUUID(),
            com.example.drinkshop.dto.OrderRequests.Source.TAKE_OUT,payment,null,
            payment==com.example.drinkshop.dto.OrderRequests.Payment.CASH?new BigDecimal("100"):null,
            null,null,null,null,java.util.List.of(item),unpaid);
        return mapper.valueToTree(orders.create(request,TEST_USER));
    }
    private long itemId(com.fasterxml.jackson.databind.JsonNode order) { return order.get("items").get(0).get("item_id").asLong(); }
    private org.springframework.test.web.servlet.ResultActions waste(long id, String body) throws Exception {
        return mockMvc.perform(post("/api/wastages/order-item/"+id).with(login(POS_USER,TEST_PASS))
            .contentType(MediaType.APPLICATION_JSON).content(body));
    }
    private void raw(String body) throws Exception {
        mockMvc.perform(post("/api/wastages/raw-material").with(login(TEST_USER,TEST_PASS))
            .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
    }
    @Test void cashExcludesNonCashUnpaidAndAccountsForActualPartialRefund() throws Exception {
        var cash=create(com.example.drinkshop.dto.OrderRequests.Payment.CASH,false);
        create(com.example.drinkshop.dto.OrderRequests.Payment.LINE_PAY,false);
        create(null,true);
        orders.cancel(cash.get("order_id").asLong(),itemId(cash),
            new com.example.drinkshop.dto.OrderRequests.Cancel("測試退款",null,null,new BigDecimal("10")),TEST_USER);
        var summary=shifts.closeShift(1L,day,10L,new BigDecimal("1015"),null);
        org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("1015").compareTo(summary.expectedCash()));
        org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("50").compareTo(summary.totalRevenue()));
        var receipts=json.parse(jdbc.queryForObject("SELECT revenue_by_payment FROM daily_shift WHERE business_date=?",String.class,day));
        org.junit.jupiter.api.Assertions.assertEquals(15,receipts.path("CASH").asInt());
        org.junit.jupiter.api.Assertions.assertEquals(25,receipts.path("LINE_PAY").asInt());
    }
    @Test void rawWastageKeepsReasonCostSnapshotAndLeavesStockUntouched() throws Exception {
        jdbc.update("UPDATE inventory SET unit_cost=2 WHERE inventory_id=1");
        jdbc.update("UPDATE store_inventory SET reported_qty=99,reported_by=1,reported_at=CURRENT_TIMESTAMP WHERE store_id=1 AND inventory_id=1");
        BigDecimal before=jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class);
        raw("{\"inventoryId\":1,\"wastageQty\":3,\"reason\":\"測試打翻\"}");
        // 原料報廢只留紀錄，不扣帳面（帳面以盤點為準）
        org.junit.jupiter.api.Assertions.assertEquals(0,before.compareTo(jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class)));
        org.junit.jupiter.api.Assertions.assertEquals(99,jdbc.queryForObject("SELECT reported_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class).intValue());
        jdbc.update("UPDATE inventory SET unit_cost=9 WHERE inventory_id=1");
        var summary=wastes.getDailyWastageSummary(1L,day);
        org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("6").compareTo(summary.totalWastageCost()));
        org.junit.jupiter.api.Assertions.assertEquals("測試打翻",summary.rawMaterialWastages().get(0).reason());
        org.junit.jupiter.api.Assertions.assertEquals(10L,summary.rawMaterialWastages().get(0).reportedBy());
        org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("1000").compareTo(shifts.closeShift(1L,day,10L,new BigDecimal("1000"),null).expectedCash()));
    }
    @Test void madeItemWasteUpdatesParentWithoutSecondDeductionOrAutomaticRefund() throws Exception {
        var order=create(com.example.drinkshop.dto.OrderRequests.Payment.CASH,false); long id=itemId(order);
        orders.changeStatus(order.get("order_id").asLong(),id,com.example.drinkshop.dto.OrderRequests.ItemStatus.MAKING,TEST_USER);
        mockMvc.perform(post("/api/wastages/order-item/{itemId}", id).with(login(TEST_USER, TEST_PASS))
            .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"做錯\"}"))
            .andExpect(status().isForbidden());
        BigDecimal before=jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class);
        waste(id,"{\"reason\":\"做錯\"}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WASTED"));
        waste(id,"{\"reason\":\"重試\"}").andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(0,jdbc.queryForObject("SELECT total FROM pos_order WHERE order_id=?",BigDecimal.class,order.get("order_id").asLong()).signum());
        org.junit.jupiter.api.Assertions.assertEquals("CANCELLED",jdbc.queryForObject("SELECT status FROM pos_order WHERE order_id=?",String.class,order.get("order_id").asLong()));
        org.junit.jupiter.api.Assertions.assertEquals(0,jdbc.queryForObject("SELECT refunded_amount FROM pos_order WHERE order_id=?",BigDecimal.class,order.get("order_id").asLong()).signum());
        org.junit.jupiter.api.Assertions.assertEquals(0,before.compareTo(jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class)));
    }
    @Test void explicitRefundIsAppliedOnceAndClosedShiftRejectsFurtherWaste() throws Exception {
        var order=create(com.example.drinkshop.dto.OrderRequests.Payment.CASH,false); long id=itemId(order);
        orders.changeStatus(order.get("order_id").asLong(),id,com.example.drinkshop.dto.OrderRequests.ItemStatus.MAKING,TEST_USER);
        waste(id,"{\"reason\":\"退款報廢\",\"refundAmount\":10}").andExpect(status().isOk());
        waste(id,"{\"reason\":\"重試\",\"refundAmount\":10}").andExpect(status().isOk());
        var close=shifts.closeShift(1L,day,10L,new BigDecimal("1015"),null);
        org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("1015").compareTo(close.expectedCash()));
        waste(id,"{\"reason\":\"關班後不可改\"}").andExpect(status().isConflict());
    }
    @Test void pendingAndPickedUpItemsCannotBypassOriginalCancellationRules() throws Exception {
        var order=create(com.example.drinkshop.dto.OrderRequests.Payment.LINE_PAY,false); long id=itemId(order);
        waste(id,"{\"reason\":\"未做\"}").andExpect(status().isConflict());
        for(var status:java.util.List.of(com.example.drinkshop.dto.OrderRequests.ItemStatus.MAKING,
            com.example.drinkshop.dto.OrderRequests.ItemStatus.DONE,com.example.drinkshop.dto.OrderRequests.ItemStatus.PICKED_UP))
            orders.changeStatus(order.get("order_id").asLong(),id,status,TEST_USER);
        waste(id,"{\"reason\":\"已取餐\"}").andExpect(status().isConflict());
    }
    @Test void drinkWastageCountsCupsButNotCost() throws Exception {
        // 飲品不計原料成本（021）：報廢只算杯數，不會把損耗金額變成「未建檔」，也不拿售價代替
        var order=create(com.example.drinkshop.dto.OrderRequests.Payment.LINE_PAY,false); long id=itemId(order);
        orders.changeStatus(order.get("order_id").asLong(),id,com.example.drinkshop.dto.OrderRequests.ItemStatus.MAKING,TEST_USER);
        waste(id,"{\"reason\":\"做錯\"}").andExpect(status().isOk());
        var summary=wastes.getDailyWastageSummary(1L,day);
        org.junit.jupiter.api.Assertions.assertTrue(summary.totalWastedCount() >= 1);
        org.junit.jupiter.api.Assertions.assertTrue(summary.costComplete());
        org.junit.jupiter.api.Assertions.assertEquals(0,BigDecimal.ZERO.compareTo(summary.totalWastageCost()));
    }
    @Test void actorCannotBeOverriddenInStockReportOpeningOrClosing() throws Exception {
        // 盤點：經手人一律是登入帳號；前端多帶 staffId 直接 400
        mockMvc.perform(post("/api/inventories/1/report").with(login(TEST_USER,TEST_PASS))
            .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":50,\"staffId\":1}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/inventories/1/report").with(login(TEST_USER,TEST_PASS))
            .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":50}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.reportedBy").value(10));
        // 開班／關班：由 POS 帳號操作，人員必須是畫面選的在職員工，不能是 POS 帳號自己
        mockMvc.perform(post("/api/daily-shifts/open").with(login(POS_USER,TEST_PASS))
            .contentType(MediaType.APPLICATION_JSON).content("{\"businessDate\":\"2027-05-20\",\"pettyCash\":0,\"staffId\":20}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/daily-shifts/open").with(login(POS_USER,TEST_PASS))
            .contentType(MediaType.APPLICATION_JSON).content("{\"businessDate\":\"2027-05-20\",\"pettyCash\":0,\"staffId\":10}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.openedBy").value(10));
        jdbc.update("INSERT INTO shift_staff(store_id,business_date, staff_id, clock_in_at) VALUES (1,'2027-05-20', 10, ?)",
            LocalDateTime.now(clock).minusHours(1));
        mockMvc.perform(post("/api/daily-shifts/close").with(login(POS_USER,TEST_PASS))
            .contentType(MediaType.APPLICATION_JSON).content("{\"businessDate\":\"2027-05-20\",\"countedCash\":0,\"staffId\":10}"))
            .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(10L,jdbc.queryForObject("SELECT closed_by FROM daily_shift WHERE business_date='2027-05-20'",Long.class));
    }
    @Test void missingAuditTableRollsBackStockDeduction() {
        BigDecimal before=jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class);
        jdbc.execute("DROP TABLE raw_material_wastage");
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataAccessException.class,
            () -> wastes.recordRawMaterialWastage(1L,1L,BigDecimal.ONE,"測試",10L));
        org.junit.jupiter.api.Assertions.assertEquals(0,before.compareTo(jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class)));
    }
    @Test void cashDifferenceNeedsReasonAndFailedClosingDoesNotCloseShift() throws Exception {
        jdbc.update("INSERT INTO shift_staff(store_id,business_date, staff_id, clock_in_at) VALUES (1,'2026-10-28', 10, ?)",
            LocalDateTime.now(clock).minusHours(1));
        mockMvc.perform(post("/api/daily-shifts/close").with(login(POS_USER,TEST_PASS))
            .contentType(MediaType.APPLICATION_JSON).content("{\"businessDate\":\"2026-10-28\",\"countedCash\":999,\"staffId\":10}"))
            .andExpect(status().isBadRequest());
        org.junit.jupiter.api.Assertions.assertEquals("OPEN",shifts.getShift(1L,day).getStatus());
    }
    @Test void rawWasteAfterClosingIsRejectedAndDoesNotDeduct() throws Exception {
        shifts.closeShift(1L,day,10L,new BigDecimal("1000"),null);
        BigDecimal before=jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class);
        mockMvc.perform(post("/api/wastages/raw-material").with(login(TEST_USER,TEST_PASS))
            .contentType(MediaType.APPLICATION_JSON).content("{\"inventoryId\":1,\"wastageQty\":1,\"reason\":\"測試\"}"))
            .andExpect(status().isConflict());
        org.junit.jupiter.api.Assertions.assertEquals(0,before.compareTo(jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class)));
    }

    @Test void closingWaitsForCheckoutUsingTheSameShiftLock() throws Exception {
        var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var entered=new java.util.concurrent.CountDownLatch(1);
            var tx=new org.springframework.transaction.support.TransactionTemplate(transactions);
            tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            var closing=tx.execute(status -> {
                jdbc.queryForMap("SELECT * FROM daily_shift WHERE business_date=? FOR UPDATE",day);
                var future=executor.submit(() -> {
                    entered.countDown();
                    return shifts.closeShift(1L,day,10L,new BigDecimal("1025"),null);
                });
                try {
                    org.junit.jupiter.api.Assertions.assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
                    org.junit.jupiter.api.Assertions.assertFalse(future.isDone());
                    create(com.example.drinkshop.dto.OrderRequests.Payment.CASH,false);
                } catch (Exception ex) { throw new RuntimeException(ex); }
                return future;
            });
            org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("1025").compareTo(closing.get(10,java.util.concurrent.TimeUnit.SECONDS).expectedCash()));
        } finally { executor.shutdownNow(); }
    }

    @Test void featureDisabledDoesNotDeductOrWriteAnEvent() {
        var inventory=org.mockito.Mockito.mock(com.example.drinkshop.service.InventoryService.class);
        var service=new com.example.drinkshop.service.WastageService(inventory,null,null,null,null,
            java.time.Clock.systemUTC(),false);
        var error=org.junit.jupiter.api.Assertions.assertThrows(com.example.drinkshop.exception.ApiException.class,
            () -> service.recordRawMaterialWastage(1L,1L,BigDecimal.ONE,"測試",10L));
        org.junit.jupiter.api.Assertions.assertEquals(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,error.status);
        org.mockito.Mockito.verifyNoInteractions(inventory);
    }

    @Test void creditCardAndFullCashRefundDoNotLeaveExtraCash() throws Exception {
        var cash=create(com.example.drinkshop.dto.OrderRequests.Payment.CASH,false);
        create(com.example.drinkshop.dto.OrderRequests.Payment.CREDIT_CARD,false);
        orders.cancel(cash.get("order_id").asLong(),itemId(cash),
            new com.example.drinkshop.dto.OrderRequests.Cancel("全額退款",null,null,new BigDecimal("25")),TEST_USER);
        var result=shifts.closeShift(1L,day,10L,new BigDecimal("1000"),null);
        org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("1000").compareTo(result.expectedCash()));
        org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("25").compareTo(result.totalRevenue()));
    }

    @Test void businessDateIsUsedEvenWhenItemTimestampFallsOnAnotherDay() throws Exception {
        var order=create(com.example.drinkshop.dto.OrderRequests.Payment.LINE_PAY,false); long id=itemId(order);
        jdbc.update("UPDATE order_item SET created_at='2020-01-01 12:00:00' WHERE item_id=?",id);
        org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("25").compareTo(shifts.closeShift(1L,day,10L,new BigDecimal("1000"),null).totalRevenue()));
        org.junit.jupiter.api.Assertions.assertEquals(1,shifts.getShift(1L,day).getCups());
    }

    @Test void excessiveRefundRollsBackStatusAndMoney() throws Exception {
        var order=create(com.example.drinkshop.dto.OrderRequests.Payment.CASH,false); long id=itemId(order);
        orders.changeStatus(order.get("order_id").asLong(),id,com.example.drinkshop.dto.OrderRequests.ItemStatus.MAKING,TEST_USER);
        waste(id,"{\"reason\":\"超額退款\",\"refundAmount\":26}").andExpect(status().isBadRequest());
        org.junit.jupiter.api.Assertions.assertEquals("MAKING",jdbc.queryForObject("SELECT status FROM order_item WHERE item_id=?",String.class,id));
        org.junit.jupiter.api.Assertions.assertEquals(0,jdbc.queryForObject("SELECT refunded_amount FROM pos_order WHERE order_id=?",BigDecimal.class,order.get("order_id").asLong()).signum());
    }

    @org.junit.jupiter.api.RepeatedTest(3)
    void rawWastageIsRecordedEvenWhenBookStockIsLower() throws Exception {
        // 帳面只有 3，同時登記兩筆各 2：兩筆都要記錄，帳面不變
        jdbc.update("UPDATE inventory SET unit_cost=2 WHERE inventory_id=1");
        jdbc.update("UPDATE store_inventory SET book_qty=3 WHERE store_id=1 AND inventory_id=1");
        wastes.recordRawMaterialWastage(1L,1L,new BigDecimal("2"),"同時報廢測試",10L);
        wastes.recordRawMaterialWastage(1L,1L,new BigDecimal("2"),"同時報廢測試",10L);
        org.junit.jupiter.api.Assertions.assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM raw_material_wastage",Integer.class));
        org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("8").compareTo(wastes.getDailyWastageSummary(1L,day).totalWastageCost()));
        org.junit.jupiter.api.Assertions.assertEquals(0,new BigDecimal("3").compareTo(jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class)));
    }

    @org.junit.jupiter.api.RepeatedTest(3)
    void concurrentInventoryDeductionsDoNotOverwriteEachOther() throws Exception {
        jdbc.update("UPDATE store_inventory SET book_qty=3 WHERE store_id=1 AND inventory_id=1");
        runTwoDeductions(() -> inventoryService.deductStock(1L,1L,new BigDecimal("2"),10L));
    }

    private void runTwoDeductions(java.lang.Runnable operation) throws Exception {
        var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
        var ready=new java.util.concurrent.CountDownLatch(2);
        var start=new java.util.concurrent.CountDownLatch(1);
        try {
            var jobs=new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for(int i=0;i<2;i++) jobs.add(executor.submit(() -> {
                ready.countDown(); start.await();
                try { operation.run(); return true; }
                catch(com.example.drinkshop.exception.ApiException ex) {
                    org.junit.jupiter.api.Assertions.assertEquals(org.springframework.http.HttpStatus.CONFLICT,ex.status);
                    return false;
                }
            }));
            org.junit.jupiter.api.Assertions.assertTrue(ready.await(5,java.util.concurrent.TimeUnit.SECONDS)); start.countDown();
            int success=0; for(var job:jobs) if(job.get(10,java.util.concurrent.TimeUnit.SECONDS)) success++;
            org.junit.jupiter.api.Assertions.assertEquals(1,success);
            org.junit.jupiter.api.Assertions.assertEquals(0,BigDecimal.ONE.compareTo(jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class)));
        } finally { start.countDown(); executor.shutdownNow(); }
    }
}
