package com.localmind.trade.coupon.dto;

import com.localmind.trade.coupon.entity.CouponTemplate;
import com.localmind.trade.coupon.entity.UserCoupon;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 用户视角的优惠券：用户券实例 + 模板展示字段。
 *
 * <p>模板已在领券时校验存在，{@code from(coupon, null)} 仅用于模板被删除后的兜底展示。
 */
public record UserCouponResponse(
        Long id,
        Long templateId,
        String name,
        String type,
        BigDecimal thresholdAmount,
        BigDecimal discountAmount,
        BigDecimal discountRate,
        String status,
        LocalDateTime expireAt,
        LocalDateTime receivedAt,
        LocalDateTime usedAt,
        Long orderId) {

    public static UserCouponResponse from(UserCoupon coupon, CouponTemplate template) {
        return new UserCouponResponse(
                coupon.getId(),
                coupon.getTemplateId(),
                template == null ? null : template.getName(),
                template == null ? null : template.getType(),
                template == null ? null : template.getThresholdAmount(),
                template == null ? null : template.getDiscountAmount(),
                template == null ? null : template.getDiscountRate(),
                coupon.getStatus(),
                coupon.getExpireAt(),
                coupon.getReceivedAt(),
                coupon.getUsedAt(),
                coupon.getOrderId());
    }
}
