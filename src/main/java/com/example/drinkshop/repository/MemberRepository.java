package com.example.drinkshop.repository;

import com.example.drinkshop.entity.Member;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

/** 會員資料存取（JPA）。表結構由 database/ 的 SQL 管理，不會自動改表。 */
/** 會員資料存取（JPA）；會員各店分開（052）。表結構由 database/ 的 SQL 管理，不會自動改表。 */
public interface MemberRepository extends JpaRepository<Member, Long> {
    java.util.Optional<Member> findByStoreIdAndPhone(Long storeId, String phone);
    boolean existsByStoreIdAndPhone(Long storeId, String phone);

    /** 沒有關鍵字時：最新建立的 50 位會員。 */
    List<Member> findTop50ByStoreIdOrderByCreatedAtDesc(Long storeId);

    /** 這間店電話或姓名包含關鍵字（部分比對，% _ 會被跳脫），最多 50 筆。storeId 要給兩次（電話、姓名兩個條件各一次）。 */
    List<Member> findTop50ByStoreIdAndPhoneContainingOrStoreIdAndNameContainingOrderByPhoneAsc(
        Long storeId, String phone, Long storeId2, String name);
}

