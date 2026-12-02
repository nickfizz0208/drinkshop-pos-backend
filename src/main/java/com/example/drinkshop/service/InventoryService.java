package com.example.drinkshop.service;

import com.example.drinkshop.entity.Inventory;
import com.example.drinkshop.entity.Topping;
import com.example.drinkshop.exception.InsufficientStockException;
import com.example.drinkshop.exception.ResourceNotFoundException;
import com.example.drinkshop.exception.ToppingUnavailableException;
import com.example.drinkshop.repository.InventoryRepository;
import com.example.drinkshop.repository.SaleStatusRepository;
import com.example.drinkshop.repository.StoreStockRepository;
import com.example.drinkshop.repository.ToppingRepository;
import org.springframework.stereotype.Service;
import java.time.Clock;
import com.example.drinkshop.exception.ApiException;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 物料與配料管理服務（整合原料庫存即時異動與加料在售扣料邏輯）
 */
@Service
@Transactional
public class InventoryService {

    private final InventoryRepository inventoryRepository;
    private final ToppingRepository toppingRepository;
    private final Clock clock;
    private final StoreStockRepository stock;
    private final SaleStatusRepository sale;
    private final InventoryLedger ledger;

    public InventoryService(InventoryRepository inventoryRepository, ToppingRepository toppingRepository, Clock clock,
                            StoreStockRepository stock, SaleStatusRepository sale, InventoryLedger ledger) {
        this.inventoryRepository = inventoryRepository;
        this.toppingRepository = toppingRepository; this.clock = clock; this.stock = stock; this.sale = sale; this.ledger = ledger;
    }

    // ==========================================
    // 原料庫存管理 (Raw Material Inventory)
    // ==========================================

    /**
     * 依原料編號查詢庫存明細（庫存是這間店的，052）
     */
    @Transactional(readOnly = true)
    public Inventory getInventoryById(long storeId, Long inventoryId) {
        return stock.fill(storeId, inventoryRepository.findById(inventoryId)
                .orElseThrow(() -> new ResourceNotFoundException("查無指定的原料庫存資料，ID: " + inventoryId)));
    }

    /**
     * 查詢所有原料庫存清單（門市用：封存的原料不列，只有總部的主檔頁看得到）
     */
    @Transactional(readOnly = true)
    public List<Inventory> getAllInventories(long storeId) {
        return stock.fill(storeId, inventoryRepository.findActive());
    }

    /**
     * 查詢當前庫存低於安全水位的原料清單（低庫存警示）
     */
    @Transactional(readOnly = true)
    public List<Inventory> getLowStockInventories(long storeId) {
        return getAllInventories(storeId).stream().filter(i -> i.getBookQty().compareTo(i.getSafetyStock()) < 0).toList();
    }

    /**
     * 手動校正/更新原料帳面庫存數量 (bookQty)
     */
    public Inventory updateStock(long storeId, Long inventoryId, BigDecimal quantity, long staffId) {
        if (quantity == null || quantity.compareTo(BigDecimal.ZERO) < 0) {
            throw ApiException.bad("庫存數量不能為空或小於 0");
        }
        ledger.set(storeId, inventoryId, quantity, InventoryLedger.Type.MANUAL_SET, null, staffId, "手動校正");
        return getInventoryById(storeId, inventoryId);
    }

    /**
     * 原料庫存扣減（下單、製作出庫或報廢損耗使用）
     */
    public Inventory deductStock(long storeId, Long inventoryId, BigDecimal amount, long staffId) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw ApiException.bad("扣減數量必須大於 0");
        }
        var current = stock.lock(storeId, inventoryId);
        Inventory inventory = getInventoryById(storeId, inventoryId);
        if (current.bookQty().compareTo(amount) < 0) {
            throw ApiException.conflict("原料 [" + inventory.getName() + "] 庫存不足！現有: "
                    + current.bookQty() + " " + inventory.getBaseUnit() + "，欲扣除: " + amount);
        }
        ledger.adjust(storeId, inventoryId, amount.negate(), InventoryLedger.Type.MANUAL_DEDUCT, null, staffId, "手動扣除");
        return getInventoryById(storeId, inventoryId);
    }

    /**
     * 原料每日定期盤點回報
     */
    public Inventory reportStock(long storeId, Long inventoryId, BigDecimal reportedQty, Long staffId) {
        if (reportedQty == null || reportedQty.compareTo(BigDecimal.ZERO) < 0) {
            throw ApiException.bad("回報數量不能為空或小於 0");
        }
        stock.lock(storeId, inventoryId);
        stock.setReported(storeId, inventoryId, reportedQty, staffId, LocalDateTime.now(clock));
        return getInventoryById(storeId, inventoryId);
    }

    // ==========================================
    // 加料配料管理 (Topping & Add-ons)
    // ==========================================

    /**
     * 依加料項目編號查詢
     */
    @Transactional(readOnly = true)
    public Topping getToppingById(Long toppingId) {
        return toppingRepository.findById(toppingId)
                .orElseThrow(() -> new ResourceNotFoundException("查無指定的加料項目，ID: " + toppingId));
    }

    /**
     * 查詢所有在售中（開放加料）的配料清單
     */
    @Transactional(readOnly = true)
    public List<Topping> getAvailableToppings(long storeId) {
        return toppingRepository.findByOnSale(true).stream().filter(t -> !sale.toppingSelfStopped(storeId, t.getToppingId())).toList();
    }

    /**
     * 更新加料項目的在售狀態（上架 / 停售）
     */
    public Topping updateToppingSaleStatus(long storeId, Long toppingId, Boolean onSale) {
        // 停售是各店的（052）：改這間店的 store_topping，主檔的 on_sale（總部上架）不動。回傳新物件，不改到 JPA 實體
        Topping topping = getToppingById(toppingId);
        boolean value = onSale != null && onSale;
        sale.setOnSale(SaleStatusRepository.Kind.TOPPING, storeId, toppingId, value, null);   // 這支舊 API 只有永久售完
        return new Topping(topping.getToppingId(), topping.getName(), topping.getPrice(), topping.getInventoryId(), topping.getPrepId(),
                value && Boolean.TRUE.equals(topping.getOnSale()));
    }
}
