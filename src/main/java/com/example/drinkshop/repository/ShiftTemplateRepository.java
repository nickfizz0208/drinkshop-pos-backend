package com.example.drinkshop.repository;

import com.example.drinkshop.entity.ShiftTemplate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

/** 班別樣板：store_id 是 null 的是總部共用，其他是那間店自己的（052）。 */
public interface ShiftTemplateRepository extends JpaRepository<ShiftTemplate, Long> {
    @Query("SELECT t FROM ShiftTemplate t WHERE t.storeId IS NULL OR t.storeId = :storeId ORDER BY t.startTime, t.id")
    List<ShiftTemplate> findVisible(@Param("storeId") Long storeId);

    @Query("SELECT t FROM ShiftTemplate t WHERE t.active = TRUE AND (t.storeId IS NULL OR t.storeId = :storeId) ORDER BY t.startTime, t.id")
    List<ShiftTemplate> findActiveVisible(@Param("storeId") Long storeId);
}

