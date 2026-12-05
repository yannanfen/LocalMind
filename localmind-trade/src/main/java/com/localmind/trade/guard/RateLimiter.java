package com.localmind.trade.guard;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 基于 Redis {@code INCR + EXPIRE} 的固定窗口计数器。
 *
 * <p>把 Redis 交互收敛到一个可注入组件里，切面只负责拼 key 和翻译结果，
 * 单元测试可以直接 mock 本类，不必构造 {@code StringRedisTemplate} 的深层调用链。
 *
 * <p><b>可用性优先</b>：本类不吞异常——Redis 故障会原样抛给 {@link RateLimitAspect}，
 * 由切面统一 {@code log.warn} 后放行。计数器返回 {@code null}（理论上的异常响应）
 * 同样按放行处理，避免限流组件本身成为单点故障。
 */
@Component
public class RateLimiter {

    private final StringRedisTemplate redisTemplate;

    public RateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 尝试获取一次通行配额。
     *
     * <p>计数在窗口内只增不减；窗口的第一次计数（{@code INCR == 1}）设置 TTL，
     * 后续请求不刷新 TTL，从而保证是“固定窗口”而不是“滑动窗口”。
     *
     * @param key           Redis 计数 key
     * @param limit         窗口内最大请求数
     * @param windowSeconds 窗口秒数
     * @return {@code true} 放行；{@code false} 超限
     */
    public boolean tryAcquire(String key, int limit, int windowSeconds) {
        Long count = redisTemplate.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redisTemplate.expire(key, Duration.ofSeconds(windowSeconds));
        }
        return count == null || count <= limit;
    }
}
