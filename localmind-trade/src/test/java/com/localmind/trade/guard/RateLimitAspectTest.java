package com.localmind.trade.guard;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.common.security.LoginUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TR-42：{@link RateLimitAspect} 的维度解析、固定窗口计数、超限 429 与 Redis 故障放行。
 *
 * <p>用 {@link AspectJProxyFactory} 在纯 Mockito 环境织入切面，不启动 Spring 容器。
 * 用户身份走真实 {@code SecurityContext}，请求来源走真实
 * {@code RequestContextHolder}，不对静态方法做 mock。
 */
@ExtendWith(MockitoExtension.class)
class RateLimitAspectTest {

    @Mock
    private RateLimiter rateLimiter;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @AfterEach
    void clearThreadLocals() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    /* ---------------- 放行与超限 ---------------- */

    @Test
    void shouldAllowRequestWhenCountWithinLimit() {
        when(rateLimiter.tryAcquire(anyString(), eq(3), eq(30))).thenReturn(true);

        SampleService target = new SampleService();
        String result = proxied(target, new RateLimitAspect(rateLimiter)).guarded("bob");

        assertThat(result).isEqualTo("hello bob");
        assertThat(target.calls).isEqualTo(1);
        // 未登录时 USER 维度退化为 anon，而不是抛 401
        verify(rateLimiter).tryAcquire("lm:rate:SampleService.guarded:USER:anon", 3, 30);
    }

    @Test
    void shouldRejectWithTooManyRequestsWhenLimitExceeded() {
        when(rateLimiter.tryAcquire(anyString(), anyInt(), anyInt())).thenReturn(false);

        SampleService target = new SampleService();
        SampleService proxy = proxied(target, new RateLimitAspect(rateLimiter));

        assertThatThrownBy(() -> proxy.guarded("bob"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS);
                    assertThat(ex.getMessage()).isEqualTo("操作过于频繁，请稍后再试");
                });
        // 超限请求不得进入业务方法
        assertThat(target.calls).isZero();
    }

    /* ---------------- 固定窗口计数 ---------------- */

    @Test
    void shouldIncrementEachHitButSetExpireOnlyOnFirstHitInWindow() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.increment("lm:rate:SampleService.counted:USER:anon"))
                .thenReturn(1L, 2L);

        SampleService target = new SampleService();
        SampleService proxy = proxied(target, new RateLimitAspect(new RateLimiter(redisTemplate)));

        // limit=2：第 1、2 次都放行，且只有窗口首请求刷新 TTL
        proxy.counted();
        proxy.counted();

        verify(valueOperations, times(2)).increment("lm:rate:SampleService.counted:USER:anon");
        verify(redisTemplate, times(1))
                .expire("lm:rate:SampleService.counted:USER:anon", Duration.ofSeconds(60));
        assertThat(target.calls).isEqualTo(2);
    }

    /* ---------------- 维度与 key ---------------- */

    @Test
    void shouldUseCurrentUserIdForKeyWhenUserDimension() {
        authenticateAs(42L);
        when(rateLimiter.tryAcquire(anyString(), anyInt(), anyInt())).thenReturn(true);

        proxied(new SampleService(), new RateLimitAspect(rateLimiter)).guarded("bob");

        verify(rateLimiter).tryAcquire("lm:rate:SampleService.guarded:USER:42", 3, 30);
    }

    @Test
    void shouldUseGlobalBucketAndCustomKeyWhenConfigured() {
        when(rateLimiter.tryAcquire(anyString(), anyInt(), anyInt())).thenReturn(true);

        proxied(new SampleService(), new RateLimitAspect(rateLimiter)).customKey();

        // key 属性替换方法名，GLOBAL 维度固定使用 global 标识
        verify(rateLimiter).tryAcquire("lm:rate:SampleService.custom-action:GLOBAL:global", 10, 60);
    }

    @Test
    void shouldUseRemoteAddressForKeyWhenIpDimension() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.7");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        when(rateLimiter.tryAcquire(anyString(), anyInt(), anyInt())).thenReturn(true);

        proxied(new SampleService(), new RateLimitAspect(rateLimiter)).byIp();

        verify(rateLimiter).tryAcquire("lm:rate:SampleService.byIp:IP:203.0.113.7", 10, 60);
    }

    @Test
    void shouldFallBackToLocalWhenIpDimensionHasNoRequestContext() {
        when(rateLimiter.tryAcquire(anyString(), anyInt(), anyInt())).thenReturn(true);

        proxied(new SampleService(), new RateLimitAspect(rateLimiter)).byIp();

        verify(rateLimiter).tryAcquire("lm:rate:SampleService.byIp:IP:local", 10, 60);
    }

    /* ---------------- Redis 故障 ---------------- */

    @Test
    void shouldFailOpenWhenRedisIsUnavailable() {
        when(rateLimiter.tryAcquire(anyString(), anyInt(), anyInt()))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        SampleService target = new SampleService();
        String result = proxied(target, new RateLimitAspect(rateLimiter)).guarded("bob");

        assertThat(result).isEqualTo("hello bob");
        assertThat(target.calls).isEqualTo(1);
    }

    /* ---------------- fixtures ---------------- */

    private static SampleService proxied(SampleService target, RateLimitAspect aspect) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAspect(aspect);
        return factory.getProxy();
    }

    private static void authenticateAs(Long userId) {
        LoginUser principal = new LoginUser(userId, "13800000000", "USER", "tester");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    /** 被测目标：方法级注解由切面在代理调用时读取。 */
    public static class SampleService {

        int calls;

        @RateLimit(limit = 3, windowSeconds = 30)
        public String guarded(String name) {
            calls++;
            return "hello " + name;
        }

        @RateLimit(key = "custom-action", dimension = RateLimitDimension.GLOBAL)
        public String customKey() {
            calls++;
            return "custom";
        }

        @RateLimit(dimension = RateLimitDimension.IP)
        public String byIp() {
            calls++;
            return "ip";
        }

        @RateLimit(limit = 2, windowSeconds = 60)
        public String counted() {
            calls++;
            return "counted";
        }
    }
}
