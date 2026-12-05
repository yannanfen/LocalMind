package com.localmind.trade.guard;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 固定窗口限流注解，由 {@link RateLimitAspect} 在方法调用前执行。
 *
 * <p>计数落在 Redis，key 模板为
 * {@code lm:rate:{类简名}.{动作}:{维度}:{标识}}；{@link #key()} 非空时以它替换
 * 模板中的“方法名”部分（类简名保留），用于给同一方法的不同语义入口分开计数。
 *
 * <pre>{@code
 * @RateLimit(limit = 5, windowSeconds = 60, dimension = RateLimitDimension.USER)
 * public OrderResponse createOrder(CreateOrderRequest request) { ... }
 * }</pre>
 *
 * <p>声明了 {@link ElementType#TYPE} 目标，便于后续用 {@code @within} 扩展类级默认限流；
 * 当前切面只匹配方法上的 {@code @annotation}。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RateLimit {

    /** 自定义动作名；为空时使用被注解方法的名称。 */
    String key() default "";

    /** 固定窗口内允许的最大请求数（含第 limit 次）。 */
    int limit() default 10;

    /** 固定窗口长度，单位秒。 */
    int windowSeconds() default 60;

    /** 计数维度，默认按登录用户。 */
    RateLimitDimension dimension() default RateLimitDimension.USER;
}
