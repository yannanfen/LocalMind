package com.localmind.trade.coupon.job;

import com.localmind.trade.coupon.service.CouponService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 优惠券过期任务：每天 03:05 分批把已到期且未使用的券置为 {@code EXPIRED}。
 *
 * <p>循环调用 {@link CouponService#expireBatch(int)} 直到返回 0，单次最多 50 轮（200 * 50 = 10000 条），
 * 避免积压时长时间占用数据库连接；未处理完的存量由次日任务继续（幂等）。
 *
 * <p><b>部署注意</b>：{@link Scheduled} 依赖启动类上的 {@code @EnableScheduling}，本模块未开启，
 * 由 bootstrap 模块统一配置。多实例部署时该任务会在每个实例各跑一次，幂等由
 * {@code WHERE status='UNUSED'} 保证；如需单实例执行，应在 T-LM-TR-44 接入 ShedLock。
 */
@Component
public class CouponExpireJob {

    /** 单批条数：不超过 {@link CouponService#expireBatch(int)} 允许的上界 200。 */
    private static final int BATCH_SIZE = 200;

    /** 单次执行最多轮数：防止异常积压时任务长时间占用连接。 */
    private static final int MAX_ROUNDS = 50;

    private static final Logger log = LoggerFactory.getLogger(CouponExpireJob.class);

    private final CouponService couponService;

    public CouponExpireJob(CouponService couponService) {
        this.couponService = couponService;
    }

    /** 每天 03:05:00 执行；单轮失败由 Spring 调度器记录，下一轮/次日重试。 */
    @Scheduled(cron = "0 5 3 * * *")
    public void expireCoupons() {
        int total = 0;
        int rounds = 0;
        while (rounds < MAX_ROUNDS) {
            int expired = couponService.expireBatch(BATCH_SIZE);
            // <=0 防御异常返回，正常 0 表示已无待过期券
            if (expired <= 0) {
                break;
            }
            total += expired;
            rounds++;
        }
        if (total > 0) {
            log.info("优惠券过期任务完成：置为 EXPIRED 共 {} 条，{} 轮", total, rounds);
        } else {
            log.info("优惠券过期任务完成：无待过期券");
        }
        if (rounds >= MAX_ROUNDS) {
            log.warn("优惠券过期任务达到单次上限 {} 轮，可能仍有余量，余量由次日任务继续", MAX_ROUNDS);
        }
    }
}
