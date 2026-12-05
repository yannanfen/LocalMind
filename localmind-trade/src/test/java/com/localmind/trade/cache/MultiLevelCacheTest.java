package com.localmind.trade.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link MultiLevelCache} 单元测试：纯 Mockito，不启动 Spring 上下文。
 *
 * <p>用可推进的 {@link MutableClock} 精确控制逻辑过期，用 {@code Runnable::run} 作为同步执行器
 * 让"异步刷新"在测试中内联执行，因此绝大多数用例既不需要 sleep 也不会有时序抖动。
 * 只有"刷新真的跑在别的线程"和"10 线程单飞"两个用例使用真实线程池，并在 finally 中关闭。
 */
@ExtendWith(MockitoExtension.class)
class MultiLevelCacheTest {

    private static final String KEY = "product:detail:1001";

    private static final String REDIS_KEY = "lm:cache:" + KEY;

    private static final Duration TTL = Duration.ofMinutes(1);

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private MutableClock clock;

    private CacheProperties properties;

    private SimpleMeterRegistry meterRegistry;

    private MultiLevelCache cache;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(1_700_000_000_000L);
        properties = new CacheProperties();
        meterRegistry = new SimpleMeterRegistry();
        // Runnable::run 让 refreshExecutor 内联执行，逻辑过期的刷新结果可以直接断言
        cache = new MultiLevelCache(redisTemplate, meterRegistry, properties, Runnable::run, clock);
    }

    @AfterEach
    void tearDown() {
        meterRegistry.close();
    }

    @Test
    @DisplayName("本地命中：不访问 Redis，也不重复执行 loader")
    void localHit_doesNotTouchRedisOrLoader() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        AtomicInteger loads = new AtomicInteger();
        Supplier<String> loader = () -> "v" + loads.incrementAndGet();

        assertThat(cache.getOrLoad(KEY, String.class, TTL, loader)).isEqualTo("v1");
        clearInvocations(redisTemplate, valueOperations);

        assertThat(cache.getOrLoad(KEY, String.class, TTL, loader)).isEqualTo("v1");

        assertThat(loads.get()).isEqualTo(1);
        verifyNoInteractions(valueOperations);
        verify(redisTemplate, never()).opsForValue();
    }

    @Test
    @DisplayName("Redis 命中：回填本地，第二次读取不再访问 Redis")
    void redisHit_backfillsLocalAndSkipsLoaderOnSecondRead() throws Exception {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(REDIS_KEY))
                .thenReturn(envelopeJson("cached-in-redis", clock.millis() + TTL.toMillis()));
        AtomicInteger loads = new AtomicInteger();

        assertThat(cache.getOrLoad(KEY, String.class, TTL, () -> "db" + loads.incrementAndGet()))
                .isEqualTo("cached-in-redis");
        assertThat(cache.getOrLoad(KEY, String.class, TTL, () -> "db" + loads.incrementAndGet()))
                .isEqualTo("cached-in-redis");

        assertThat(loads.get()).isZero();
        verify(valueOperations, times(1)).get(REDIS_KEY);
    }

    @Test
    @DisplayName("两级都未命中：调用 loader 并把 JSON 信封写入 Redis（带 TTL）")
    void bothLayersMiss_loadsAndWritesBothLayers() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(REDIS_KEY)).thenReturn(null);

        assertThat(cache.getOrLoad(KEY, String.class, TTL, () -> "loaded")).isEqualTo("loaded");

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq(REDIS_KEY), json.capture(), eq(TTL));
        assertThat(json.getValue())
                .contains("\"value\":\"loaded\"")
                .contains("\"nullValue\":false");
        // 回填后第二次直接走本地
        assertThat(cache.getOrLoad(KEY, String.class, TTL, () -> "should-not-run")).isEqualTo("loaded");
    }

    @Test
    @DisplayName("空值缓存：loader 返回 null 时写入 nullTtl，第二次不再执行 loader")
    void nullValue_isCachedWithNullTtlAndLoaderRunsOnce() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(REDIS_KEY)).thenReturn(null);
        AtomicInteger loads = new AtomicInteger();
        Supplier<String> loader = () -> {
            loads.incrementAndGet();
            return null;
        };

        assertThat(cache.getOrLoad(KEY, String.class, TTL, loader)).isNull();
        assertThat(cache.getOrLoad(KEY, String.class, TTL, loader)).isNull();

        assertThat(loads.get()).isEqualTo(1);
        // 空值用 nullTtl（默认 60s），而不是调用方传入的 1min，语义上两者独立
        verify(valueOperations).set(eq(REDIS_KEY), anyString(), eq(Duration.ofSeconds(60)));
    }

    @Test
    @DisplayName("Redis 里是空值信封：直接返回 null，不调用 loader")
    void redisNullEnvelope_returnsNullWithoutLoader() throws Exception {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(REDIS_KEY))
                .thenReturn(envelopeJson(null, clock.millis() + Duration.ofSeconds(60).toMillis()));
        AtomicInteger loads = new AtomicInteger();

        String result = cache.getOrLoad(KEY, String.class, TTL, () -> {
            loads.incrementAndGet();
            return "db";
        });

        assertThat(result).isNull();
        assertThat(loads.get()).isZero();
    }

    @Test
    @DisplayName("JavaType 重载：可以把 Redis 中的 JSON 数组还原成 List")
    void genericJavaType_deserializesListFromRedis() throws Exception {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        JavaType listType = objectMapper.getTypeFactory().constructCollectionType(List.class, String.class);
        long expireAt = clock.millis() + TTL.toMillis();
        when(valueOperations.get(REDIS_KEY))
                .thenReturn("{\"value\":[\"a\",\"b\"],\"nullValue\":false,\"expireAt\":" + expireAt + "}");

        List<String> result = cache.getOrLoad(KEY, listType, TTL, () -> List.of("fallback"));

        assertThat(result).containsExactly("a", "b");
    }

    @Test
    @DisplayName("Redis 读异常：只 warn 并降级到 loader，仍会回填")
    void redisReadFailure_degradesToLoader() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(REDIS_KEY)).thenThrow(new RedisConnectionFailureException("redis down"));

        assertThat(cache.getOrLoad(KEY, String.class, TTL, () -> "from-db")).isEqualTo("from-db");

        verify(valueOperations).set(eq(REDIS_KEY), anyString(), eq(TTL));
    }

    @Test
    @DisplayName("Redis 写异常：保留本地副本并正常返回")
    void redisWriteFailure_keepsLocalCopyAndReturnsValue() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(REDIS_KEY)).thenReturn(null);
        doThrow(new RedisConnectionFailureException("redis down"))
                .when(valueOperations).set(anyString(), anyString(), any(Duration.class));

        assertThat(cache.getOrLoad(KEY, String.class, TTL, () -> "from-db")).isEqualTo("from-db");
        // 本地已写入，Redis 失败不影响本进程命中
        assertThat(cache.getOrLoad(KEY, String.class, TTL, () -> "should-not-run")).isEqualTo("from-db");
    }

    @Test
    @DisplayName("evict：本地与 Redis 一起失效")
    void evict_clearsLocalAndRedis() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(REDIS_KEY)).thenReturn(null);
        AtomicInteger loads = new AtomicInteger();
        Supplier<String> loader = () -> "v" + loads.incrementAndGet();

        cache.getOrLoad(KEY, String.class, TTL, loader);
        cache.evict(KEY);

        verify(redisTemplate).delete(REDIS_KEY);
        assertThat(cache.getOrLoad(KEY, String.class, TTL, loader)).isEqualTo("v2");
        assertThat(loads.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("evictLocal：只清本地，不删 Redis")
    void evictLocal_keepsRedisEntry() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(REDIS_KEY)).thenReturn(null);
        cache.getOrLoad(KEY, String.class, TTL, () -> "v1");
        clearInvocations(redisTemplate, valueOperations);

        cache.evictLocal(KEY);

        verify(redisTemplate, never()).delete(anyString());
    }

    @Test
    @DisplayName("逻辑过期：立即返回旧值，并在同步执行器上刷新出新值")
    void logicallyExpiredValue_returnsStaleAndRefreshes() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(REDIS_KEY)).thenReturn(null);
        AtomicInteger loads = new AtomicInteger();
        Supplier<String> loader = () -> loads.incrementAndGet() == 1 ? "v1" : "v2";

        assertThat(cache.getOrLoad(KEY, String.class, Duration.ofSeconds(10), loader)).isEqualTo("v1");

        clock.advance(Duration.ofSeconds(11));

        // 过期瞬间仍然返回旧值，不阻塞调用方
        assertThat(cache.getOrLoad(KEY, String.class, Duration.ofSeconds(10), loader)).isEqualTo("v1");
        assertThat(loads.get()).isEqualTo(2);
        // 刷新已经写回，下一次读取拿到新值
        assertThat(cache.getOrLoad(KEY, String.class, Duration.ofSeconds(10), loader)).isEqualTo("v2");
        assertThat(loads.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("逻辑过期：刷新确实提交到配置的后台线程池")
    void logicallyExpiredValue_refreshRunsOnConfiguredExecutor() throws Exception {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(REDIS_KEY)).thenReturn(null);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            MultiLevelCache asyncCache =
                    new MultiLevelCache(redisTemplate, meterRegistry, properties, executor, clock);
            AtomicInteger loads = new AtomicInteger();
            CountDownLatch refreshed = new CountDownLatch(1);
            Supplier<String> loader = () -> {
                int current = loads.incrementAndGet();
                if (current > 1) {
                    refreshed.countDown();
                }
                return current == 1 ? "v1" : "v2";
            };

            assertThat(asyncCache.getOrLoad(KEY, String.class, Duration.ofSeconds(10), loader)).isEqualTo("v1");
            clock.advance(Duration.ofSeconds(11));
            assertThat(asyncCache.getOrLoad(KEY, String.class, Duration.ofSeconds(10), loader)).isEqualTo("v1");

            assertThat(refreshed.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(awaitValue(asyncCache, loader, "v2")).isTrue();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("单飞：10 个线程并发未命中，loader 只执行一次")
    void concurrentMisses_executeLoaderOnce() throws Exception {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenReturn(null);
        int threads = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch releaseLoader = new CountDownLatch(1);
        try {
            CountDownLatch loaderStarted = new CountDownLatch(1);
            AtomicInteger loads = new AtomicInteger();
            Supplier<String> slowLoader = () -> {
                loads.incrementAndGet();
                loaderStarted.countDown();
                try {
                    releaseLoader.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return "shared";
            };

            List<Future<String>> futures = new ArrayList<>();
            CyclicBarrier startBarrier = new CyclicBarrier(threads);
            for (int i = 0; i < threads; i++) {
                // 用带 return 的代码块写成 Callable，避免 submit(Runnable) 的重载歧义
                futures.add(executor.submit(() -> {
                    startBarrier.await(2, TimeUnit.SECONDS);
                    return cache.getOrLoad(KEY, String.class, TTL, slowLoader);
                }));
            }
            assertThat(loaderStarted.await(2, TimeUnit.SECONDS)).isTrue();
            // 给其余线程时间进入 inFlight 等待，避免它们在 leader 完成后重复加载
            Thread.sleep(200);
            releaseLoader.countDown();

            for (Future<String> future : futures) {
                assertThat(future.get(5, TimeUnit.SECONDS)).isEqualTo("shared");
            }
            assertThat(loads.get()).isEqualTo(1);
        } finally {
            releaseLoader.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("enabled=false：完全绕过两级缓存")
    void disabledCache_bypassesBothLayers() {
        properties.setEnabled(false);
        AtomicInteger loads = new AtomicInteger();

        assertThat(cache.getOrLoad(KEY, String.class, TTL, () -> "v" + loads.incrementAndGet())).isEqualTo("v1");
        assertThat(cache.getOrLoad(KEY, String.class, TTL, () -> "v" + loads.incrementAndGet())).isEqualTo("v2");

        verifyNoInteractions(redisTemplate);
    }

    @Test
    @DisplayName("指标：local_hit / redis_hit / load 各自计数")
    void metrics_countLocalHitRedisHitAndLoad() throws Exception {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("lm:cache:redis:" + KEY))
                .thenReturn(envelopeJson("cached", clock.millis() + TTL.toMillis()));

        cache.getOrLoad("redis:" + KEY, String.class, TTL, () -> "db");
        cache.getOrLoad("redis:" + KEY, String.class, TTL, () -> "db");
        cache.getOrLoad("miss:" + KEY, String.class, TTL, () -> "loaded");

        assertThat(counter(MultiLevelCache.METRIC_LOCAL_HIT)).isEqualTo(1.0);
        assertThat(counter(MultiLevelCache.METRIC_REDIS_HIT)).isEqualTo(1.0);
        assertThat(counter(MultiLevelCache.METRIC_LOAD)).isEqualTo(1.0);
    }

    /* ---------------- 辅助方法 ---------------- */

    private double counter(String name) {
        return meterRegistry.counter(name).count();
    }

    private String envelopeJson(String value, long expireAt) throws JsonProcessingException {
        return objectMapper.writeValueAsString(new CacheEnvelope(value, value == null, expireAt));
    }

    private boolean awaitValue(MultiLevelCache target, Supplier<String> loader, String expected)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            if (expected.equals(target.getOrLoad(KEY, String.class, Duration.ofSeconds(10), loader))) {
                return true;
            }
            Thread.sleep(10);
        }
        return false;
    }

    /** 可手动推进的时钟，让逻辑过期测试无需真实等待。 */
    private static final class MutableClock extends Clock {

        private final AtomicLong millis;

        private MutableClock(long initialMillis) {
            this.millis = new AtomicLong(initialMillis);
        }

        private void advance(Duration duration) {
            millis.addAndGet(duration.toMillis());
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public long millis() {
            return millis.get();
        }
    }
}
