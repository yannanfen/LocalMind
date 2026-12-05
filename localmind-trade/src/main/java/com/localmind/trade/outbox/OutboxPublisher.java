package com.localmind.trade.outbox;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.localmind.trade.order.entity.OutboxEvent;
import com.localmind.trade.order.mapper.OutboxEventMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 发件箱投递器（TR-44）：定时扫描 {@code outbox_event} 中待投递的事件并发送到 Kafka。
 *
 * <p><b>为什么需要分布式锁</b>：{@code @Scheduled} 在每个实例上都会触发；没有锁时多个实例
 * 会同时捞到同一批 {@code NEW} 事件并重复发送。这里用 Redis
 * {@code SET lm:lock:outbox <uuid> NX PX 30000} 抢锁，抢不到直接跳过本轮，因此
 * <b>单实例与多实例部署都安全</b>：单实例时锁总能拿到；多实例时同一时刻只有一个实例在投递。
 * 没有引入 ShedLock，避免为一把锁新增依赖。
 *
 * <p><b>锁的释放</b>用 Lua 比对 token 后删除，避免“A 的锁过期后删掉 B 刚拿到的锁”。
 * 锁 TTL 30s 覆盖一轮 100 条、单条 3s 超时的最坏情况；不续期，极端慢批次可能让另一实例
 * 在 TTL 后重叠执行，但由于事件状态更新是幂等的（成功置 {@code SENT}，失败只递增重试），
 * 重叠最多造成重复投递，不会丢事件。若要求严格一次投递，需要业务侧消费端幂等。
 *
 * <p><b>重试</b>：发送失败时 {@code retry_count + 1}，{@code next_retry_at = now + 1s * 2^(n-1)}，
 * 上限 5 分钟；累计 5 次失败置 {@code FAILED}，由人工/后续补偿处理。成功置 {@code SENT}。
 * 单条事件抛异常不会中断整批，剩余事件继续投递。
 *
 * <p><b>扫描条件</b>：{@code status='NEW'} 且（{@code next_retry_at IS NULL} 或已到期），
 * 按 id 升序取 100 条。兼容历史数据中 {@code next_retry_at} 为 NULL 的立即投递语义。
 */
@Component
public class OutboxPublisher {

    /** Redis 锁 key。 */
    public static final String LOCK_KEY = "lm:lock:outbox";

    /** 锁 TTL：覆盖一轮批次的最坏耗时。 */
    static final Duration LOCK_TTL = Duration.ofSeconds(30);

    /** 每批最多处理条数，避免长事务/长时间持锁。 */
    static final int BATCH_SIZE = 100;

    /** 超过该失败次数置 FAILED。 */
    static final int MAX_ATTEMPTS = 5;

    /** 单条发送等待 broker ack 的上限。 */
    private static final long SEND_TIMEOUT_SECONDS = 3L;

    /** 指数退避上限。 */
    private static final Duration MAX_RETRY_DELAY = Duration.ofMinutes(5);

    /** 未配置映射时使用的默认 topic。 */
    public static final String DEFAULT_TOPIC = "localmind-events";

    /** 已知事件类型到 topic 的映射；新增事件类型时在此登记。 */
    private static final Map<String, String> TOPIC_BY_EVENT_TYPE = Map.of(
            "ORDER_CREATED", "localmind-order-events",
            "ORDER_PAID", "localmind-order-events",
            "ORDER_CANCELLED", "localmind-order-events");

    /** 释放锁：只有 value 仍等于自己的 token 才删除。 */
    private static final String UNLOCK_LUA =
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end";

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT =
            new DefaultRedisScript<>(UNLOCK_LUA, Long.class);

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxEventMapper outboxEventMapper;

    private final KafkaTemplate<String, String> kafkaTemplate;

    private final StringRedisTemplate redisTemplate;

    public OutboxPublisher(OutboxEventMapper outboxEventMapper,
                           KafkaTemplate<String, String> kafkaTemplate,
                           StringRedisTemplate redisTemplate) {
        this.outboxEventMapper = Objects.requireNonNull(outboxEventMapper, "outboxEventMapper 不能为空");
        this.kafkaTemplate = Objects.requireNonNull(kafkaTemplate, "kafkaTemplate 不能为空");
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate 不能为空");
    }

    /**
     * 扫描并投递一批待发送事件；拿不到锁时本轮直接返回。
     *
     * <p>方法公开是为了让测试和运维手动触发；生产由 {@code @Scheduled} 每秒调用。
     */
    @Scheduled(fixedDelay = 1000)
    public void publishPending() {
        String token = UUID.randomUUID().toString();
        if (!tryLock(token)) {
            return;
        }
        try {
            List<OutboxEvent> events = outboxEventMapper.selectList(pendingQuery(LocalDateTime.now()));
            if (events == null || events.isEmpty()) {
                return;
            }
            // SQL 已经 LIMIT，这里再兜一层：即使查询构造被改动或 mock 返回超量数据，
            // 也不会让单轮持锁时间随结果集无限增长
            int batchSize = Math.min(events.size(), BATCH_SIZE);
            for (int index = 0; index < batchSize; index++) {
                OutboxEvent event = events.get(index);
                try {
                    publishOne(event);
                } catch (RuntimeException exception) {
                    // 单条失败（含 updateById 异常）不能拖垮整批，下一轮会重新捞到未置终态的事件
                    log.error("Outbox 事件处理异常，跳过本条继续：id={}, eventType={}",
                            event.getId(), event.getEventType(), exception);
                }
            }
        } catch (RuntimeException exception) {
            log.error("Outbox 扫描待投递事件失败，跳过本轮", exception);
        } finally {
            unlock(token);
        }
    }

