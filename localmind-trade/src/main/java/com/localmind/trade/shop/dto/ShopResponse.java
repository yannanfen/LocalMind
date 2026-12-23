package com.localmind.trade.shop.dto;

import com.localmind.trade.shop.entity.Shop;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public record ShopResponse(
        Long id,
        Long merchantId,
        String name,
        String category,
        String address,
        BigDecimal lat,
        BigDecimal lng,
        Integer status,
        LocalDateTime createdAt,
        String businessHours,
        String avgPrice,
        String signatureDishes,
        String sourceUrl,
        LocalDate sourceCollectedAt) {

    public static ShopResponse from(Shop shop) {
        return new ShopResponse(shop.getId(), shop.getMerchantId(), shop.getName(),
                shop.getCategory(), shop.getAddress(), shop.getLat(), shop.getLng(),
                shop.getStatus(), shop.getCreatedAt(), shop.getBusinessHours(), shop.getAvgPrice(),
                shop.getSignatureDishes(), shop.getSourceUrl(), shop.getSourceCollectedAt());
    }
}
