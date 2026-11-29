package com.example.drinkshop.repository;

/**
 * 飲品配方一項材料、一杯的用量（060 冰量表）。給物料消耗報表、備料「訂單用掉」的 SQL 共用，用法：SUM(oi.qty * " + LiquidSql.PORTIONS + ")。
 * 需要別名：pr＝product_recipe、oi＝order_item。temp_ice 是 ENUM，用 CONCAT 轉成文字再比（H2 會把文字轉 ENUM 而出錯）。
 * - 一般材料：配方份數（沒填當 1）。
 * - 隨冰量材料（pr.liquid）：冰量表、加料扣液體都是毫升（061）。
 *   這項的毫升＝max(0, 冰量表[oi.temp_ice] − Σ(這杯各加料份數 × 該加料的 liquid_deduct)) × 這項份數 ÷ 這杯飲品隨冰量材料份數合計，
 *   再除以這項材料的每單位大小（unit_size，公克當毫升）換回它自己的單位。
 *   冰量表沒填這種冰量、或這項材料沒填每單位大小時，照配方份數。
 */
public final class LiquidSql {
    private LiquidSql() { }

    public static final String PORTIONS = """
        (CASE WHEN pr.liquid AND COALESCE((SELECT si.unit_size FROM inventory si WHERE si.inventory_id = pr.inventory_id),
                                          (SELECT sp.unit_size FROM prep_item sp WHERE sp.prep_id = pr.prep_id)) > 0 THEN COALESCE(
            (SELECT GREATEST(0, ls.amount
                    - COALESCE((SELECT SUM(COALESCE(x.qty, 1) * tt.liquid_deduct) FROM order_item_topping x
                                  JOIN topping tt ON tt.topping_id = x.topping_id WHERE x.item_id = oi.item_id), 0))
                    * COALESCE(pr.portions, 1)
                    / (SELECT SUM(COALESCE(q.portions, 1)) FROM product_recipe q WHERE q.product_id = pr.product_id AND q.liquid = TRUE)
                    / COALESCE((SELECT si.unit_size FROM inventory si WHERE si.inventory_id = pr.inventory_id),
                               (SELECT sp.unit_size FROM prep_item sp WHERE sp.prep_id = pr.prep_id))
               FROM liquid_setting ls WHERE ls.setting_key = CONCAT(oi.temp_ice, '')),
            COALESCE(pr.portions, 1))
         ELSE COALESCE(pr.portions, 1) END)""";
}
