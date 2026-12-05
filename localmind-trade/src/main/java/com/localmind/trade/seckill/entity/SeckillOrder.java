package com.localmind.trade.seckill.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("seckill_order")
public class SeckillOrder extends BaseEntity {

    private Long activityId;

    private Long userId;

    private String orderNo;

    /** {@link com.localmind.trade.seckill.support.SeckillOrderStatus} */
    private String status;
}
