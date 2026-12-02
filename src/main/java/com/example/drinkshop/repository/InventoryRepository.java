package com.example.drinkshop.repository;

import com.example.drinkshop.entity.Inventory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 原料庫存資料存取層
 */
@Repository
public interface InventoryRepository extends JpaRepository<Inventory, Long> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Inventory i WHERE i.inventoryId = :id")
    Optional<Inventory> findLocked(@org.springframework.data.repository.query.Param("id") Long id);


    // 依名稱關鍵字模糊查詢原料
    List<Inventory> findByNameContaining(String name);

    // 依完整名稱精確查詢原料
    Optional<Inventory> findByName(String name);

    /** 總部使用中的原料（封存的不列；門市端只看得到這些）。 */
    @Query(value = "SELECT * FROM inventory WHERE on_sale = TRUE ORDER BY inventory_id", nativeQuery = true)
    List<Inventory> findActive();


}
