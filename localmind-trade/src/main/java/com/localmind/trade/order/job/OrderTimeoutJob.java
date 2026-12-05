package com.localmind.trade.order.job;

import com.localmind.trade.order.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;

/**
 * 超时关单任务（TR-24）：每 30 秒扫描 Redis ZSet {@code order:expire} 中已到期的订单并关单。
 *
 * <p><b>扫描口径</b>：{@code rangeByScore("order:expire", 0, now, 0, 200)}。score 是下单时写入的
 * {@code expire_at} 在 Asia/Shanghai 的 epoch 秒（见 {@link OrderService#create}），因此这里的
 * {@code now} 必须用同一业务时区换算，不能用 JVM 默认时区，否则跨时区部署会提前/延后关单。
 * 单轮最多处理 200 单（与《详细设计》§3.4 一致），积压由下一轮 fixedDelay 继续消费。
 *
 * <p><b>为什么无条件移除成员</b>：{@link OrderService#cancelInternal(String, String)} 对“订单不存在 /
 * 已取消 / 已支付”都静默返回。这些情况下 ZSet 里的成员已经过期但不再需要关单，如果保留，
 * 每 30 秒都会被重新扫到，形成死循环并挤占单轮 200 的配额，导致真正到期的订单得不到处理。
 * 因此无论 {@code cancelInternal} 成功、幂等还是抛异常，都在 {@code finally} 中移除该成员；
 * 单条异常只记 warn 并继续下一单。
 *
 * <p><b>与事务的关系</b>：本类通过构造注入的 {@link OrderService} <b>代理</b>调用，因此
 * {@code @Transactional} 生效（不能自调用）。多实例部署时每个实例都会扫描，重复处理由
 * {@code cancelInternal} 的条件更新与 {@code OrderService#finishCancel} 的一次性副作用保证幂等；
 * 如需单实例执行，应在 TR-44 接入 ShedLock。
 */
@Component
public class OrderTimeoutJob {

    /** 单轮处理上限，与《详细设计》§3.4 的 LIMIT 200 一致。 */
    private static final int BATCH_SIZE = 200;

    /** score 与 expire_at 的统一业务时区，必须与 {@link OrderService} 中写入时一致。 */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutJob.class);

    private final StringRedisTemplate stringRedisTemplate;
    private final OrderService orderService;

    public OrderTimeoutJob(StringRedisTemplate stringRedisTemplate, OrderService orderService) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.orderService = orderService;
    }

    /** 固定延迟 30 秒（上一轮结束后再计时），避免处理超时时任务叠加执行。 */
    @Scheduled(fixedDelay = 30000)
    public void scan() {
        long now = ZonedDateTime.now(ZONE).toEpochSecond();
        ZSetOperations<String, String> ops = stringRedisTemplate.opsForZSet();
        Set<String> dueOrders = ops.rangeByScore(OrderService.ORDER_EXPIRE_KEY, 0, now, 0, BATCH_SIZE);
        if (dueOrders == null || dueOrders.isEmpty()) {
            log.debug("超时关单任务：无到期订单");
            return;
        }

        int handled = 0;
        int failed = 0;
        for (String orderNo : dueOrders) {
            if (orderNo == null || orderNo.isBlank()) {
                continue;
            }
            try {
                orderService.cancelInternal(orderNo, OrderService.CANCEL_REASON_TIMEOUT);
            } catch (Exception exception) {
                // 单条失败不阻塞本轮其它订单；成员仍会被 finally 清掉，异常留给日志与告警
                failed++;
                log.warn("超时关单失败，跳过 orderNo={}", orderNo, exception);
            } finally {
                // 订单不存在/已支付时也必须清理，否则每轮重复扫描同一条过期成员
                ops.remove(OrderService.ORDER_EXPIRE_KEY, orderNo);
                handled++;
            }
        }
        log.info("超时关单任务完成：到期 {} 单，处理 {} 单，失败 {} 单", dueOrders.size(), handled, failed);
    }
}
