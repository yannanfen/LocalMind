package com.localmind.trade.coupon.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商家优惠券模板。
 */
@Getter
@Setter
@TableName("coupon_template")
public class CouponTemplate extends BaseEntity {

    private Long shopId;

    private String name;

    /** {@link com.localmind.trade.support.CouponType} */
    private String type;

    private BigDecimal thresholdAmount;

    /** 满减券的减免金额。 */
    private BigDecimal discountAmount;

    /** 折扣券的折扣率，0.85 表示 85 折。 */
    private BigDecimal discountRate;

    private Integer total;

    private Integer remaining;

    private LocalDateTime validFrom;

    private LocalDateTime validTo;

    /** 0 停用，1 启用 */
    private Integer status;
}
