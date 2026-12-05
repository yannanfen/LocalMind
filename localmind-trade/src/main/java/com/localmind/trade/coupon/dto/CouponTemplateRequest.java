package com.localmind.trade.coupon.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商家创建优惠券模板的入参。
 *
 * <p>{@code discountAmount} 与 {@code discountRate} 由 {@code type} 决定二选一，
 * 跨字段校验在 Service 内完成。
 */
public record CouponTemplateRequest(
        @NotNull(message = "店铺不能为空")
        Long shopId,

        @NotBlank(message = "券名称不能为空")
        @Size(max = 50, message = "券名称最长 50 个字符")
        String name,

        @NotNull(message = "券类型不能为空")
        String type,

        @DecimalMin(value = "0", message = "使用门槛不能为负数")
        BigDecimal thresholdAmount,

        @DecimalMin(value = "0.01", message = "满减金额必须大于 0")
        BigDecimal discountAmount,

        @DecimalMin(value = "0.01", message = "折扣率必须大于 0")
        @DecimalMax(value = "1", message = "折扣率不能大于 1")
        BigDecimal discountRate,

        @NotNull(message = "发行总量不能为空")
        @Min(value = 1, message = "发行总量至少为 1")
        Integer total,

        @NotNull(message = "生效时间不能为空")
        LocalDateTime validFrom,

        @NotNull(message = "失效时间不能为空")
        LocalDateTime validTo) {
}
