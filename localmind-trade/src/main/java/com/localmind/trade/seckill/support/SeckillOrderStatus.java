package com.localmind.trade.seckill.support;

/**
 * 秒杀订单状态常量。落库为字符串，便于排查与跨语言消费。
 */
public final class SeckillOrderStatus {

    private SeckillOrderStatus() {
    }

    /** 已创建，等待支付或落单完成。 */
    public static final String CREATED = "CREATED";

    public static final String PAID = "PAID";

    public static final String CANCELLED = "CANCELLED";

    /** 落单失败（如库存不足、商品下架）。 */
    public static final String FAILED = "FAILED";
}