    /* ---------------- 投递 ---------------- */

    private void publishOne(OutboxEvent event) {
        LocalDateTime now = LocalDateTime.now();
        try {
            kafkaTemplate.send(resolveTopic(event.getEventType()), kafkaKey(event), event.getPayload())
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            event.setStatus(OutboxService.STATUS_SENT);
            event.setNextRetryAt(null);
            outboxEventMapper.updateById(event);
            log.debug("Outbox 事件已投递：id={}, eventType={}", event.getId(), event.getEventType());
        } catch (InterruptedException exception) {
            // 恢复中断标记；本次按失败处理，下一轮再试
            Thread.currentThread().interrupt();
            markFailure(event, now, exception);
        } catch (ExecutionException | TimeoutException | RuntimeException exception) {
            markFailure(event, now, exception);
        }
    }

    /**
     * 记录一次失败：递增 {@code retry_count}，未达上限按指数退避安排下次投递，达到上限置
     * {@code FAILED}。写库失败时异常向上抛，由调用方跳过本条继续整批。
     */
    private void markFailure(OutboxEvent event, LocalDateTime now, Throwable cause) {
        int attempts = event.getRetryCount() == null ? 0 : event.getRetryCount();
        attempts++;
        event.setRetryCount(attempts);
        if (attempts >= MAX_ATTEMPTS) {
            event.setStatus(OutboxService.STATUS_FAILED);
            event.setNextRetryAt(null);
            log.error("Outbox 事件连续失败达到 {} 次，置 FAILED：id={}, eventType={}",
                    MAX_ATTEMPTS, event.getId(), event.getEventType(), cause);
        } else {
            event.setStatus(OutboxService.STATUS_NEW);
            event.setNextRetryAt(now.plus(retryDelay(attempts)));
            log.warn("Outbox 事件投递失败（第 {} 次），{} 后重试：id={}, eventType={}",
                    attempts, retryDelay(attempts), event.getId(), event.getEventType(), cause);
        }
        outboxEventMapper.updateById(event);
    }

    /** 指数退避：1s、2s、4s、8s……上限 5 分钟。 */
    static Duration retryDelay(int failedAttempts) {
        long seconds = 1L << Math.max(0, failedAttempts - 1);
        Duration delay = Duration.ofSeconds(seconds);
        return delay.compareTo(MAX_RETRY_DELAY) > 0 ? MAX_RETRY_DELAY : delay;
    }

    /**
     * 事件类型到 topic 的映射；未知类型统一投递到 {@link #DEFAULT_TOPIC}。
     * package-private 供单测直接断言映射关系。
     */
    static String resolveTopic(String eventType) {
        // Map.of 不接受 null key，事件类型缺失时直接走默认 topic
        return eventType == null ? DEFAULT_TOPIC : TOPIC_BY_EVENT_TYPE.getOrDefault(eventType, DEFAULT_TOPIC);
    }

    private static String kafkaKey(OutboxEvent event) {
        String aggregateId = event.getAggregateId();
        return aggregateId == null || aggregateId.isBlank() ? String.valueOf(event.getId()) : aggregateId;
    }

    private QueryWrapper<OutboxEvent> pendingQuery(LocalDateTime now) {
        return new QueryWrapper<OutboxEvent>()
                .eq("status", OutboxService.STATUS_NEW)
                // 兼容历史数据：next_retry_at 为 NULL 视为立即可投递
                .and(wrapper -> wrapper.isNull("next_retry_at").or().le("next_retry_at", now))
                .orderByAsc("id")
                .last("LIMIT " + BATCH_SIZE);
    }

    /* ---------------- 分布式锁 ---------------- */

    private boolean tryLock(String token) {
        try {
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(LOCK_KEY, token, LOCK_TTL);
            return Boolean.TRUE.equals(acquired);
        } catch (RuntimeException exception) {
            // Redis 不可用时选择跳过本轮而不是无锁投递，避免多实例重复发送
            log.warn("Outbox 抢锁失败（Redis 异常），跳过本轮", exception);
            return false;
        }
    }

    private void unlock(String token) {
        try {
            redisTemplate.execute(UNLOCK_SCRIPT, List.of(LOCK_KEY), token);
        } catch (RuntimeException exception) {
            log.warn("Outbox 释放锁失败，等待 TTL 自动过期", exception);
        }
    }
}
