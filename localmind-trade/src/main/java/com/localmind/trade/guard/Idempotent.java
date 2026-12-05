package com.localmind.trade.guard;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 幂等注解：同一幂等键在 TTL 内只允许一次成功执行。
 *
 * <p>由 {@link IdempotentAspect} 在方法调用前用 Redis
 * {@code SET key 1 NX EX ttl} 抢占；抢占失败即视为重复提交，抛 409。
 * 业务执行失败会删除 key，允许客户端立即重试；成功则保留 key 到 TTL 到期。
 *
 * <pre>{@code
 * @Idempotent(key = "#request.id", ttlSeconds = 10)
 * public PayResponse pay(PayRequest request) { ... }
 * }</pre>
 *
 * <p>{@link #key()} 是 SpEL 表达式，可引用方法参数名（如 {@code #orderNo}）或参数属性
 * （如 {@code #request.id}）。为空或解析失败时回退到“方法签名 + 参数哈希”，
 * 仍然能对相同入参去重。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Idempotent {

    /** 幂等键 SpEL 表达式；为空时按方法签名 + 参数哈希兜底。 */
    String key() default "";

    /** 幂等键存活秒数，也是业务失败后客户端可重试窗口的上限。 */
    int ttlSeconds() default 10;
}
