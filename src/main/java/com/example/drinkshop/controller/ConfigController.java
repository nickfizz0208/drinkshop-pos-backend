package com.example.drinkshop.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;

@RestController
@RequestMapping("/api/config")
public class ConfigController {
    private final String hereMapKey;
    private final BigDecimal storeLat;
    private final BigDecimal storeLng;

    private final com.example.drinkshop.service.CurrentStore stores;

    public ConfigController(@Value("${pos.here.map-key:}") String hereMapKey,
            @Value("${pos.store.lat}") BigDecimal storeLat,
            @Value("${pos.store.lng}") BigDecimal storeLng,
            com.example.drinkshop.service.CurrentStore stores) {
        this.stores = stores;
        this.hereMapKey = hereMapKey;
        this.storeLat = storeLat;
        this.storeLng = storeLng;
    }

    public record Store(BigDecimal lat, BigDecimal lng) {
    }

    public record Response(String hereMapKey, Store store) {
    }

    @GetMapping
    Response config() {
        // 門市座標（052）：登入帳號那間店的；總部或分店沒設定座標時用預設值
        var store = stores.find().filter(x -> x.lat() != null && x.lng() != null);
        return new Response(hereMapKey, store.map(x -> new Store(x.lat(), x.lng())).orElse(new Store(storeLat, storeLng)));
    }
}