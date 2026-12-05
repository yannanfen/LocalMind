package com.localmind.trade.seckill.support;

/**
 * 秒杀活动状态常量。用 int 存库，语义集中在此定义。
 */
public final class SeckillStatus {

    private SeckillStatus() {
    }

    /** 已下线，不再对外展示。 */
    public static final int OFFLINE = 0;

    /** 已上线，可被预热与抢购。 */
    public static final int ONLINE = 1;

    /** 已结束。 */
    public static final int ENDED = 2;
}
