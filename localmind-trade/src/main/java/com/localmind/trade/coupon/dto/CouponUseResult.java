package com.localmind.trade.coupon.dto;

import java.math.BigDecimal;

/**
 * 下单锁定券的结果：实际抵扣金额，已保留 2 位小数。
 */
public record CouponUseResult(Long couponId, BigDecimal discountAmount) {
}
