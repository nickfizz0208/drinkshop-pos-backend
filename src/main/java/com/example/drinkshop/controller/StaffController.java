package com.example.drinkshop.controller;

import com.example.drinkshop.repository.PosRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 員工清單：排班、打卡選人用。只回傳在職員工的編號、姓名、職級，不含密碼等欄位；POS 共用帳號不是真人，不列出。 */
@RestController
@RequestMapping("/api/staff")
public class StaffController {
    private final PosRepository pos;
    private final com.example.drinkshop.service.CurrentStore stores;
    public StaffController(PosRepository pos, com.example.drinkshop.service.CurrentStore stores) { this.pos = pos; this.stores = stores; }

    /** clockPinSet：有沒有設定打卡密碼（064）；沒設定的人不能打卡，打卡頁會提示。 */
    public record StaffOption(long staffId, String name, String level, boolean clockPinSet) {}

    /** GET /api/staff：只列出目前登入帳號那間店的員工（052）。 */
    @GetMapping
    List<StaffOption> list() {
        return pos.rows("SELECT staff_id, name, level, clock_pin_hash IS NOT NULL AS pin_set FROM staff_account WHERE active = TRUE AND level NOT IN ('POS', 'POS_BACK') AND store_id = ? ORDER BY staff_id",
                stores.id())
            .stream()
            .map(r -> new StaffOption(PosRepository.number(r, "staff_id"), (String) r.get("name"), (String) r.get("level"),
                PosRepository.flag(r, "pin_set")))
            .toList();
    }
}
