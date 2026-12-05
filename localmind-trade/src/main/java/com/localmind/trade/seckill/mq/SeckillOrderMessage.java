package com.localmind.trade.seckill.mq;

/**
 * 秒杀排队消息：Redis 扣减成功后由 {@link SeckillOrderProducer} 投递，消费者
 * {@link SeckillOrderConsumer} 异步落单。
 *
 * <p>只带 {@code (activityId, userId)} 两个字段：订单号、金额、库存全部由消费者在事务内
 * 重新查库生成，消息体保持最小化，避免生产者端的数据成为下单依据（价格必须取数据库快照）。
 *
 * <p>消息以 {@code activityId} 作为 Kafka key，同一活动的消息落在同一分区，天然获得
 * 活动内有序性；重复投递（重试、生产者重发）由 {@code seckill_order.uk_activity_user}
 * 唯一键兜底幂等。
 */
public record SeckillOrderMessage(Long activityId, Long userId) {
}
