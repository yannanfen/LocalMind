package com.localmind.trade.coupon.dto;

import com.localmind.trade.coupon.entity.CouponTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record CouponTemplateResponse(
        Long id,
        Long shopId,
        String name,
        String type,
        BigDecimal thresholdAmount,
        BigDecimal discountAmount,
        BigDecimal discountRate,
        Integer total,
        Integer remaining,
        LocalDateTime validFrom,
        LocalDateTime validTo,
        Integer status,
        LocalDateTime createdAt) {

    public static CouponTemplateResponse from(CouponTemplate template) {
        return new CouponTemplateResponse(template.getId(), template.getShopId(), template.getName(),
                template.getType(), template.getThresholdAmount(), template.getDiscountAmount(),
                template.getDiscountRate(), template.getTotal(), template.getRemaining(),
                template.getValidFrom(), template.getValidTo(), template.getStatus(),
                template.getCreatedAt());
    }
}
