package com.localmind.trade.coupon.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 用户领取的优惠券。
 */
@Getter
@Setter
@TableName("user_coupon")
public class UserCoupon extends BaseEntity {

    private Long userId;

    private Long templateId;

    /** {@link com.localmind.trade.support.CouponStatus} */
    private String status;

    /** 核销后关联的订单。 */
    private Long orderId;

    private LocalDateTime receivedAt;

    private LocalDateTime usedAt;

    private LocalDateTime expireAt;
}
