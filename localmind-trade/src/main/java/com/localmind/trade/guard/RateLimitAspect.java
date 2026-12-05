package com.localmind.trade.guard;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.common.security.SecurityUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * {@link RateLimit} 切面：固定窗口限流，超限抛 429。
 *
 * <p>key 由“类简名 + 方法名 + 维度 + 维度标识”拼成，全部落在 Redis：
 * <pre>
 * lm:rate:{类简名}.{方法名}:{USER|IP|GLOBAL}:{userId|ip|global}
 * </pre>
 * {@link RateLimit#key()} 非空时以它替换方法名部分。
 *
 * <p>排序为 {@link Order}(1)：先限流、后幂等（{@code @Order(2)}），
 * 避免重复提交请求消耗两次限流配额。
 *
 * <p><b>Redis 故障时放行</b>：限流是保护措施，不应在 Redis 抖动时把正常流量全部拒绝，
 * 因此捕获运行时异常并 {@code log.warn}，随后继续执行业务。
 */
@Aspect
@Component
@Order(1)
public class RateLimitAspect {

    /** Redis key 前缀。 */
    static final String KEY_PREFIX = "lm:rate:";

    /** 超限文案，与秒杀入口保持一致的对外措辞。 */
    static final String MSG_TOO_FREQUENT = "操作过于频繁，请稍后再试";

    /** 未登录用户的计数标识。 */
    static final String ANONYMOUS = "anon";

    /** 无 Web 请求上下文时的 IP 标识。 */
    static final String LOCAL = "local";

    /** GLOBAL 维度的固定计数标识。 */
    static final String GLOBAL_ID = "global";

    private static final Logger log = LoggerFactory.getLogger(RateLimitAspect.class);

    private final RateLimiter rateLimiter;

    public RateLimitAspect(RateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
    }

    @Around("@annotation(rateLimit)")
    public Object around(ProceedingJoinPoint joinPoint, RateLimit rateLimit) throws Throwable {
        String key = buildKey(joinPoint, rateLimit);

        boolean allowed;
        try {
            allowed = rateLimiter.tryAcquire(key, rateLimit.limit(), rateLimit.windowSeconds());
        } catch (RuntimeException redisFailure) {
            // 可用性优先：限流组件故障时放行，而不是让业务整体不可用
            log.warn("限流 Redis 操作失败，放行本次请求：key={}", key, redisFailure);
            return joinPoint.proceed();
        }

        if (!allowed) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, MSG_TOO_FREQUENT);
        }
        return joinPoint.proceed();
    }

    /**
     * 拼接限流 key：{@code lm:rate:{类简名}.{动作}:{维度}:{标识}}。
     *
     * <p>类简名取目标对象真实类型（{@link AopUtils#getTargetClass}），
     * 避免 JDK 动态代理把类名变成接口名。
     */
    private String buildKey(ProceedingJoinPoint joinPoint, RateLimit rateLimit) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Class<?> targetClass = AopUtils.getTargetClass(joinPoint.getTarget());
        String action = rateLimit.key().isBlank()
                ? signature.getMethod().getName()
                : rateLimit.key();
        return KEY_PREFIX + targetClass.getSimpleName() + "." + action + ":"
                + rateLimit.dimension().name() + ":" + resolveDimensionId(rateLimit.dimension());
    }

    private String resolveDimensionId(RateLimitDimension dimension) {
        return switch (dimension) {
            case USER -> currentUserIdOrAnonymous();
            case IP -> clientIp();
            case GLOBAL -> GLOBAL_ID;
        };
    }

    /**
     * 已登录取用户 id，未登录（或 SecurityContext 不可用）退化到 {@code anon}。
     * 不能直接抛 401：限流应覆盖匿名入口，例如登录、注册、验证码。
     */
    private String currentUserIdOrAnonymous() {
        try {
            Long userId = SecurityUtils.currentUserId();
            return userId == null ? ANONYMOUS : String.valueOf(userId);
        } catch (RuntimeException notAuthenticated) {
            return ANONYMOUS;
        }
    }

    /**
     * 取 {@code remoteAddr}；没有请求上下文（异步线程、定时任务、单元测试）时退化到
     * {@code local}。不解析 {@code X-Forwarded-For}：未受信代理下该头可被伪造。
     */
    private String clientIp() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            HttpServletRequest request = servletAttributes.getRequest();
            String remoteAddr = request == null ? null : request.getRemoteAddr();
            if (remoteAddr != null && !remoteAddr.isBlank()) {
                return remoteAddr;
            }
        }
        return LOCAL;
    }
}
