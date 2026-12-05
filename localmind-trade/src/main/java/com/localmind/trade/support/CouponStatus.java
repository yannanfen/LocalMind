package com.localmind.trade.support;

/**
 * 用户优惠券状态常量。
 *
 * <p>状态机：{@code UNUSED -> USED}（下单核销）、{@code UNUSED -> EXPIRED}（定时任务），
 * 订单取消时 {@code USED -> UNUSED}（仅当未过期）。
 */
public final class CouponStatus {

    /** 未使用。 */
    public static final String UNUSED = "UNUSED";

    /** 已使用。 */
    public static final String USED = "USED";

    /** 已过期。 */
    public static final String EXPIRED = "EXPIRED";

    private CouponStatus() {
    }
}
