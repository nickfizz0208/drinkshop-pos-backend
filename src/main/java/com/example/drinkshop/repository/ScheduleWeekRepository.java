package com.example.drinkshop.repository;

import com.example.drinkshop.entity.ScheduleWeek;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;

/** 已發布的排班週；同一間店一週一筆（052）。 */
public interface ScheduleWeekRepository extends JpaRepository<ScheduleWeek, Long> {
    java.util.Optional<ScheduleWeek> findByStoreIdAndWeekStart(Long storeId, LocalDate weekStart);
}

