package com.localmind.trade.seckill.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商家创建秒杀活动的入参。店铺取自路径参数，商品归属与价格关系在 Service 内校验。
 */
public record SeckillActivityRequest(
        @NotNull(message = "商品不能为空")
        Long productId,

        @NotNull(message = "秒杀价不能为空")
        @DecimalMin(value = "0.01", message = "秒杀价必须大于 0")
        BigDecimal seckillPrice,

        @NotNull(message = "秒杀库存不能为空")
        @Min(value = 1, message = "秒杀库存至少为 1")
        Integer stock,

        @NotNull(message = "开始时间不能为空")
        LocalDateTime startAt,

        @NotNull(message = "结束时间不能为空")
        LocalDateTime endAt) {
}
