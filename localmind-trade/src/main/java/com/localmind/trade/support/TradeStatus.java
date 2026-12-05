package com.localmind.trade.support;

/**
 * 交易域状态常量。用 int 存库便于索引与扩容，语义在此集中定义。
 */
public final class TradeStatus {

    private TradeStatus() {
    }

    /* 用户角色 */
    public static final String ROLE_USER = "USER";
    public static final String ROLE_MERCHANT = "MERCHANT";
    public static final String ROLE_ADMIN = "ADMIN";

    /* 用户状态 */
    public static final int USER_DISABLED = 0;
    public static final int USER_ENABLED = 1;

    /* 商家审核状态 */
    public static final int MERCHANT_PENDING = 0;
    public static final int MERCHANT_APPROVED = 1;
    public static final int MERCHANT_REJECTED = 2;

    /* 店铺状态 */
    public static final int SHOP_CLOSED = 0;
    public static final int SHOP_OPEN = 1;

    /* 商品状态 */
    public static final int PRODUCT_OFF_SHELF = 0;
    public static final int PRODUCT_ON_SHELF = 1;

    /* 优惠券模板状态 */
    public static final int COUPON_TEMPLATE_DISABLED = 0;
    public static final int COUPON_TEMPLATE_ENABLED = 1;
}
