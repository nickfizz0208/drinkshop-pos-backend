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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import javax.sql.DataSource;
import java.math.BigDecimal;
import static com.example.drinkshop.TestLogin.login;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// 進貨申請（065、076）：店長申請 → 總部核准（可改數量）／退回 → 分批出貨 → 店長逐批收貨；收貨照實收數加帳面（068）；各店分開。
@SpringBootTest(properties={
    "spring.config.import=", "pos.demo.enabled=false",
    "spring.datasource.url=jdbc:h2:mem:purchase;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class PurchaseApiTest {
    private static final String PASSWORD="Test-password-123";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PasswordEncoder passwords;
    @Autowired ObjectMapper json;

    @BeforeEach
    void setup() {
        jdbc.execute("DROP ALL OBJECTS");
        new ResourceDatabasePopulator(new ClassPathResource("schema-h2.sql"),new ClassPathResource("data-h2.sql")).execute(dataSource);
        jdbc.update("INSERT INTO store(store_id,code,name) VALUES (2,'TS','測試店')");
        add(1,80,"p_mgr","前鎮店長","MANAGER"); add(2,81,"p_mgr2","測試店長","MANAGER");
        add(1,82,"p_staff","店員","STAFF"); add(null,83,"p_hq","總部","HQ");
    }
    private void add(Integer store,int id,String username,String name,String level) {
        jdbc.update("INSERT INTO staff_account(store_id,staff_id,username,password_hash,name,level,active) VALUES (?,?,?,?,?,?,TRUE)",
            store,id,username,passwords.encode(PASSWORD),name,level);
    }
    private ResultActions send(String user, MockHttpServletRequestBuilder req, String body) throws Exception {
        return mvc.perform(req.with(login(user,PASSWORD)).contentType(MediaType.APPLICATION_JSON).content(body));
    }
    private ResultActions as(String user, MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.with(login(user,PASSWORD)));
    }
    private long create(String user, String body) throws Exception {
        var res=send(user,post("/api/purchase-requests"),body).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(res).get("requestId").asLong();
    }

    @Test
    void fullFlowWithApprovedQtyChangeAndReceiveDoesNotTouchBook() throws Exception {
        BigDecimal bookBefore=jdbc.queryForObject("SELECT COALESCE(MAX(book_qty),0) FROM store_inventory WHERE store_id=1 AND inventory_id=3",BigDecimal.class);
        BigDecimal milkBefore=jdbc.queryForObject("SELECT COALESCE(MAX(book_qty),0) FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class);
        long id=create("p_mgr","{\"note\":\"週末備貨\",\"lines\":[{\"inventoryId\":3,\"qty\":40},{\"inventoryId\":1,\"qty\":100}]}");
        as("p_mgr",get("/api/purchase-requests"))
            .andExpect(jsonPath("$[0].status").value("PENDING"))
            .andExpect(jsonPath("$[0].requestedByName").value("前鎮店長"))
            .andExpect(jsonPath("$[0].lines.length()").value(2));
        // 總部：待處理 1 張
        as("p_hq",get("/api/hq-purchase-requests/counts")).andExpect(jsonPath("$.pending").value(1));
        // 還沒核准不能出貨；店長不能收貨
        as("p_hq",post("/api/hq-purchase-requests/"+id+"/ship")).andExpect(status().isConflict());
        send("p_mgr",post("/api/purchase-requests/"+id+"/receive"),"{}").andExpect(status().isConflict());
        // 核准：紅茶包改成 20、紙杯照申請
        var lines=json.readTree(as("p_hq",get("/api/hq-purchase-requests").param("status","PENDING")).andReturn().getResponse().getContentAsString()).get(0).get("lines");
        long tea=lines.get(0).get("inventoryId").asLong()==3?lines.get(0).get("lineId").asLong():lines.get(1).get("lineId").asLong();
        send("p_hq",post("/api/hq-purchase-requests/"+id+"/approve"),"{\"note\":\"紅茶包缺貨\",\"lines\":[{\"lineId\":"+tea+",\"approvedQty\":20}]}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("APPROVED"))
            .andExpect(jsonPath("$.reviewNote").value("紅茶包缺貨"))
            .andExpect(jsonPath("$.lines[?(@.inventoryId==3)].approvedQty").value(20.0))
            .andExpect(jsonPath("$.lines[?(@.inventoryId==1)].approvedQty").value(100.0));
        // 已核准不能再核准、不能取消
        send("p_hq",post("/api/hq-purchase-requests/"+id+"/approve"),"{}").andExpect(status().isConflict());
        as("p_mgr",post("/api/purchase-requests/"+id+"/cancel")).andExpect(status().isConflict());
        as("p_hq",post("/api/hq-purchase-requests/"+id+"/ship")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SHIPPED"));
        // 收貨：紅茶包只收到 18，紙杯沒填＝照核准數
        send("p_mgr",post("/api/purchase-requests/"+id+"/receive"),"{\"note\":\"少兩包\",\"lines\":[{\"lineId\":"+tea+",\"receivedQty\":18}]}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("RECEIVED"))
            .andExpect(jsonPath("$.receiveNote").value("少兩包"))
            .andExpect(jsonPath("$.lines[?(@.inventoryId==3)].receivedQty").value(18.0))
            .andExpect(jsonPath("$.lines[?(@.inventoryId==1)].receivedQty").value(100.0));
        // 即時帳面：照實收數加
        assertEquals(0,bookBefore.add(new BigDecimal("18")).compareTo(jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=3",BigDecimal.class)));
        assertEquals(0,milkBefore.add(new BigDecimal("100")).compareTo(jdbc.queryForObject("SELECT book_qty FROM store_inventory WHERE store_id=1 AND inventory_id=1",BigDecimal.class)));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM inventory_movement WHERE movement_type='PURCHASE_RECEIVE' AND ref_id=?",Integer.class,id));
        as("p_hq",get("/api/hq-purchase-requests/counts")).andExpect(jsonPath("$.pending").value(0)).andExpect(jsonPath("$.shipped").value(0));
    }

    @Test
    void rejectCancelAndValidation() throws Exception {
        // 重複原料、封存原料、數量 0、沒有原料都不行
        send("p_mgr",post("/api/purchase-requests"),"{\"lines\":[{\"inventoryId\":3,\"qty\":1},{\"inventoryId\":3,\"qty\":2}]}").andExpect(status().isBadRequest());
        jdbc.update("UPDATE inventory SET on_sale=FALSE, show_in_sale=FALSE WHERE inventory_id=8");
        send("p_mgr",post("/api/purchase-requests"),"{\"lines\":[{\"inventoryId\":8,\"qty\":1}]}").andExpect(status().isBadRequest());
        send("p_mgr",post("/api/purchase-requests"),"{\"lines\":[{\"inventoryId\":3,\"qty\":0}]}").andExpect(status().isBadRequest());
        send("p_mgr",post("/api/purchase-requests"),"{\"lines\":[]}").andExpect(status().isBadRequest());
        as("p_mgr",get("/api/purchase-requests/items")).andExpect(jsonPath("$[*].inventoryId",not(hasItem(8))));
        // 退回要寫原因；全部核准 0 要改用退回
        long a=create("p_mgr","{\"lines\":[{\"inventoryId\":3,\"qty\":5}]}");
        send("p_hq",post("/api/hq-purchase-requests/"+a+"/reject"),"{\"reason\":\"\"}").andExpect(status().isBadRequest());
        long line=jdbc.queryForObject("SELECT line_id FROM purchase_request_line WHERE request_id=?",Long.class,a);
        send("p_hq",post("/api/hq-purchase-requests/"+a+"/approve"),"{\"lines\":[{\"lineId\":"+line+",\"approvedQty\":0}]}").andExpect(status().isBadRequest());
        send("p_hq",post("/api/hq-purchase-requests/"+a+"/reject"),"{\"reason\":\"本週已補過\"}")
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED")).andExpect(jsonPath("$.reviewNote").value("本週已補過"));
        // 店長取消待處理的
        long b=create("p_mgr","{\"lines\":[{\"inventoryId\":1,\"qty\":50}]}");
        as("p_mgr",post("/api/purchase-requests/"+b+"/cancel")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        as("p_hq",post("/api/hq-purchase-requests/"+b+"/approve").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isConflict());
        // 狀態篩選
        as("p_mgr",get("/api/purchase-requests").param("status","REJECTED")).andExpect(jsonPath("$.length()").value(1));
        as("p_mgr",get("/api/purchase-requests").param("status","WRONG")).andExpect(status().isBadRequest());
    }

    @Test
    void storesAreSeparatedAndRolesChecked() throws Exception {
        long a=create("p_mgr","{\"lines\":[{\"inventoryId\":3,\"qty\":5}]}");
        create("p_mgr2","{\"lines\":[{\"inventoryId\":4,\"qty\":6}]}");
        // 店長只看自己店的；不能取消別間店的
        as("p_mgr2",get("/api/purchase-requests")).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].storeCode").value("TS"));
        as("p_mgr2",post("/api/purchase-requests/"+a+"/cancel")).andExpect(status().isNotFound());
        // 總部看全部，可以篩選分店
        as("p_hq",get("/api/hq-purchase-requests")).andExpect(jsonPath("$.length()").value(2));
        as("p_hq",get("/api/hq-purchase-requests").param("storeId","2")).andExpect(jsonPath("$[*].storeCode",contains("TS")));
        // 店員、總部不能申請；店長不能核准
        send("p_staff",post("/api/purchase-requests"),"{\"lines\":[{\"inventoryId\":3,\"qty\":5}]}").andExpect(status().isForbidden());
        send("p_hq",post("/api/purchase-requests"),"{\"lines\":[{\"inventoryId\":3,\"qty\":5}]}").andExpect(status().isForbidden());
        send("p_mgr",post("/api/hq-purchase-requests/"+a+"/approve"),"{}").andExpect(status().isForbidden());
    }

    private long lineOf(long requestId, long inventoryId) {
        return jdbc.queryForObject("SELECT line_id FROM purchase_request_line WHERE request_id=? AND inventory_id=?",Long.class,requestId,inventoryId);
    }
    private long approveAll(long requestId) throws Exception {
        send("p_hq",post("/api/hq-purchase-requests/"+requestId+"/approve"),"{}").andExpect(status().isOk());
        return requestId;
    }
    private BigDecimal book(long store, long inventoryId) {
        return jdbc.queryForObject("SELECT COALESCE(MAX(book_qty),0) FROM store_inventory WHERE store_id=? AND inventory_id=?",BigDecimal.class,store,inventoryId);
    }

    @Test
    void partialShipmentsReceivedBatchByBatch() throws Exception {
        BigDecimal teaBefore=book(1,3), cupBefore=book(1,1);
        long id=approveAll(create("p_mgr","{\"lines\":[{\"inventoryId\":3,\"qty\":20},{\"inventoryId\":1,\"qty\":100}]}"));
        long tea=lineOf(id,3), cup=lineOf(id,1);
        // 超過剩下的量、全部 0 都不行
        send("p_hq",post("/api/hq-purchase-requests/"+id+"/ship"),"{\"lines\":[{\"lineId\":"+tea+",\"qty\":21}]}").andExpect(status().isBadRequest());
        send("p_hq",post("/api/hq-purchase-requests/"+id+"/ship"),"{\"lines\":[{\"lineId\":"+tea+",\"qty\":0}]}").andExpect(status().isBadRequest());
        // 第 1 批：紅茶包 8、紙杯 100
        send("p_hq",post("/api/hq-purchase-requests/"+id+"/ship"),"{\"note\":\"先出一部分\",\"lines\":[{\"lineId\":"+tea+",\"qty\":8},{\"lineId\":"+cup+",\"qty\":100}]}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PARTIAL"))
            .andExpect(jsonPath("$.shipments.length()").value(1))
            .andExpect(jsonPath("$.shipments[0].seq").value(1))
            .andExpect(jsonPath("$.shipments[0].note").value("先出一部分"))
            .andExpect(jsonPath("$.lines[?(@.inventoryId==3)].shippedQty").value(8.0))
            .andExpect(jsonPath("$.lines[?(@.inventoryId==3)].remainingQty").value(12.0))
            .andExpect(jsonPath("$.lines[?(@.inventoryId==1)].remainingQty").value(0));
        // 待出貨、待收貨都算這張
        as("p_hq",get("/api/hq-purchase-requests/counts")).andExpect(jsonPath("$.approved").value(1)).andExpect(jsonPath("$.shipped").value(1));
        as("p_hq",get("/api/hq-purchase-requests").param("status","TO_SHIP")).andExpect(jsonPath("$[*].requestId",contains((int) id)));
        as("p_mgr",get("/api/purchase-requests").param("status","TO_RECEIVE")).andExpect(jsonPath("$[*].requestId",contains((int) id)));
        // 第 2 批：剩下的全部（不給 lines）
        as("p_hq",post("/api/hq-purchase-requests/"+id+"/ship")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SHIPPED"))
            .andExpect(jsonPath("$.shipments.length()").value(2))
            .andExpect(jsonPath("$.shipments[1].lines.length()").value(1))
            .andExpect(jsonPath("$.shipments[1].lines[0].shippedQty").value(12.0));
        // 出完了不能再出、不能結案
        as("p_hq",post("/api/hq-purchase-requests/"+id+"/ship")).andExpect(status().isConflict());
        send("p_hq",post("/api/hq-purchase-requests/"+id+"/close"),"{\"reason\":\"x\"}").andExpect(status().isConflict());
        // 兩批待收貨時，舊版整張收貨不行
        send("p_mgr",post("/api/purchase-requests/"+id+"/receive"),"{}").andExpect(status().isConflict());
        var r=json.readTree(as("p_mgr",get("/api/purchase-requests").param("status","SHIPPED")).andReturn().getResponse().getContentAsString()).get(0);
        long s1=r.get("shipments").get(0).get("shipmentId").asLong(), s2=r.get("shipments").get(1).get("shipmentId").asLong();
        long s1tea=0; for (var l : r.get("shipments").get(0).get("lines")) if (l.get("inventoryId").asLong()==3) s1tea=l.get("shipmentLineId").asLong();
        // 別間店不能收
        send("p_mgr2",post("/api/purchase-requests/"+id+"/shipments/"+s1+"/receive"),"{}").andExpect(status().isNotFound());
        // 第 1 批：紅茶包實收 7（少 1），紙杯照出貨數
        send("p_mgr",post("/api/purchase-requests/"+id+"/shipments/"+s1+"/receive"),"{\"note\":\"少一包\",\"lines\":[{\"shipmentLineId\":"+s1tea+",\"receivedQty\":7}]}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SHIPPED"))
            .andExpect(jsonPath("$.shipments[0].status").value("RECEIVED"))
            .andExpect(jsonPath("$.shipments[0].receiveNote").value("少一包"))
            .andExpect(jsonPath("$.lines[?(@.inventoryId==3)].receivedQty").value(7.0));
        send("p_mgr",post("/api/purchase-requests/"+id+"/shipments/"+s1+"/receive"),"{}").andExpect(status().isConflict());
        assertEquals(0,teaBefore.add(new BigDecimal("7")).compareTo(book(1,3)));
        assertEquals(0,cupBefore.add(new BigDecimal("100")).compareTo(book(1,1)));
        // 第 2 批收完：整張完成
        send("p_mgr",post("/api/purchase-requests/"+id+"/shipments/"+s2+"/receive"),"{}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("RECEIVED"))
            .andExpect(jsonPath("$.receivedAt").exists())
            .andExpect(jsonPath("$.lines[?(@.inventoryId==3)].receivedQty").value(19.0));
        assertEquals(0,teaBefore.add(new BigDecimal("19")).compareTo(book(1,3)));
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM inventory_movement WHERE movement_type='PURCHASE_RECEIVE' AND ref_id=?",Integer.class,id));
        as("p_hq",get("/api/hq-purchase-requests/counts")).andExpect(jsonPath("$.approved").value(0)).andExpect(jsonPath("$.shipped").value(0));
    }

    @Test
    void closeRemainderAndBatchShipAcrossStores() throws Exception {
        // 結案：出過一批後，剩下的不出 → 等那一批收貨後整張完成
        long a=approveAll(create("p_mgr","{\"lines\":[{\"inventoryId\":3,\"qty\":20}]}"));
        send("p_hq",post("/api/hq-purchase-requests/"+a+"/ship"),"{\"lines\":[{\"lineId\":"+lineOf(a,3)+",\"qty\":5}]}").andExpect(status().isOk());
        send("p_hq",post("/api/hq-purchase-requests/"+a+"/close"),"{\"reason\":\"\"}").andExpect(status().isBadRequest());
        send("p_hq",post("/api/hq-purchase-requests/"+a+"/close"),"{\"reason\":\"紅茶包缺貨\"}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SHIPPED"))
            .andExpect(jsonPath("$.closeNote").value("紅茶包缺貨"))
            .andExpect(jsonPath("$.closedByName").value("總部"))
            .andExpect(jsonPath("$.lines[0].remainingQty").value(0));
        send("p_mgr",post("/api/purchase-requests/"+a+"/receive"),"{}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RECEIVED"));
        // 一批都沒出就結案＝CLOSED
        long b=approveAll(create("p_mgr","{\"lines\":[{\"inventoryId\":4,\"qty\":3}]}"));
        send("p_hq",post("/api/hq-purchase-requests/"+b+"/close"),"{\"reason\":\"停售\"}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));
        // 依品項一次出給兩間店：各開一張出貨單
        long c=approveAll(create("p_mgr","{\"lines\":[{\"inventoryId\":3,\"qty\":10},{\"inventoryId\":1,\"qty\":50}]}"));
        long d=approveAll(create("p_mgr2","{\"lines\":[{\"inventoryId\":3,\"qty\":6}]}"));
        send("p_hq",post("/api/hq-purchase-requests/ship-batch"),
                "{\"note\":\"紅茶包週二車\",\"lines\":[{\"requestId\":"+c+",\"lineId\":"+lineOf(c,3)+",\"qty\":10},{\"requestId\":"+d+",\"lineId\":"+lineOf(d,3)+",\"qty\":6}]}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[?(@.requestId=="+c+")].status").value("PARTIAL"))
            .andExpect(jsonPath("$[?(@.requestId=="+d+")].status").value("SHIPPED"));
        // 品項和申請單對不上、已經出完的都不行（整批不出）
        send("p_hq",post("/api/hq-purchase-requests/ship-batch"),"{\"lines\":[{\"requestId\":"+c+",\"lineId\":"+lineOf(d,3)+",\"qty\":1}]}").andExpect(status().isBadRequest());
        send("p_hq",post("/api/hq-purchase-requests/ship-batch"),
                "{\"lines\":[{\"requestId\":"+c+",\"lineId\":"+lineOf(c,1)+",\"qty\":50},{\"requestId\":"+d+",\"lineId\":"+lineOf(d,3)+",\"qty\":1}]}").andExpect(status().isConflict());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM purchase_shipment WHERE request_id=?",Integer.class,c));
        // 店長不能出貨
        send("p_mgr",post("/api/hq-purchase-requests/ship-batch"),"{\"lines\":[{\"requestId\":"+c+",\"lineId\":"+lineOf(c,1)+",\"qty\":1}]}").andExpect(status().isForbidden());
        // 庫存總覽的在途：前鎮店紅茶包＝c 已出未收 10（a 已收、b 結案不算）；紙杯＝c 還沒出的 50
        as("p_mgr",get("/api/warehouse/stock"))
            .andExpect(jsonPath("$[?(@.inventoryId==3)].inTransitQty").value(10.0))
            .andExpect(jsonPath("$[?(@.inventoryId==1)].inTransitQty").value(50.0))
            .andExpect(jsonPath("$[?(@.inventoryId==4)].inTransitQty").value(0));
    }

    @Test
    void itemHistoryByCategoryRegionAndStore() throws Exception {
        jdbc.update("UPDATE store SET city='臺北市' WHERE store_id=2");
        long a=approveAll(create("p_mgr","{\"lines\":[{\"inventoryId\":3,\"qty\":20},{\"inventoryId\":1,\"qty\":100}]}"));
        long b=approveAll(create("p_mgr2","{\"lines\":[{\"inventoryId\":3,\"qty\":6}]}"));
        send("p_hq",post("/api/hq-purchase-requests/"+a+"/ship"),"{\"lines\":[{\"lineId\":"+lineOf(a,3)+",\"qty\":8},{\"lineId\":"+lineOf(a,1)+",\"qty\":100}]}").andExpect(status().isOk());
        as("p_hq",post("/api/hq-purchase-requests/"+a+"/ship")).andExpect(status().isOk());
        as("p_hq",post("/api/hq-purchase-requests/"+b+"/ship")).andExpect(status().isOk());
        long s1=jdbc.queryForObject("SELECT MIN(shipment_id) FROM purchase_shipment WHERE request_id=?",Long.class,a);
        long s1tea=jdbc.queryForObject("SELECT shipment_line_id FROM purchase_shipment_line WHERE shipment_id=? AND inventory_id=3",Long.class,s1);
        send("p_mgr",post("/api/purchase-requests/"+a+"/shipments/"+s1+"/receive"),"{\"lines\":[{\"shipmentLineId\":"+s1tea+",\"receivedQty\":7}]}").andExpect(status().isOk());
        // 總部：全部分店
        as("p_hq",get("/api/hq-purchase-requests/history"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(3))
            .andExpect(jsonPath("$[?(@.inventoryId==3 && @.storeId==1)].shippedQty").value(20.0))
            .andExpect(jsonPath("$[?(@.inventoryId==3 && @.storeId==1)].shipmentCount").value(2))
            .andExpect(jsonPath("$[?(@.inventoryId==3 && @.storeId==1)].receivedQty").value(7.0))
            .andExpect(jsonPath("$[?(@.inventoryId==3 && @.storeId==1)].shortQty").value(1.0))
            .andExpect(jsonPath("$[?(@.inventoryId==3 && @.storeId==1)].storeRegion").value("南部"))
            .andExpect(jsonPath("$[?(@.inventoryId==3 && @.storeId==2)].receivedQty").value(0));
        // 分類、區域、分店篩選
        as("p_hq",get("/api/hq-purchase-requests/history").param("category","包材")).andExpect(jsonPath("$[*].inventoryId",contains(1)));
        as("p_hq",get("/api/hq-purchase-requests/history").param("region","北部")).andExpect(jsonPath("$[*].storeId",contains(2)));
        as("p_hq",get("/api/hq-purchase-requests/history").param("storeId","1")).andExpect(jsonPath("$.length()").value(2));
        as("p_hq",get("/api/hq-purchase-requests/history").param("region","火星")).andExpect(status().isBadRequest());
        as("p_hq",get("/api/hq-purchase-requests/history").param("from","2000-01-01").param("to","2000-01-31")).andExpect(jsonPath("$.length()").value(0));
        // 店長：只看自己店，可以篩選分類
        as("p_mgr2",get("/api/purchase-requests/history")).andExpect(jsonPath("$[*].storeId",everyItem(is(2))));
        as("p_mgr",get("/api/purchase-requests/history").param("category","茶葉")).andExpect(jsonPath("$[*].inventoryId",contains(3)));
        as("p_mgr",get("/api/hq-purchase-requests/history")).andExpect(status().isForbidden());
    }
}
