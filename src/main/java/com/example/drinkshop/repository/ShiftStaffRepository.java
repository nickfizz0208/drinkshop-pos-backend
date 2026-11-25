package com.example.drinkshop.repository;

import com.example.drinkshop.entity.ShiftStaff;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 打卡紀錄；全部限定分店（052）。 */
public interface ShiftStaffRepository extends JpaRepository<ShiftStaff, Long> {
    Optional<ShiftStaff> findByIdAndStoreId(Long id, Long storeId);
    List<ShiftStaff> findByStoreIdAndBusinessDateOrderByClockInAtAsc(Long storeId, LocalDate businessDate);
    List<ShiftStaff> findByStoreIdAndBusinessDateAndClockOutAtIsNullAndClockOutSourceIsNull(Long storeId, LocalDate businessDate);
    List<ShiftStaff> findByStoreIdAndBusinessDateAndClockOutAtIsNullAndClockOutSourceIsNullOrderByClockInAtAsc(Long storeId, LocalDate businessDate);
    // 員工不會跨店，用員工找在班紀錄不必再帶分店
    Optional<ShiftStaff> findFirstByStaffIdAndBusinessDateGreaterThanEqualAndClockOutAtIsNullAndClockOutSourceIsNullOrderByClockInAtDesc(Long staffId, LocalDate since);
    List<ShiftStaff> findByStoreIdAndStaffIdAndBusinessDateBetweenOrderByBusinessDateDescClockInAtDescIdDesc(Long storeId, Long staffId, LocalDate from, LocalDate to);
    List<ShiftStaff> findByStoreIdAndBusinessDateBetweenOrderByBusinessDateDescClockInAtDescIdDesc(Long storeId, LocalDate from, LocalDate to);
    boolean existsByStoreIdAndBusinessDateAndStaffIdAndClockOutAtIsNullAndClockOutSourceIsNull(Long storeId, LocalDate businessDate, Long staffId);
}

