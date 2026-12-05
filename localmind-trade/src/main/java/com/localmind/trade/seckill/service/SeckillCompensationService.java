package com.localmind.trade.seckill.service;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.seckill.job.SeckillPreheatJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

/**
 * 秒杀失败补偿：把“Redis 库存已扣、用户已标记，但订单最终没有落库”的那一次占用退回。
 *
 * <p><b>触发链路</b>（TR-36）：
 * <ol>
 *   <li>{@link SeckillGrabService} 在 {@code producer.send} 失败时同步补偿一次——“库存已扣、
 *       消息没发出去”，用户本次请求也不会返回 {@code QUEUED}，必须先退回占用；</li>
 *   <li>{@code seckill-order-dlq} 的死信消费者在消息重试 3 次仍失败后补偿——消费端事务已回滚，
 *       不会再有订单，占用必须退回。</li>
 * </ol>
 *
 * <p><b>幂等两重</b>：
 * <ul>
 *   <li>幂等键 {@code seckill:compensated:{activityId}:{userId}}，{@code SETNX + 1 天 TTL}。
 *       同一用户对同一活动只允许真正补偿一次；DLQ 重投或生产端同步补偿与死信补偿同时发生时，
 *       后到者直接跳过，不会把库存回补两遍。</li>
 *   <li>回滚 Lua 内部再以 {@code SREM} 的返回值兜底：即使幂等键因 Redis 主从切换丢失，
 *       用户标记已被移除时脚本也返回 0、不执行 {@code INCR}，库存仍然只加一次。</li>
 * </ul>
 *
 * <p><b>失败语义</b>：Redis 异常一律转成 {@code INTERNAL("秒杀补偿失败")} 并向外抛，不吞掉。
 * 死信消费者依赖这个异常让容器不 ack、继续重试；若本次已写入幂等键，则先尽力删除标记，
 * 否则下次重试会被幂等键直接跳过、库存永远补不回来。删除失败只记 warn——回滚脚本本身幂等，
 * 重复执行代价也只是“多查一次 Redis”。
 */
@Service
public class SeckillCompensationService {

    /** 补偿幂等键前缀，完整 key 为 {@code seckill:compensated:{activityId}:{userId}}。 */
    static final String COMPENSATED_KEY_PREFIX = "seckill:compensated:";

    /** 幂等键保留 1 天：覆盖死信重试、人工重放与跨天排查的时间窗。 */
    static final Duration COMPENSATION_TTL = Duration.ofDays(1);

    /** 补偿失败统一文案，由 DLQ 容器据此触发重试。 */
    static final String MSG_COMPENSATION_FAILED = "秒杀补偿失败";

    private static final Logger log = LoggerFactory.getLogger(SeckillCompensationService.class);

    private final StringRedisTemplate stringRedisTemplate;

    private final DefaultRedisScript<Long> rollbackScript;

    public SeckillCompensationService(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.rollbackScript = new DefaultRedisScript<>();
        this.rollbackScript.setLocation(new ClassPathResource("lua/seckill_rollback.lua"));
        this.rollbackScript.setResultType(Long.class);
    }

    /**
     * 回滚一次秒杀占用：移除用户标记并在真正移除成功时把库存加回 1。
     *
     * @param activityId 活动 ID
     * @param userId     用户 ID
     * @throws BizException {@code INTERNAL} Redis 读写失败（不吞，供 DLQ 重试）
     */
    public void compensate(long activityId, long userId) {
        String key = compensationKey(activityId, userId);
        boolean reserved = false;
        try {
            reserved = Boolean.TRUE.equals(stringRedisTemplate.opsForValue()
                    .setIfAbsent(key, "1", COMPENSATION_TTL));
            if (!reserved) {
                log.info("秒杀补偿已执行过，跳过：activityId={}, userId={}, key={}",
                        activityId, userId, key);
                return;
            }
            Long restored = stringRedisTemplate.execute(rollbackScript, keys(activityId),
                    String.valueOf(userId));
            // restored=1 表示本次确实移除了用户标记并回补了库存；0 表示标记已不在（已被回滚过）
            log.info("秒杀补偿完成：activityId={}, userId={}, restored={}",
                    activityId, userId, restored);
        } catch (RuntimeException exception) {
            log.error("秒杀补偿失败：activityId={}, userId={}", activityId, userId, exception);
            if (reserved) {
                releaseMarker(key);
            }
            throw new BizException(ErrorCode.INTERNAL, MSG_COMPENSATION_FAILED);
        }
    }

    /** 补偿幂等键，命名对外可见便于测试与排查。 */
    public String compensationKey(long activityId, long userId) {
        return COMPENSATED_KEY_PREFIX + activityId + ":" + userId;
    }

    /**
     * 补偿失败时尽力撤销幂等键。删除失败只记 warn：不覆盖原始补偿异常，
     * 且回滚脚本的 {@code SREM} 闸门保证重复执行不会多回补库存。
     */
    private void releaseMarker(String key) {
        try {
            stringRedisTemplate.delete(key);
        } catch (RuntimeException cleanupFailure) {
            log.warn("秒杀补偿幂等键清除失败，后续重试可能被幂等键跳过：key={}", key, cleanupFailure);
        }
    }

    /** KEYS[1]=库存，KEYS[2]=已抢购用户集合，顺序必须与 Lua 脚本一致。 */
    private static List<String> keys(long activityId) {
        return List.of(SeckillPreheatJob.STOCK_KEY_PREFIX + activityId,
                SeckillPreheatJob.USERS_KEY_PREFIX + activityId);
    }
}
