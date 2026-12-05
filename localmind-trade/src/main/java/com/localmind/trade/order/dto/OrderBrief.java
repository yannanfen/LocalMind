package com.localmind.trade.order.dto;

import com.localmind.trade.order.entity.Order;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 我的订单列表项。
 *
 * <p>列表只返回用户浏览所需的摘要字段，明细与抵扣信息由详情接口
 * {@link OrderResponse} 提供，避免一次拉取全部 {@code order_item}。
 *
 * @param orderNo     业务订单号
 * @param shopId      店铺 ID
 * @param totalAmount 商品合计
 * @param payAmount   实付金额
 * @param status      订单状态，见 {@link com.localmind.trade.order.support.OrderStatus}
 * @param createdAt   下单时间
 */
public record OrderBrief(
        String orderNo,
        Long shopId,
        BigDecimal totalAmount,
        BigDecimal payAmount,
        String status,
        LocalDateTime createdAt) {

    public static OrderBrief from(Order order) {
        return new OrderBrief(
                order.getOrderNo(),
                order.getShopId(),
                order.getTotalAmount(),
                order.getPayAmount(),
                order.getStatus(),
                order.getCreatedAt());
    }
}
