package com.localmind.trade.seckill.dto;

/**
 * 抢购受理结果。
 *
 * <p>{@code status=QUEUED} 表示 Redis 已原子扣减库存并记录用户，订单由 Kafka 消费者
 * 异步落库，接口不等待订单创建完成。
 */
public record SeckillGrabResult(Long activityId, String status) {
}
