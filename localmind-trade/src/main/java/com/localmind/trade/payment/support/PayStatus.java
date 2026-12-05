package com.localmind.trade.payment.support;

/**
 * 支付流水状态常量，与 {@code payment.status VARCHAR(16)} 及订单状态的 String 风格保持一致。
 *
 * <p>状态机：{@code INIT -> SUCCESS}（回调成功）、{@code INIT -> FAILED}（渠道失败）；
 * Mock 回调只处理成功态，落库时直接写 {@link #SUCCESS}。
 */
public final class PayStatus {

    /** 已创建，等待渠道回调。 */
    public static final String INIT = "INIT";

    /** 支付成功。 */
    public static final String SUCCESS = "SUCCESS";

    /** 支付失败。 */
    public static final String FAILED = "FAILED";

    private PayStatus() {
    }
}
