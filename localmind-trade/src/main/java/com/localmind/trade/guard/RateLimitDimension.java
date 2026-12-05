package com.localmind.trade.guard;

/**
 * {@link RateLimit} 的计数维度。
 *
 * <p>维度决定限流 key 的最后一个片段，不同维度之间互不共享计数：
 * <ul>
 *   <li>{@link #USER}：按当前登录用户计数，未登录退化为 {@code anon}；</li>
 *   <li>{@link #IP}：按请求来源 IP 计数，无 Web 上下文时退化为 {@code local}；</li>
 *   <li>{@link #GLOBAL}：全局单桶计数。</li>
 * </ul>
 */
public enum RateLimitDimension {
    USER,
    IP,
    GLOBAL
}
