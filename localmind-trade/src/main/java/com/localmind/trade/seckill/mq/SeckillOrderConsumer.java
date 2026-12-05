package com.localmind.trade.seckill.mq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.trade.seckill.service.SeckillOrderService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * 秒杀排队消息消费者：解析 {@code (activityId, userId)} 后交给 {@link SeckillOrderService} 落单。
 *
 * <p><b>ack 策略</b>（手动确认，{@code ack-mode: manual_immediate}）：
 * <ul>
 *   <li>落单成功 → ack；</li>
 *   <li>消息体为空或 JSON 非法 → log.warn + ack。毒消息重试多少次都不会变好，只会长期占住分区；</li>
 *   <li>{@link BizException}（活动已结束、库存不足、商品下架）→ log.warn + ack，不落单。
 *       这类失败是业务性的，重试同样不会成功；已扣的 Redis 库存与用户标记由补偿任务（TR-36）回滚；</li>
 *   <li>其它异常（DB 抖动、Redis 不可用、Outbox 序列化失败）→ 原样抛给
 *       {@code DefaultErrorHandler}，按 FixedBackOff(1s, 2 次) 重试，共 3 次仍失败则投递到
 *       {@code seckill-order-dlq}，恢复成功后由容器提交位移，不会无限重放。</li>
 * </ul>
 *
 * <p>消费组固定 {@code localmind-seckill}：以 activityId 作消息 key，同一活动的消息落在同一分区，
 * 由单个消费者串行处理，配合唯一键把并发重复压到最小。
 */
@Component
public class SeckillOrderConsumer {

    /** 秒杀消费组，与 {@code spring.kafka.consumer.group-id} 保持一致。 */
    public static final String GROUP_ID = "localmind-seckill";

    private static final Logger log = LoggerFactory.getLogger(SeckillOrderConsumer.class);

    private final SeckillOrderService seckillOrderService;

    private final ObjectMapper objectMapper;

    public SeckillOrderConsumer(SeckillOrderService seckillOrderService, ObjectMapper objectMapper) {
        this.seckillOrderService = seckillOrderService;
        this.objectMapper = objectMapper;
    }

    /**
     * 处理一条秒杀排队消息。
     *
     * <p>只有业务侧“重试也不会成功”的失败才在这里 ack 掉；基础设施类异常一律向上抛，
     * 交给重试 + 死信链路，保证消息不丢。
     */
    @KafkaListener(topics = SeckillOrderProducer.TOPIC, groupId = GROUP_ID)
    public void onMessage(ConsumerRecord<String, String> record, Acknowledgment ack) {
        SeckillOrderMessage message = parse(record);
        if (message == null) {
            // 毒消息：ack 掉，避免反复重试堵住分区
            ack.acknowledge();
            return;
        }
        try {
            seckillOrderService.createFromMessage(message);
        } catch (BizException exception) {
            // 业务失败不重试：重放结果一致，只会拖慢同分区其它用户
            log.warn("秒杀落单业务失败，已确认丢弃该消息：topic={}, partition={}, offset={}, key={}, message={}, errorCode={}, error={}",
                    record.topic(), record.partition(), record.offset(), record.key(), message,
                    exception.getErrorCode(), exception.getMessage());
            ack.acknowledge();
            return;
        }
        ack.acknowledge();
    }

    /**
     * 解析消息体；为空、非法 JSON 或字段缺失时返回 {@code null}，由调用方 ack 丢弃。
     */
    private SeckillOrderMessage parse(ConsumerRecord<String, String> record) {
        String value = record.value();
        if (value == null || value.isBlank()) {
            log.warn("秒杀消息体为空，已确认丢弃：topic={}, partition={}, offset={}, key={}",
                    record.topic(), record.partition(), record.offset(), record.key());
            return null;
        }
        SeckillOrderMessage message;
        try {
            message = objectMapper.readValue(value, SeckillOrderMessage.class);
        } catch (JsonProcessingException exception) {
            log.warn("秒杀消息反序列化失败，已确认丢弃：topic={}, partition={}, offset={}, key={}, value={}",
                    record.topic(), record.partition(), record.offset(), record.key(), value, exception);
            return null;
        }
        if (message == null || message.activityId() == null || message.userId() == null) {
            log.warn("秒杀消息字段缺失，已确认丢弃：topic={}, partition={}, offset={}, key={}, value={}",
                    record.topic(), record.partition(), record.offset(), record.key(), value);
            return null;
        }
        return message;
    }
}
