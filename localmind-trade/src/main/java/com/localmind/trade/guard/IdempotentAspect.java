package com.localmind.trade.guard;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Arrays;

/**
 * {@link Idempotent} 切面：Redis {@code SET NX EX} 抢占幂等键。
 *
 * <p>key 模板为 {@code lm:idem:{类简名}.{方法名}:{resolvedKey}}。
 * 执行流程：
 * <ol>
 *   <li>{@code setIfAbsent(key, "1", ttl)} 成功 → 执行业务；</li>
 *   <li>已存在 → 抛 {@link ErrorCode#CONFLICT}，业务方法不会被执行；</li>
 *   <li>业务抛异常 → 删除 key 后原样抛出，允许客户端重试；</li>
 *   <li>业务成功 → 保留 key 到 TTL 到期，后续重复请求被拦截。</li>
 * </ol>
 *
 * <p>排序为 {@link Order}(2)：在限流之后执行，重复请求先被 409 拦下时不会消耗业务资源。
 *
 * <p><b>Redis 故障时放行</b>：幂等键是防重手段，Redis 不可用时若拒绝所有请求会放大故障，
 * 因此捕获运行时异常、{@code log.warn} 后继续执行业务。
 */
@Aspect
@Component
@Order(2)
public class IdempotentAspect {

    /** Redis key 前缀。 */
    static final String KEY_PREFIX = "lm:idem:";

    /** 重复提交文案。 */
    static final String MSG_DUPLICATE = "请勿重复提交";

    /** 占位值，内容无意义，只用于占住 key。 */
    static final String PLACEHOLDER = "1";

    private static final Logger log = LoggerFactory.getLogger(IdempotentAspect.class);

    private final StringRedisTemplate redisTemplate;
    private final ExpressionParser expressionParser = new SpelExpressionParser();
    private final DefaultParameterNameDiscoverer parameterNameDiscoverer =
            new DefaultParameterNameDiscoverer();

    public IdempotentAspect(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Around("@annotation(idempotent)")
    public Object around(ProceedingJoinPoint joinPoint, Idempotent idempotent) throws Throwable {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        String key = buildKey(joinPoint, signature, idempotent);

        Boolean acquired;
        try {
            acquired = redisTemplate.opsForValue()
                    .setIfAbsent(key, PLACEHOLDER, Duration.ofSeconds(idempotent.ttlSeconds()));
        } catch (RuntimeException redisFailure) {
            // 可用性优先：Redis 故障时不阻断业务，宁可少一次去重
            log.warn("幂等 Redis 操作失败，放行本次请求：key={}", key, redisFailure);
            return joinPoint.proceed();
        }

        if (!Boolean.TRUE.equals(acquired)) {
            // null 按“未抢到”处理：Redis 正常不会返回 null，保守起见不允许重复执行
            throw new BizException(ErrorCode.CONFLICT, MSG_DUPLICATE);
        }

        try {
            return joinPoint.proceed();
        } catch (Throwable businessFailure) {
            releaseKey(key);
            throw businessFailure;
        }
    }

    /**
     * 业务失败后释放幂等键，让客户端能立即重试。
     *
     * <p>删除自身失败只记 warn：key 会随 TTL 自然过期，不能让清理异常覆盖真正的业务异常。
     */
    private void releaseKey(String key) {
        try {
            redisTemplate.delete(key);
        } catch (RuntimeException cleanupFailure) {
            log.warn("幂等键回滚失败，等待 TTL 自动过期：key={}", key, cleanupFailure);
        }
    }

    /**
     * 拼接幂等 key：{@code lm:idem:{类简名}.{方法名}:{resolvedKey}}。
     *
     * <p>类与方法取目标对象真实类型上的最具体方法，保证 CGLIB 代理下参数名可被
     * {@link DefaultParameterNameDiscoverer} 正确发现。
     */
    private String buildKey(ProceedingJoinPoint joinPoint, MethodSignature signature,
                            Idempotent idempotent) {
        Class<?> targetClass = AopUtils.getTargetClass(joinPoint.getTarget());
        Method method = AopUtils.getMostSpecificMethod(signature.getMethod(), targetClass);
        String action = targetClass.getSimpleName() + "." + method.getName();
        String resolved = resolveKey(idempotent.key(), method, joinPoint.getArgs(),
                joinPoint.getTarget(), signature);
        return KEY_PREFIX + action + ":" + resolved;
    }

    /**
     * 解析 SpEL；表达式为空、求值为空或解析失败时回退到参数哈希。
     */
    private String resolveKey(String expression, Method method, Object[] args, Object target,
                              MethodSignature signature) {
        if (expression == null || expression.isBlank()) {
            return fallbackKey(signature, args);
        }
        try {
            StandardEvaluationContext context = new StandardEvaluationContext(target);
            String[] parameterNames = parameterNameDiscoverer.getParameterNames(method);
            if (parameterNames != null) {
                int bound = Math.min(parameterNames.length, args.length);
                for (int i = 0; i < bound; i++) {
                    context.setVariable(parameterNames[i], args[i]);
                }
            }
            Object value = expressionParser.parseExpression(expression).getValue(context);
            if (value == null || String.valueOf(value).isBlank()) {
                return fallbackKey(signature, args);
            }
            return String.valueOf(value);
        } catch (RuntimeException spelFailure) {
            log.warn("幂等 key SpEL 解析失败，使用参数哈希兜底：expression={}", expression, spelFailure);
            return fallbackKey(signature, args);
        }
    }

    /**
     * 兜底键：方法签名 + {@link Arrays#deepToString(Object[])} 的哈希。
     *
     * <p>相同入参得到相同键，不同入参（含嵌套数组）得到不同键；
     * 强类型哈希会冲突，但结合方法签名后足以支撑“参数级”去重。
     */
    private String fallbackKey(MethodSignature signature, Object[] args) {
        String raw = signature.toShortString() + ":" + Arrays.deepToString(args);
        return Integer.toHexString(raw.hashCode());
    }
}
