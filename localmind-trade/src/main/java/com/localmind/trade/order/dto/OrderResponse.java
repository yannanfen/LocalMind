package com.localmind.trade.order.dto;

import com.localmind.trade.order.entity.Order;
import com.localmind.trade.order.entity.OrderItem;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 下单结果 / 订单详情。
 *
 * <p>金额均为服务端计算后的最终值：{@code payAmount = totalAmount - discountAmount}。
 *
 * @param orderNo        业务订单号
 * @param shopId         店铺 ID
 * @param status         订单状态，见 {@link com.localmind.trade.order.support.OrderStatus}
 * @param totalAmount    商品合计
 * @param discountAmount 券抵扣金额，未用券为 0.00
 * @param payAmount      实付金额
 * @param expireAt       支付截止时间
 * @param items          商品明细快照
 */
public record OrderResponse(
        String orderNo,
        Long shopId,
        String status,
        BigDecimal totalAmount,
        BigDecimal discountAmount,
        BigDecimal payAmount,
        LocalDateTime expireAt,
        List<ItemView> items) {

    /**
     * 订单明细视图：商品名与单价为下单时的快照。
     */
    public record ItemView(
            Long productId,
            String productName,
            BigDecimal price,
            Integer quantity,
            BigDecimal amount) {
    }

    public static OrderResponse from(Order order, List<OrderItem> orderItems) {
        List<ItemView> views = orderItems.stream()
                .map(item -> new ItemView(
                        item.getProductId(),
                        item.getProductName(),
                        item.getPrice(),
                        item.getQuantity(),
                        item.getAmount()))
                .toList();
        return new OrderResponse(
                order.getOrderNo(),
                order.getShopId(),
                order.getStatus(),
                order.getTotalAmount(),
                order.getDiscountAmount(),
                order.getPayAmount(),
                order.getExpireAt(),
                views);
    }
}
