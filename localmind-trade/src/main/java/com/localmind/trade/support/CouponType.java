package com.localmind.trade.support;

/**
 * 优惠券类型常量，存库为字符串，避免魔法值。
 */
public final class CouponType {

    /** 满减券：订单金额达到 thresholdAmount 后减 discountAmount。 */
    public static final String FULL_REDUCTION = "FULL_REDUCTION";

    /** 折扣券：实付金额按 discountRate 折扣计算。 */
    public static final String DISCOUNT = "DISCOUNT";

    private CouponType() {
    }
}
