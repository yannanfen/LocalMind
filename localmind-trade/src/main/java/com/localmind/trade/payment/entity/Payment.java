package com.localmind.trade.payment.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付流水表。{@code uk_pay_no} 与 {@code uk_order_no} 共同保证“一单一支付”。
 *
 * <p>回调幂等依赖唯一索引：重复的 {@code pay_no} 或同一订单的第二次支付回调都会触发
 * {@code DuplicateKeyException}，由 {@code PaymentService} 视为已处理并直接返回成功。
 * 状态取值见 {@link com.localmind.trade.payment.support.PayStatus}。
 */
@Getter
@Setter
@TableName("payment")
public class Payment extends BaseEntity {

    /** 渠道支付流水号，{@code uk_pay_no} 保证唯一。 */
    private String payNo;

    /** 业务订单号，{@code uk_order_no} 保证一单一支付。 */
    private String orderNo;

    /** 支付渠道，Mock 回调固定为 {@code MOCK}。 */
    private String channel;

    /** 回调金额，需与 {@code orders.pay_amount} 完全一致。 */
    private BigDecimal amount;

    /** {@link com.localmind.trade.payment.support.PayStatus} */
    private String status;

    /** 渠道原始回调报文（JSON），便于对账与排查。 */
    private String rawPayload;

    /** 支付成功时间，非成功态为 null。 */
    private LocalDateTime paidAt;
}
