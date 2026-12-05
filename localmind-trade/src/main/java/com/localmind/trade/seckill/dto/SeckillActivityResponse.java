package com.localmind.trade.seckill.dto;

import com.localmind.trade.seckill.entity.SeckillActivity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record SeckillActivityResponse(
        Long id,
        Long shopId,
        Long productId,
        String productName,
        BigDecimal seckillPrice,
        Integer stock,
        LocalDateTime startAt,
        LocalDateTime endAt,
        Integer status) {

    public static SeckillActivityResponse from(SeckillActivity activity, String productName) {
        return new SeckillActivityResponse(activity.getId(), activity.getShopId(),
                activity.getProductId(), productName, activity.getSeckillPrice(), activity.getStock(),
                activity.getStartAt(), activity.getEndAt(), activity.getStatus());
    }
}
