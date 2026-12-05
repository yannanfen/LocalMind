package com.localmind.trade.order.service;

import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 订单号生成器：{@code "LM" + yyyyMMddHHmmss + 6 位随机数}，固定 22 位；时间部分取
 * {@code Asia/Shanghai}，便于按业务时区排查问题。
 *
 * <p>6 位随机数用 {@link ThreadLocalRandom} 生成并左补零。同一秒内只有 100 万个取值，
 * 纯随机时 1000 单落在同一秒的碰撞概率约 39%（生日问题：{@code 1 - e^(-1000²/2e6)}），
 * 「1000 次生成无重复」会不稳定；因此这里在 JVM 内按秒记录已用随机段并重新掷点，
 * 保证同实例同秒不重复（单秒 1e6 单才会耗尽）。
 *
 * <p>跨实例并发仍可能碰撞，唯一性最终由 {@code orders.uk_order_no} 兜底：插入时抛出
 * {@code DuplicateKeyException} 的调用方重新 {@link #next()} 并重试即可。
 */
@Component
public class OrderNoGenerator {

    private static final String PREFIX = "LM";

    private static final DateTimeFormatter TIMESTAMP_FORMATTER =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** 6 位随机数的上界（不包含）。 */
    private static final int RANDOM_BOUND = 1_000_000;

    private final Object lock = new Object();

    /** 当前去重窗口对应的秒，首次调用前为 {@link Long#MIN_VALUE}。 */
    private long currentSecond = Long.MIN_VALUE;

    /** 当前秒内已使用的随机段，换秒时清空。 */
    private final Set<Integer> usedInCurrentSecond = new HashSet<>();

    /**
     * 生成下一个订单号。
     *
     * @return 22 位订单号，如 {@code LM20261205193000123456}
     * @throws IllegalStateException 同一秒内 100 万个随机段全部用尽（正常流量不会发生）
     */
    public String next() {
        synchronized (lock) {
            LocalDateTime now = LocalDateTime.now(ZONE);
            long second = now.atZone(ZONE).toEpochSecond();
            if (second != currentSecond) {
                currentSecond = second;
                usedInCurrentSecond.clear();
            }
            if (usedInCurrentSecond.size() >= RANDOM_BOUND) {
                throw new IllegalStateException("订单号随机段在同一秒内已耗尽");
            }
            int randomPart;
            do {
                randomPart = ThreadLocalRandom.current().nextInt(RANDOM_BOUND);
            } while (!usedInCurrentSecond.add(randomPart));
            // Locale.ROOT：避免默认 Locale 使用非 ASCII 数字（如阿拉伯-印度数字）导致格式不匹配
            return PREFIX + TIMESTAMP_FORMATTER.format(now)
                    + String.format(Locale.ROOT, "%06d", randomPart);
        }
    }
}
