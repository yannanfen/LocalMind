package com.localmind.trade.payment.dto;

import com.localmind.trade.payment.support.PayStatus;

/**
 * 支付回调处理结果。
 *
 * <p>重复回调同样返回 {@code SUCCESS}：唯一索引已证明该笔支付处理过，客户端无需重试。
 */
public record PaymentResult(String payNo, String orderNo, String status) {

    /** 成功（含幂等命中）结果。 */
    public static PaymentResult success(String payNo, String orderNo) {
        return new PaymentResult(payNo, orderNo, PayStatus.SUCCESS);
    }
}
