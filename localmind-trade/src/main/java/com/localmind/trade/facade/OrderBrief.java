package com.localmind.trade.facade;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单摘要（门面视图，TR-45）。
 *
 * <p>与 {@code com.localmind.trade.order.dto.OrderBrief} 的区别：门面只暴露
 * {@code OrderService.detail} 能拿到的字段，不包含明细，也不强依赖订单列表 DTO 的
 * {@code createdAt}（详情接口不返回该字段）。跨模块调用方通过门面读取，避免直接依赖
 * 订单模块内部 DTO。
 *
 * @param orderNo        业务订单号
 * @param shopId         店铺 ID
 * @param status         订单状态
 * @param totalAmount    商品合计
 * @param discountAmount 优惠券抵扣金额
 * @param payAmount      实付金额
 * @param expireAt       支付截止时间
 */
public record OrderBrief(
        String orderNo,
        Long shopId,
        String status,
        BigDecimal totalAmount,
        BigDecimal discountAmount,
        BigDecimal payAmount,
        LocalDateTime expireAt) {
}
