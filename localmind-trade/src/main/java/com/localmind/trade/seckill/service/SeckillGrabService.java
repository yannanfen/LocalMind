package com.localmind.trade.seckill.service;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.seckill.dto.SeckillGrabResult;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.job.SeckillPreheatJob;
import com.localmind.trade.seckill.mq.SeckillOrderMessage;
import com.localmind.trade.seckill.mq.SeckillOrderProducer;
import com.localmind.trade.seckill.support.SeckillStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 秒杀抢购入口：活动校验 → 临时入口限流 → Redis Lua 原子扣减。
 *
 * <p>本类只负责“受理”：扣减成功后经 {@link SeckillOrderProducer} 投递排队消息再返回
 * {@code QUEUED}，订单由 Kafka 消费者异步落库（{@link SeckillOrderService}）。库存与用户集合由
 * {@link SeckillPreheatJob} 预热，key 前缀直接复用该任务的常量，避免两处拼写漂移。
 *
 * <p><b>投递必须在返回之前完成</b>：若先返回再异步发送，发送失败时用户已拿到 {@code QUEUED}
 * 却永远等不到订单，且 Redis 库存已被扣掉。因此这里同步发送，失败即先通过
 * {@link SeckillCompensationService} 回滚本次占用（TR-36），再把原异常抛给用户。
 * 补偿本身幂等，消费端的死信补偿重复触发也不会把库存回补两遍。
 *
 * <p>入口限流是临时实现（{@code INCR + EXPIRE}），TR-42 会替换为统一的
 * {@code @RateLimit} 令牌桶切面。
 */
@Service
public class SeckillGrabService {

    /** 活动未开始、已结束或已下线时的统一文案，避免暴露活动状态细节。 */
    static final String MSG_NOT_AVAILABLE = "活动未开始或已结束";

    /** 重复抢购文案。 */
    static final String MSG_DUPLICATED = "请勿重复抢购";

    /** 售罄文案。 */
    static final String MSG_SOLD_OUT = "已售罄";

    /** Redis 故障或脚本返回未知码时的兜底文案。 */
    static final String MSG_BUSY = "系统繁忙，请稍后再试";

    /** 限流超限文案。 */
    static final String MSG_TOO_FREQUENT = "操作过于频繁，请稍后再试";

    /** 抢购受理成功状态：已扣 Redis 库存，等待异步落单。 */
    static final String STATUS_QUEUED = "QUEUED";

    /** 临时入口限流 key 前缀，完整 key 为 {@code seckill:req:{userId}:{activityId}}。 */
    static final String REQUEST_KEY_PREFIX = "seckill:req:";

    /** 临时入口限流窗口：60 秒。 */
    static final Duration REQUEST_WINDOW = Duration.ofSeconds(60);

    /** 临时入口限流阈值：单用户单活动 60 秒内最多 20 次。 */
    static final long MAX_REQUESTS_PER_WINDOW = 20L;

    private static final Logger log = LoggerFactory.getLogger(SeckillGrabService.class);

    private final SeckillService seckillService;
    private final RedisTemplate<String, String> redisTemplate;
    private final SeckillOrderProducer seckillOrderProducer;
    private final SeckillCompensationService compensationService;
    private final DefaultRedisScript<Long> grabScript;

    public SeckillGrabService(SeckillService seckillService,
                              RedisTemplate<String, String> redisTemplate,
                              SeckillOrderProducer seckillOrderProducer,
                              SeckillCompensationService compensationService) {
        this.seckillService = seckillService;
        this.redisTemplate = redisTemplate;
        this.seckillOrderProducer = seckillOrderProducer;
        this.compensationService = compensationService;
        this.grabScript = new DefaultRedisScript<>();
        this.grabScript.setLocation(new ClassPathResource("lua/seckill_grab.lua"));
        this.grabScript.setResultType(Long.class);
    }

