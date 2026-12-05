package com.localmind.trade.seckill.mq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 秒杀排队消息生产者：把 {@code (activityId, userId)} 以 JSON 发到 {@code seckill-order}。
 *
 * <p><b>同步等待 broker ack</b>：{@code KafkaTemplate#send} 本身是异步的，只在发送线程内
 * 排队；若不等结果，broker 不可用时会静默丢失消息——用户拿到 {@code QUEUED}，而订单永远
 * 不会落库，Redis 已扣的库存也无人回补。因此这里用 {@code get(timeout)} 等待一次 ack，
 * 把“没发出去”变成调用方可见的 {@code INTERNAL}。代价是抢购请求多一次网络往返（正常
 * 单机/局域网 broker 在毫秒级）。
 *
 * <p><b>失败语义</b>：任何发送失败都转成 {@code BizException(INTERNAL, "抢购排队失败，请稍后重试")}，
 * 由 {@code SeckillGrabService} 直接抛给接口层。此时 Redis 的库存与用户标记已经扣减，
 * 属于“预扣成功但入队失败”的中间态，回滚交给补偿任务（TR-36）按用户+活动维度处理，
 * 生产端不在此处做补偿，避免与消费端重复扣减/回补互相打架。
 */
@Component
public class SeckillOrderProducer {

    /** 秒杀排队 topic：同一活动的消息用 activityId 作 key，保证活动内有序。 */
    public static final String TOPIC = "seckill-order";

    /** 等待 broker ack 的上限；超过即视为入队失败，避免请求线程被长时间挂住。 */
    private static final long SEND_TIMEOUT_SECONDS = 3L;

    private static final String MSG_ENQUEUE_FAILED = "抢购排队失败，请稍后重试";

    private static final String MSG_MESSAGE_INVALID = "秒杀消息缺少活动或用户";

    private static final Logger log = LoggerFactory.getLogger(SeckillOrderProducer.class);

    private final KafkaTemplate<String, String> kafkaTemplate;

    private final ObjectMapper objectMapper;

    public SeckillOrderProducer(KafkaTemplate<String, String> kafkaTemplate, ObjectMapper objectMapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 投递一条秒杀排队消息，等待 broker ack 后返回。
     *
     * @param message 活动与用户
     * @throws BizException {@code PARAM_INVALID} 消息字段缺失；
     *                      {@code INTERNAL} 序列化或发送失败
     */
    public void send(SeckillOrderMessage message) {
        if (message == null || message.activityId() == null || message.userId() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, MSG_MESSAGE_INVALID);
        }
        String key = String.valueOf(message.activityId());
        try {
            String value = objectMapper.writeValueAsString(message);
            kafkaTemplate.send(TOPIC, key, value).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            log.debug("秒杀排队消息已投递：topic={}, key={}, value={}", TOPIC, key, value);
        } catch (InterruptedException exception) {
            // 恢复中断标记，交由上层线程池策略处理；对调用方仍是“入队失败”
            Thread.currentThread().interrupt();
            log.error("秒杀排队消息发送被中断：activityId={}, userId={}",
                    message.activityId(), message.userId(), exception);
            throw new BizException(ErrorCode.INTERNAL, MSG_ENQUEUE_FAILED);
        } catch (ExecutionException | TimeoutException | JsonProcessingException exception) {
            log.error("秒杀排队消息发送失败：activityId={}, userId={}",
                    message.activityId(), message.userId(), exception);
            throw new BizException(ErrorCode.INTERNAL, MSG_ENQUEUE_FAILED);
        }
    }
}
