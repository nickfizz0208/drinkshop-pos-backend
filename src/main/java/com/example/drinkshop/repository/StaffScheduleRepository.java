package com.example.drinkshop.repository;

import com.example.drinkshop.entity.StaffSchedule;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 排班草稿；全部限定分店（052）。 */
public interface StaffScheduleRepository extends JpaRepository<StaffSchedule, Long> {
    Optional<StaffSchedule> findByIdAndStoreId(Long id, Long storeId);
    List<StaffSchedule> findByStoreIdAndWorkDateBetweenOrderByWorkDateAscStartTimeAscIdAsc(Long storeId, LocalDate from, LocalDate to);
    List<StaffSchedule> findByStoreIdAndWorkDateAndStaffId(Long storeId, LocalDate workDate, Long staffId);
    boolean existsByStoreIdAndWorkDateBetween(Long storeId, LocalDate from, LocalDate to);
}

