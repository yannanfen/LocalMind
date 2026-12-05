package com.localmind.trade.order.support;

/**
 * 订单状态常量，与 {@code orders.status VARCHAR(16)} 及 {@code UserCoupon.status} 的
 * String 风格保持一致。
 *
 * <p>状态机：
 * <pre>
 * CREATED --支付成功--> PAID --确认收货/自动完成--> COMPLETED
 *    |                    |
 *    +--超时/用户取消--> CANCELLED
 * </pre>
 * 非法流转（如 {@code CANCELLED -> PAID}）一律 {@code CONFLICT("订单状态已变更")}。
 */
public final class OrderStatus {

    /** 已创建，待支付。 */
    public static final String CREATED = "CREATED";

    /** 已支付。 */
    public static final String PAID = "PAID";

    /** 已取消（用户取消或超时关单）。 */
    public static final String CANCELLED = "CANCELLED";

    /** 已完成。 */
    public static final String COMPLETED = "COMPLETED";

    private OrderStatus() {
    }
}
