package com.example.drinkshop.repository;

import com.example.drinkshop.entity.ChecklistItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

/** 檢查表項目：store_id 是 null 的是總部共用，其他是那間店自己的（052）。 */
public interface ChecklistItemRepository extends JpaRepository<ChecklistItem, Long> {
    @Query("SELECT i FROM ChecklistItem i WHERE i.storeId IS NULL OR i.storeId = :storeId ORDER BY i.frequency, i.id")
    List<ChecklistItem> findVisible(@Param("storeId") Long storeId);

    @Query("SELECT i FROM ChecklistItem i WHERE i.active = TRUE AND (i.storeId IS NULL OR i.storeId = :storeId) ORDER BY i.frequency, i.id")
    List<ChecklistItem> findActiveVisible(@Param("storeId") Long storeId);
}

