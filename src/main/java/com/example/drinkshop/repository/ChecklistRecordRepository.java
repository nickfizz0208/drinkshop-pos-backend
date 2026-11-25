package com.example.drinkshop.repository;

import com.example.drinkshop.entity.ChecklistRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

/** 檢查表打勾紀錄；限定分店（052），總部共用的項目各店分開打勾。 */
public interface ChecklistRecordRepository extends JpaRepository<ChecklistRecord, Long> {
    List<ChecklistRecord> findByStoreIdAndItemIdAndPeriodOrderByDoneAtAsc(Long storeId, Long itemId, String period);
}

