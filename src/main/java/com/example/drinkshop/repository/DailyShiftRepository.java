package com.example.drinkshop.repository;

import com.example.drinkshop.entity.DailyShift;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 每日班次／日結；同一間店一天一筆（052）。 */
@Repository
public interface DailyShiftRepository extends JpaRepository<DailyShift, Long> {
    Optional<DailyShift> findByStoreIdAndBusinessDate(Long storeId, LocalDate businessDate);
    boolean existsByStoreIdAndBusinessDate(Long storeId, LocalDate businessDate);
    // 逾期未關班：所有分店一起找，每筆自己帶分店
    List<DailyShift> findByBusinessDateBeforeAndStatus(LocalDate businessDate, String status);
    List<DailyShift> findByStoreIdAndBusinessDateBetween(Long storeId, LocalDate startDate, LocalDate endDate);
}

