package com.localmind.trade.seckill.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.entity.SeckillOrder;
import com.localmind.trade.seckill.mapper.SeckillActivityMapper;
import com.localmind.trade.seckill.mapper.SeckillOrderMapper;
import com.localmind.trade.seckill.support.SeckillOrderStatus;
import com.localmind.trade.seckill.support.SeckillStatus;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 秒杀对账任务：每 5 分钟校验 {@code Redis 剩余库存 + 已抢用户数 == 活动库存}（TR-37）。
 *
 * <p><b>不变量</b>：抢购 Lua 一次完成 {@code DECR stock} 与 {@code SADD users}，补偿 Lua 一次完成
 * {@code SREM users} 与 {@code INCR stock}，两者要么同时发生、要么都不发生。因此对在线活动恒有
 * {@code remaining + allocated == activity.stock}；不等即说明出现了“扣了库存没记用户”“补了库存
 * 没删用户”“Redis 被手工改过”“活动库存被后台改过”等异常，需要立即告警（TC-SECKILL-06）。
 *
 * <p><b>两道口径</b>：① Redis 自身不变量（remaining + SCARD(users) == stock）；② DB 口径
 * （remaining + 有效秒杀订单数 &lt;= stock），用于发现“Redis 没扣但 DB 落单了”之类的真实超卖。
 * DB 数量允许小于库存（消费者异步落单存在在途），超过才是异常。
 *
 * <p><b>容错</b>：DB 查询失败只记录日志并结束本轮；单个活动读 Redis 或库存值非法也只记录日志，
 * 不影响同批其它活动。定时任务绝不向调度器抛异常，否则一次抖动会打乱后续固定延迟节奏。
 */
@Component
public class SeckillReconcileJob {

    /** 对账周期：5 分钟，与需求 7.1 第 8 条一致。 */
    static final long FIXED_DELAY_MILLIS = 300_000L;

    /** 不一致计数器，供 Prometheus 告警规则直接引用。 */
    static final String MISMATCH_METRIC = "localmind.seckill.reconcile.mismatch";

    private static final Logger log = LoggerFactory.getLogger(SeckillReconcileJob.class);

    private final SeckillActivityMapper seckillActivityMapper;

    private final StringRedisTemplate stringRedisTemplate;

    private final MeterRegistry meterRegistry;

    /** 可空：为空时只做 Redis 不变量校验（单测/降级场景）。 */
    private final SeckillOrderMapper seckillOrderMapper;

    /** 单测用：不校验 DB 口径。 */
    public SeckillReconcileJob(SeckillActivityMapper seckillActivityMapper,
                               StringRedisTemplate stringRedisTemplate,
                               MeterRegistry meterRegistry) {
        this(seckillActivityMapper, stringRedisTemplate, meterRegistry, null);
    }

    @Autowired
    public SeckillReconcileJob(SeckillActivityMapper seckillActivityMapper,
                               StringRedisTemplate stringRedisTemplate,
                               MeterRegistry meterRegistry,
                               SeckillOrderMapper seckillOrderMapper) {
        this.seckillActivityMapper = seckillActivityMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.meterRegistry = meterRegistry;
        this.seckillOrderMapper = seckillOrderMapper;
    }

    /**
     * 扫描全部在线活动并逐个对账。
     *
     * <p>只要活动状态是 {@code ONLINE} 就检查，不限制开始/结束时间：已结束但仍有 Redis key 的活动
     * 恰好是最需要发现“库存没清干净”的对象。库存 key 不存在（未预热或已过期）时跳过。
     */
    @Scheduled(fixedDelay = FIXED_DELAY_MILLIS)
    public void reconcile() {
        List<SeckillActivity> activities;
        try {
            activities = seckillActivityMapper.selectList(new LambdaQueryWrapper<SeckillActivity>()
                    .eq(SeckillActivity::getStatus, SeckillStatus.ONLINE));
        } catch (RuntimeException exception) {
            log.error("秒杀对账任务查询活动失败，本轮跳过", exception);
            return;
        }
        if (activities.isEmpty()) {
            log.debug("秒杀对账任务：无在线活动");
            return;
        }

        int checked = 0;
        int mismatched = 0;
        for (SeckillActivity activity : activities) {
            try {
                if (reconcileOne(activity)) {
                    mismatched++;
                }
                checked++;
            } catch (RuntimeException exception) {
                log.error("秒杀对账失败：activityId={}", activity.getId(), exception);
            }
        }
        log.info("秒杀对账任务结束：检查 {} 个，不一致 {} 个", checked, mismatched);
    }

