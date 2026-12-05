package com.localmind.trade.seckill.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.mapper.SeckillActivityMapper;
import com.localmind.trade.seckill.support.SeckillStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 秒杀预热任务：每分钟扫描未来 5 分钟内开始的活动，把库存写入 Redis 并清空用户集合。
 *
 * <p>库存 key 已存在即视为已预热，直接跳过，保证重复执行幂等（活动开始后 key 由扣减逻辑持有）。
 * Redis 或 DB 的异常只记录日志，不向调度器抛出，避免整批预热被单个活动拖垮。
 *
 * <p><b>部署注意</b>：依赖启动类上的 {@code @EnableScheduling}（由 bootstrap 统一开启）；
 * 多实例部署时各实例都会扫描，但 {@code SET} 前先 {@code hasKey} 存在检查窗口仍有极小重复写，
 * 因写入值相同且 {@code DELETE} 幂等，不影响正确性。
 */
@Component
public class SeckillPreheatJob {

    /** 预热提前量：活动开始前 5 分钟。 */
    private static final int PREHEAT_MINUTES = 5;

    /** 扫描周期：60 秒，小于预热窗口，保证不漏活动。 */
    private static final long FIXED_DELAY_MILLIS = 60_000L;

    public static final String STOCK_KEY_PREFIX = "seckill:stock:";

    public static final String USERS_KEY_PREFIX = "seckill:users:";

    private static final Logger log = LoggerFactory.getLogger(SeckillPreheatJob.class);

    private final SeckillActivityMapper seckillActivityMapper;
    private final StringRedisTemplate stringRedisTemplate;

    public SeckillPreheatJob(SeckillActivityMapper seckillActivityMapper,
                             StringRedisTemplate stringRedisTemplate) {
        this.seckillActivityMapper = seckillActivityMapper;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    @Scheduled(fixedDelay = FIXED_DELAY_MILLIS)
    public void preheat() {
        LocalDateTime now = LocalDateTime.now();
        List<SeckillActivity> activities;
        try {
            activities = seckillActivityMapper.selectList(new LambdaQueryWrapper<SeckillActivity>()
                    .eq(SeckillActivity::getStatus, SeckillStatus.ONLINE)
                    .ge(SeckillActivity::getStartAt, now)
                    .le(SeckillActivity::getStartAt, now.plusMinutes(PREHEAT_MINUTES))
                    .orderByAsc(SeckillActivity::getStartAt));
        } catch (RuntimeException e) {
            log.error("秒杀预热任务查询活动失败，本轮跳过", e);
            return;
        }
        if (activities.isEmpty()) {
            log.debug("秒杀预热任务：未来 {} 分钟内无待预热活动", PREHEAT_MINUTES);
            return;
        }

        int preheated = 0;
        int skipped = 0;
        for (SeckillActivity activity : activities) {
            String stockKey = STOCK_KEY_PREFIX + activity.getId();
            try {
                if (Boolean.TRUE.equals(stringRedisTemplate.hasKey(stockKey))) {
                    skipped++;
                    continue;
                }
                int stock = activity.getStock() == null ? 0 : activity.getStock();
                stringRedisTemplate.opsForValue().set(stockKey, String.valueOf(stock));
                stringRedisTemplate.delete(USERS_KEY_PREFIX + activity.getId());
                preheated++;
                log.info("秒杀活动预热完成：activityId={}, stock={}, startAt={}",
                        activity.getId(), stock, activity.getStartAt());
            } catch (RuntimeException e) {
                log.error("秒杀活动预热失败：activityId={}", activity.getId(), e);
            }
        }
        log.info("秒杀预热任务结束：预热 {} 个，已预热跳过 {} 个", preheated, skipped);
    }
}
