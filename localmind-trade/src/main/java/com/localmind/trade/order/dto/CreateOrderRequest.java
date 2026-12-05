package com.localmind.trade.order.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 下单请求。
 *
 * <p>金额不由客户端传入：服务端按 {@code productId} 回查数据库中的当前售价重新计算，
 * 避免客户端伪造价格。
 *
 * @param shopId  店铺 ID
 * @param items   商品行，至少一条
 * @param couponId 使用的 {@code user_coupon.id}，不使用券时为 {@code null}
 */
public record CreateOrderRequest(
        @NotNull(message = "店铺 ID 不能为空")
        Long shopId,

        @NotEmpty(message = "订单商品不能为空")
        List<@Valid Item> items,

        Long couponId) {

    /**
     * 下单商品行。
     *
     * @param productId 商品 ID
     * @param quantity  购买数量，必须 ≥ 1
     */
    public record Item(
            @NotNull(message = "商品 ID 不能为空")
            Long productId,

            @NotNull(message = "购买数量不能为空")
            @Min(value = 1, message = "购买数量必须大于 0")
            Integer quantity) {
    }
}
