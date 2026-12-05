package com.localmind.trade.seckill.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.mapper.SeckillActivityMapper;
import com.localmind.trade.seckill.support.SeckillStatus;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * <p><b>为什么只读 Redis</b>：DB 侧 {@code product.stock} 由消费者事务扣减，与 Redis 的对应关系
 * 依赖订单是否落库，口径不同；本任务只验证 Redis 自身的原子不变量。未来要把 DB 库存/有效订单数
 * 一并纳入时在同一方法内追加比较即可。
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

    public SeckillReconcileJob(SeckillActivityMapper seckillActivityMapper,
                               StringRedisTemplate stringRedisTemplate,
                               MeterRegistry meterRegistry) {
        this.seckillActivityMapper = seckillActivityMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.meterRegistry = meterRegistry;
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
        return false;
    }
}
