package com.localmind.trade.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单主表。表名用 {@code orders} 而非 {@code order}，因为后者是 MySQL 保留字。
 *
 * <p>状态取值见 {@link com.localmind.trade.order.support.OrderStatus}。
 */
@Getter
@Setter
@TableName("orders")
public class Order extends BaseEntity {

    /** 业务订单号，{@code uk_order_no} 保证唯一。 */
    private String orderNo;

    private Long userId;

    private Long shopId;

    /** 商品合计金额。 */
    private BigDecimal totalAmount;

    /** 券抵扣金额，未用券为 0.00。 */
    private BigDecimal discountAmount;

    /** 实付金额 = totalAmount - discountAmount。 */
    private BigDecimal payAmount;

    /** 使用的 user_coupon.id，未用券为 null。 */
    private Long couponId;

    /** {@link com.localmind.trade.order.support.OrderStatus} */
    private String status;

    /** 支付截止时间，超时后由 OrderTimeoutJob 关单。 */
    private LocalDateTime expireAt;

    private LocalDateTime paidAt;

    private LocalDateTime cancelledAt;

    /** 乐观锁版本号，状态流转与取消时使用。 */
    @Version
    private Integer version;
}