    /**
     * 对账单个活动。
     *
     * @return {@code true} 表示发现不一致并已计数告警
     */
    private boolean reconcileOne(SeckillActivity activity) {
        Long activityId = activity.getId();
        String stockKey = SeckillPreheatJob.STOCK_KEY_PREFIX + activityId;
        String stockValue = stringRedisTemplate.opsForValue().get(stockKey);
        if (stockValue == null) {
            log.debug("秒杀对账跳过：库存 key 不存在，activityId={}", activityId);
            return false;
        }

        long remaining;
        try {
            remaining = Long.parseLong(stockValue.trim());
        } catch (NumberFormatException exception) {
            log.error("秒杀对账失败：库存值非法，activityId={}, stock={}", activityId, stockValue, exception);
            return false;
        }

        // SCARD seckill:users:{activityId}：抢购成功但尚未补偿的用户数
        Long allocated = stringRedisTemplate.opsForSet()
                .size(SeckillPreheatJob.USERS_KEY_PREFIX + activityId);
        long grabbed = allocated == null ? 0L : allocated;
        int expected = activity.getStock() == null ? 0 : activity.getStock();

        if (remaining + grabbed != expected) {
            log.warn("秒杀对账不一致：activityId={}, expected={}, remaining={}, allocated={}",
                    activityId, expected, remaining, grabbed);
            meterRegistry.counter(MISMATCH_METRIC).increment();
            return true;
        }
        return reconcileDb(activity, remaining, expected);
    }

    /**
     * DB 口径的第二道校验：{@code Redis 剩余 + 有效秒杀订单数 <= 活动库存}。
     *
     * <p>有效订单取 {@code CREATED/PAID}，不含 {@code CANCELLED/FAILED}（后者已回滚库存）。
     * 由于消费者是异步落单，{@code remaining + valid} 可能短暂小于库存（在途），但绝不应大于库存；
     * 大于即说明 Redis 与 DB 同时多卖了，属于必须人工介入的资损风险。
     *
     * @return {@code true} 表示发现超卖并已计数
     */
    private boolean reconcileDb(SeckillActivity activity, long remaining, int expected) {
        if (seckillOrderMapper == null) {
            return false;
        }
        Long activityId = activity.getId();
        Long valid;
        try {
            valid = seckillOrderMapper.selectCount(new LambdaQueryWrapper<SeckillOrder>()
                    .eq(SeckillOrder::getActivityId, activityId)
                    .in(SeckillOrder::getStatus, SeckillOrderStatus.CREATED, SeckillOrderStatus.PAID));
        } catch (RuntimeException exception) {
            log.warn("秒杀对账：DB 订单数查询失败，跳过 DB 口径，activityId={}", activityId, exception);
            return false;
        }
        long validOrders = valid == null ? 0L : valid;
        if (remaining + validOrders > expected) {
            log.error("秒杀对账疑似超卖：activityId={}, expected={}, remaining={}, validOrders={}",
                    activityId, expected, remaining, validOrders);
            meterRegistry.counter(MISMATCH_METRIC).increment();
            return true;
        }
        log.debug("秒杀对账 DB 口径正常：activityId={}, remaining={}, validOrders={}",
                activityId, remaining, validOrders);
        return false;
    }
}