    /**
     * 抢购一次：活动必须在线且处于 [startAt, endAt]，再经过临时入口限流，
     * 最后由 Lua 脚本原子完成重复校验、售罄校验、扣库存与记录用户。
     *
     * @return 受理结果，成功时 {@code status=QUEUED}
     */
    public SeckillGrabResult grab(Long activityId, Long userId) {
        SeckillActivity activity = seckillService.require(activityId);
        LocalDateTime now = LocalDateTime.now();
        if (!Integer.valueOf(SeckillStatus.ONLINE).equals(activity.getStatus())
                || activity.getStartAt() == null
                || activity.getEndAt() == null
                || now.isBefore(activity.getStartAt())
                || now.isAfter(activity.getEndAt())) {
            throw new BizException(ErrorCode.CONFLICT, MSG_NOT_AVAILABLE);
        }

        try {
            checkRequestLimit(userId, activityId);
            Long code = redisTemplate.execute(grabScript, keys(activityId), String.valueOf(userId));
            if (code == null) {
                log.error("秒杀脚本返回空结果：activityId={}, userId={}", activityId, userId);
                throw new BizException(ErrorCode.INTERNAL, MSG_BUSY);
            }
            return switch (code.intValue()) {
                case 1 -> {
                    // Lua 已扣减库存并记录用户：投递失败必须先同步回滚本次占用，再原样抛出，
                    // 否则“库存已扣、消息没发”会变成永远等不到订单的幽灵占用
                    try {
                        seckillOrderProducer.send(new SeckillOrderMessage(activityId, userId));
                    } catch (RuntimeException sendFailure) {
                        compensateOnSendFailure(activityId, userId);
                        throw sendFailure;
                    }
                    yield new SeckillGrabResult(activityId, STATUS_QUEUED);
                }
                case -1 -> throw new BizException(ErrorCode.CONFLICT, MSG_SOLD_OUT);
                case -2 -> throw new BizException(ErrorCode.CONFLICT, MSG_DUPLICATED);
                case -3 -> throw new BizException(ErrorCode.CONFLICT, MSG_NOT_AVAILABLE);
                default -> {
                    log.error("秒杀脚本返回未知码：activityId={}, userId={}, code={}",
                            activityId, userId, code);
                    throw new BizException(ErrorCode.INTERNAL, MSG_BUSY);
                }
            };
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("秒杀抢购 Redis 操作失败：activityId={}, userId={}", activityId, userId, e);
            throw new BizException(ErrorCode.INTERNAL, MSG_BUSY);
        }
    }

    /**
     * 入队失败后的同步补偿：回滚 Redis 库存与用户标记。
     *
     * <p>补偿自身失败只记 error、不覆盖原始发送异常——调用方仍应看到“排队失败，请重试”，
     * 残留的不一致由 {@link com.localmind.trade.seckill.job.SeckillReconcileJob} 告警兜底。
     * 补偿服务内部先写幂等键再执行脚本，重复触发不会多回补库存。
     */
    private void compensateOnSendFailure(Long activityId, Long userId) {
        try {
            compensationService.compensate(activityId, userId);
        } catch (RuntimeException compensationFailure) {
            log.error("秒杀入队失败后的同步补偿失败：activityId={}, userId={}",
                    activityId, userId, compensationFailure);
        }
    }

    /**
     * 临时入口限流：单用户单活动 60 秒内最多 20 次，首次请求设置窗口过期时间。
     *
     * <p>INCR 与 EXPIRE 非原子；极端情况下进程在两者之间退出会留下无 TTL 的计数 key，
     * 由 TR-42 的 Lua 令牌桶方案一并解决。
     */
    private void checkRequestLimit(Long userId, Long activityId) {
        String key = REQUEST_KEY_PREFIX + userId + ":" + activityId;
        Long count = redisTemplate.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redisTemplate.expire(key, REQUEST_WINDOW);
        }
        if (count != null && count > MAX_REQUESTS_PER_WINDOW) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, MSG_TOO_FREQUENT);
        }
    }

    /** KEYS[1]=库存，KEYS[2]=已抢购用户集合，顺序必须与 Lua 脚本一致。 */
    private static List<String> keys(Long activityId) {
        return List.of(SeckillPreheatJob.STOCK_KEY_PREFIX + activityId,
                SeckillPreheatJob.USERS_KEY_PREFIX + activityId);
    }
}
