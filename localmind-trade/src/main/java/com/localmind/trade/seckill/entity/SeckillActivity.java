package com.localmind.trade.seckill.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@TableName("seckill_activity")
public class SeckillActivity extends BaseEntity {

    private Long shopId;

    private Long productId;

    private BigDecimal seckillPrice;

    /** 秒杀库存，与商品库存分离，预热时写入 Redis。 */
    private Integer stock;

    private LocalDateTime startAt;

    private LocalDateTime endAt;

    /** {@link com.localmind.trade.seckill.support.SeckillStatus} */
    private Integer status;
}
