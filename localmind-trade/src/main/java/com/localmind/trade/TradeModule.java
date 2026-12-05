package com.localmind.trade;

/**
 * 交易域模块标记。
 *
 * <p>D2 起承载用户、商家、店铺、商品、优惠券、秒杀、订单。
 * 模块之间只通过 Service 接口 + DTO 调用，禁止跨模块直接查表。
 */
public final class TradeModule {

    public static final String NAME = "trade";

    private TradeModule() {
    }
}
