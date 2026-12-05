package com.localmind.trade.seckill.mq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.trade.seckill.service.SeckillCompensationService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * 秒杀死信消费者：把重试 3 次仍未落单的消息对应的 Redis 占用退回（TR-36）。
 *
 * <p><b>为什么需要它</b>：{@link SeckillOrderConsumer} 的落单事务失败会把
 * {@code seckill_order}/订单/库存扣减一起回滚，但 Redis 侧在抢购入口已经扣过库存、记过用户。
 * 消息进入 {@code seckill-order-dlq} 说明这笔占用不会再变成订单，必须由本消费者回补，
 * 否则库存被“幽灵订单”永久吃掉（TC-SECKILL-05）。
 *
 * <p><b>ack 策略</b>（手动确认）：
 * <ul>
 *   <li>正常补偿 → ack；</li>
 *   <li>消息体为空 / 非法 JSON / 字段缺失 → warn + ack。死信里的毒消息重试多少次都不会变好，
 *       留着只会永久堵住死信分区；</li>
 *   <li>补偿抛异常（Redis 抖动、幂等键写入失败）→ <b>不 catch、不 ack</b>，异常原样抛给容器，
 *       由 {@code DefaultErrorHandler} 重试。补偿服务自身幂等，重试安全。</li>
 * </ul>
 *
 * <p>消费组独立于主链路（{@code localmind-seckill-dlq}），避免与 {@code localmind-seckill}
 * 的位移互相影响；死信 topic 统一由 {@code KafkaConfig} 的 recoverer 写到 0 号分区，
 * 因此本消费者看到的记录是单分区串行处理。
 */
@Component
public class SeckillDlqConsumer {

    /** 死信 topic，与 {@code com.localmind.bootstrap.config.KafkaConfig} 保持一致。 */
    public static final String DLQ_TOPIC = "seckill-order-dlq";

    /** 死信消费组，独立于主消费组 {@code localmind-seckill}。 */
    public static final String GROUP_ID = "localmind-seckill-dlq";

    private static final Logger log = LoggerFactory.getLogger(SeckillDlqConsumer.class);

    private final SeckillCompensationService compensationService;

    private final ObjectMapper objectMapper;

    public SeckillDlqConsumer(SeckillCompensationService compensationService,
                              ObjectMapper objectMapper) {
        this.compensationService = compensationService;
        this.objectMapper = objectMapper;
    }

    /**
     * 处理一条死信消息：解析成功后补偿 Redis 占用并 ack；解析失败直接 ack 丢弃。
     *
     * <p>补偿异常故意不在本方法内捕获：容器捕获到异常后不会提交位移，下一次重试仍会走
     * 同一条消息，直到补偿成功或达到重试上限，保证“库存一定要退回去”。
     */
    @KafkaListener(topics = DLQ_TOPIC, groupId = GROUP_ID)
    public void onMessage(ConsumerRecord<String, String> record, Acknowledgment ack) {
        SeckillOrderMessage message = parse(record);
        if (message == null) {
            // 毒消息：ack 掉，避免反复重试堵住死信分区
            ack.acknowledge();
            return;
        }
        compensationService.compensate(message.activityId(), message.userId());
        ack.acknowledge();
    }

    /**
     * 解析消息体；为空、非法 JSON 或字段缺失时返回 {@code null}，由调用方 ack 丢弃。
     *
     * <p>死信记录由 {@code DeadLetterPublishingRecoverer} 原样转发，value 仍是主 topic 的 JSON；
     * 原始 topic/partition/offset 在 {@code kafka_original-*} 头里，日志一并打印便于溯源。
     */
    private SeckillOrderMessage parse(ConsumerRecord<String, String> record) {
        String value = record.value();
        if (value == null || value.isBlank()) {
            log.warn("秒杀死信消息体为空，已确认丢弃：topic={}, partition={}, offset={}, key={}",
                    record.topic(), record.partition(), record.offset(), record.key());
            return null;
        }
        SeckillOrderMessage message;
        try {
            message = objectMapper.readValue(value, SeckillOrderMessage.class);
        } catch (JsonProcessingException exception) {
            log.warn("秒杀死信消息反序列化失败，已确认丢弃：topic={}, partition={}, offset={}, key={}, value={}",
                    record.topic(), record.partition(), record.offset(), record.key(), value, exception);
            return null;
        }
        if (message == null || message.activityId() == null || message.userId() == null) {
            log.warn("秒杀死信消息字段缺失，已确认丢弃：topic={}, partition={}, offset={}, key={}, value={}",
                    record.topic(), record.partition(), record.offset(), record.key(), value);
            return null;
        }
        return message;
    }
}
