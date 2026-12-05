package com.localmind.trade.guard;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TR-43：{@link IdempotentAspect} 的首次执行、重复 409、SpEL 解析、失败回滚、TTL 与兜底键。
 *
 * <p>用 {@link AspectJProxyFactory} 在纯 Mockito 环境织入切面，不启动 Spring 容器。
 */
@ExtendWith(MockitoExtension.class)
class IdempotentAspectTest {

    private static final String BY_ORDER_KEY = "lm:idem:SampleService.byOrderNo:ORDER-1";
    private static final String FAILING_KEY = "lm:idem:SampleService.failing:ORDER-1";

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private IdempotentAspect aspect;

    @BeforeEach
    void setUp() {
        aspect = new IdempotentAspect(redisTemplate);
    }

    /* ---------------- 首次执行与重复提交 ---------------- */

    @Test
    void shouldExecuteTargetWhenKeyAcquiredOnFirstSubmission() {
        givenKeyAcquired(BY_ORDER_KEY, 10);

        SampleService target = new SampleService();
        String result = proxied(target).byOrderNo("ORDER-1");

        assertThat(result).isEqualTo("order:ORDER-1");
        assertThat(target.calls).isEqualTo(1);
        // 成功路径保留 key 到 TTL，不做删除
        verify(redisTemplate, never()).delete(anyString());
    }

    @Test
    void shouldRejectDuplicateWithConflictAndSkipTarget() {
        givenKeyRejected(BY_ORDER_KEY, 10);

        SampleService target = new SampleService();
        SampleService proxy = proxied(target);

        assertThatThrownBy(() -> proxy.byOrderNo("ORDER-1"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("请勿重复提交");
                });
        // 重复请求不得进入业务方法
        assertThat(target.calls).isZero();
    }

    /* ---------------- SpEL 解析 ---------------- */

    @Test
    void shouldResolveSpelAgainstParameterName() {
        givenKeyAcquired("lm:idem:SampleService.byOrderNo:ORDER-1", 10);

        proxied(new SampleService()).byOrderNo("ORDER-1");

        verify(valueOperations).setIfAbsent(
                "lm:idem:SampleService.byOrderNo:ORDER-1", "1", Duration.ofSeconds(10));
    }

    @Test
    void shouldResolveNestedSpelProperty() {
        givenKeyAcquired("lm:idem:SampleService.byRequest:9001", 10);

        String result = proxied(new SampleService()).byRequest(new SubmitRequest(9001L));

        assertThat(result).isEqualTo("req:9001");
        verify(valueOperations).setIfAbsent(
                "lm:idem:SampleService.byRequest:9001", "1", Duration.ofSeconds(10));
    }

    /* ---------------- 失败回滚与 TTL ---------------- */

    @Test
    void shouldDeleteKeyAndRethrowWhenBusinessFails() {
        givenKeyAcquired(FAILING_KEY, 10);

        SampleService proxy = proxied(new SampleService());

        assertThatThrownBy(() -> proxy.failing("ORDER-1"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(ex.getMessage()).isEqualTo("boom");
                });
        // 失败必须释放 key，允许客户端立即重试
        verify(redisTemplate).delete(FAILING_KEY);
    }

    @Test
    void shouldApplyConfiguredTtl() {
        givenKeyAcquired("lm:idem:SampleService.withTtl:ORDER-9", 30);

        proxied(new SampleService()).withTtl("ORDER-9");

        verify(valueOperations).setIfAbsent(
                "lm:idem:SampleService.withTtl:ORDER-9", "1", Duration.ofSeconds(30));
    }

    @Test
    void shouldNotMaskBusinessFailureWhenKeyReleaseFails() {
        givenKeyAcquired(FAILING_KEY, 10);
        when(redisTemplate.delete(FAILING_KEY))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        assertThatThrownBy(() -> proxied(new SampleService()).failing("ORDER-1"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(ex.getMessage()).isEqualTo("boom");
                });
    }

    /* ---------------- Redis 故障 ---------------- */

    @Test
    void shouldFailOpenWhenRedisIsUnavailable() {
        when(redisTemplate.opsForValue())
                .thenThrow(new RedisConnectionFailureException("redis down"));

        SampleService target = new SampleService();
        String result = proxied(target).byOrderNo("ORDER-1");

        assertThat(result).isEqualTo("order:ORDER-1");
        assertThat(target.calls).isEqualTo(1);
        verify(redisTemplate, never()).delete(anyString());
    }

    /* ---------------- 无 key 兜底 ---------------- */

    @Test
    void shouldFallBackToArgumentHashWhenKeyIsBlank() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), eq("1"), any(Duration.class)))
                .thenReturn(true);

        SampleService proxy = proxied(new SampleService());
        proxy.plain("A");
        proxy.plain("B");
        proxy.plain("A");

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations, times(3))
                .setIfAbsent(keyCaptor.capture(), eq("1"), any(Duration.class));

        List<String> keys = keyCaptor.getAllValues();
        assertThat(keys).allSatisfy(key ->
                assertThat(key).startsWith("lm:idem:SampleService.plain:"));
        // 相同入参 → 相同兜底键；不同入参 → 不同兜底键
        assertThat(keys.get(0)).isEqualTo(keys.get(2));
        assertThat(keys.get(0)).isNotEqualTo(keys.get(1));
    }

    @Test
    void shouldFallBackToArgumentHashWhenSpelCannotBeEvaluated() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), eq("1"), any(Duration.class)))
                .thenReturn(true);

        proxied(new SampleService()).brokenSpel("ORDER-1");

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).setIfAbsent(keyCaptor.capture(), eq("1"), any(Duration.class));
        assertThat(keyCaptor.getValue())
                .startsWith("lm:idem:SampleService.brokenSpel:")
                .doesNotContain("ORDER-1");
    }

    /* ---------------- fixtures ---------------- */

    private SampleService proxied(SampleService target) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAspect(aspect);
        return factory.getProxy();
    }

    private void givenKeyAcquired(String key, int ttlSeconds) {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(key, "1", Duration.ofSeconds(ttlSeconds)))
                .thenReturn(true);
    }

    private void givenKeyRejected(String key, int ttlSeconds) {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(key, "1", Duration.ofSeconds(ttlSeconds)))
                .thenReturn(false);
    }

    /** 被测目标：所有方法都带 {@link Idempotent}，覆盖不同 key 形态。 */
    public static class SampleService {

        int calls;

        @Idempotent
        public String plain(String orderNo) {
            calls++;
            return "plain:" + orderNo;
        }

        @Idempotent(key = "#orderNo")
        public String byOrderNo(String orderNo) {
            calls++;
            return "order:" + orderNo;
        }

        @Idempotent(key = "#request.id")
        public String byRequest(SubmitRequest request) {
            calls++;
            return "req:" + request.getId();
        }

        @Idempotent(key = "#orderNo", ttlSeconds = 30)
        public String withTtl(String orderNo) {
            calls++;
            return "ttl:" + orderNo;
        }

        @Idempotent(key = "#orderNo.deep")
        public String brokenSpel(String orderNo) {
            calls++;
            return "broken:" + orderNo;
        }

        @Idempotent(key = "#orderNo")
        public String failing(String orderNo) {
            calls++;
            throw new BizException(ErrorCode.INTERNAL, "boom");
        }
    }

    /** SpEL {@code #request.id} 的载体，使用标准 getter 以匹配属性访问语义。 */
    public static class SubmitRequest {

        private final Long id;

        public SubmitRequest(Long id) {
            this.id = id;
        }

        public Long getId() {
            return id;
        }
    }
}
