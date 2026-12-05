package com.localmind.trade.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

/**
 * 两级缓存：Caffeine 本地层 + Redis 共享层（TR-39），逻辑过期 + 空值缓存（TR-40）。
 *
 * <p><b>读取顺序</b>：本地 → Redis（命中回填本地）→ loader（回填两级）。本地命中不产生任何
 * Redis 往返，因此热点商品/店铺详情的读放大只发生在单个进程内。
 *
 * <p><b>逻辑过期</b>：{@link CacheEnvelope#getExpireAt()} 到点后不再直接回源，而是立即返回旧值，
 * 同时向后台上报一次单飞刷新（stale-while-revalidate）。这样缓存击穿时只有一个线程真正查库，
 * 其余请求拿到的是略旧但可用的数据，避免了“过期瞬间全部阻塞”。
 *
 * <p><b>单飞</b>：{@code inFlight} 用 {@code putIfAbsent} 保证同一 key 同时只有一个线程执行 loader，
 * 其余线程 {@code join} 同一个 future 后共享结果；leader 无论成功失败都在 finally 移除占位，
 * 失败会原样传播给等待者，不会把异常缓存成"null 值"。
 *
 * <p><b>降级</b>：Redis 读写/序列化异常只记 warn，本地层继续工作，读路径回源 loader；
 * 本地写永远先于 Redis 写，所以 Redis 故障不会影响本进程的缓存效果。指标
 * （{@value #METRIC_LOCAL_HIT}/{@value #METRIC_REDIS_HIT}/{@value #METRIC_LOAD}）在
 * {@link MeterRegistry} 为空时整体跳过，方便单测或非 Spring 场景直接 new。
 *
 * <p><b>注意</b>：异步刷新执行的是调用方传入的 loader，loader 必须是纯查询、不依赖请求上下文
 * （如 ThreadLocal 中的登录态），否则刷新线程拿不到上下文。
 */
@Component
public class MultiLevelCache {

    /** 本地命中计数。 */
    static final String METRIC_LOCAL_HIT = "localmind.cache.local.hit";

    /** Redis 命中计数。 */
    static final String METRIC_REDIS_HIT = "localmind.cache.redis.hit";

    /** 真正执行 loader 的次数（含异步刷新）。 */
    static final String METRIC_LOAD = "localmind.cache.load";

    private static final Logger log = LoggerFactory.getLogger(MultiLevelCache.class);

    /**
     * 内部序列化器：{@code findAndAddModules()} 自动发现 JSR-310 等已注册模块，
     * 使 LocalDateTime 等字段可以随业务对象一起缓存。刻意不注入容器里的 ObjectMapper，
     * 避免不同模块的自定义序列化配置影响缓存 key/值的稳定性。
     *
     * <p>忽略未知属性是为了滚动发布：新实例写入了 {@link CacheEnvelope} 的新字段时，
     * 旧实例读到应降级为未命中而不是直接抛错。
     */
    private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder()
            .findAndAddModules()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .build();

    private final StringRedisTemplate stringRedisTemplate;

    private final MeterRegistry meterRegistry;

    private final CacheProperties properties;

    private final Cache<String, CacheEnvelope> localCache;

    /** 同一 key 的进行中加载；值为 loader 的原始结果，等待者直接复用，避免重复回源。 */
    private final ConcurrentHashMap<String, CompletableFuture<Object>> inFlight = new ConcurrentHashMap<>();

    private final Executor refreshExecutor;

    private final Clock clock;

    @Autowired
    public MultiLevelCache(StringRedisTemplate stringRedisTemplate,
                           MeterRegistry meterRegistry,
                           CacheProperties properties) {
        this(stringRedisTemplate, meterRegistry, properties, defaultRefreshExecutor(), Clock.systemUTC());
    }

    /** 供单元测试注入可控的刷新线程池与时钟；业务代码不要直接调用。 */
    MultiLevelCache(StringRedisTemplate stringRedisTemplate,
                    MeterRegistry meterRegistry,
                    CacheProperties properties,
                    Executor refreshExecutor,
                    Clock clock) {
        this.stringRedisTemplate = Objects.requireNonNull(stringRedisTemplate, "stringRedisTemplate 不能为空");
        this.meterRegistry = meterRegistry;
        this.properties = Objects.requireNonNull(properties, "cacheProperties 不能为空");
        this.refreshExecutor = Objects.requireNonNull(refreshExecutor, "refreshExecutor 不能为空");
        this.clock = Objects.requireNonNull(clock, "clock 不能为空");
        this.localCache = Caffeine.newBuilder()
                .maximumSize(properties.getLocalMaxSize())
                .expireAfterWrite(properties.getLocalTtl())
                .build();
    }

    /**
     * 读取缓存，未命中则执行 loader 并回填两级。
     *
     * @param key    业务 key（不含前缀），本地层直接使用，Redis 层自动拼 {@code keyPrefix}
     * @param type   值类型，用于 Redis 反序列化
     * @param ttl    逻辑过期时间；为 {@code null} 时使用 {@link CacheProperties#getRedisTtl()}
     * @param loader 回源逻辑，返回 {@code null} 时按空值缓存处理
     */
    public <T> T getOrLoad(String key, Class<T> type, Duration ttl, Supplier<T> loader) {
        Objects.requireNonNull(type, "缓存值类型不能为空");
        return getOrLoadInternal(key, OBJECT_MAPPER.getTypeFactory().constructType(type), ttl, loader);
    }

    /**
     * 读取缓存，支持 {@code List<Product>} 这类泛型值。
     *
     * @param type Jackson 的 {@link JavaType}，例如
     *             {@code mapper.getTypeFactory().constructCollectionType(List.class, Product.class)}
     */
    public <T> T getOrLoad(String key, JavaType type, Duration ttl, Supplier<T> loader) {
        return getOrLoadInternal(key, type, ttl, loader);
    }

    /** 同时失效本地与 Redis，用于写后失效。Redis 删除失败只记 warn，本地仍会失效。 */
    public void evict(String key) {
        localCache.invalidate(key);
        try {
            stringRedisTemplate.delete(redisKey(key));
        } catch (RuntimeException exception) {
            log.warn("多级缓存删除 Redis 失败，本地已失效：key={}", key, exception);
        }
    }

    /** 只失效本地，用于“本机看到旧值但 Redis 仍可用”的场景（如本进程刚写完 DB）。 */
    public void evictLocal(String key) {
        localCache.invalidate(key);
    }

    /* ---------------- 读路径 ---------------- */

    private <T> T getOrLoadInternal(String key, JavaType valueType, Duration ttl, Supplier<T> loader) {
        Objects.requireNonNull(key, "缓存 key 不能为空");
        Objects.requireNonNull(valueType, "缓存值类型不能为空");
        Objects.requireNonNull(loader, "缓存 loader 不能为空");
        if (!properties.isEnabled()) {
            return loader.get();
        }

        CacheEnvelope localEnvelope = localCache.getIfPresent(key);
        if (localEnvelope != null) {
            Extracted<T> extracted = extractSafely(key, localEnvelope, valueType);
            if (extracted != null) {
                record(METRIC_LOCAL_HIT);
                if (!localEnvelope.isLogicallyExpired(clock.millis())) {
                    return extracted.value();
                }
                // 逻辑过期：先返回旧值，再后台单飞刷新，调用方不会被 DB 阻塞
                refreshAsync(key, ttl, loader);
                return extracted.value();
            }
            // 值无法转换成目标类型（如字段改名），丢掉本地副本按未命中处理
            localCache.invalidate(key);
        }

        CacheEnvelope remoteEnvelope = readRedis(key);
        if (remoteEnvelope != null) {
            Extracted<T> extracted = extractSafely(key, remoteEnvelope, valueType);
            if (extracted != null) {
                localCache.put(key, remoteEnvelope);
                record(METRIC_REDIS_HIT);
                if (!remoteEnvelope.isLogicallyExpired(clock.millis())) {
                    return extracted.value();
                }
                refreshAsync(key, ttl, loader);
                return extracted.value();
            }
        }

        return loadSingleFlight(key, ttl, loader);
    }

    /**
     * 单飞加载：同一 key 只有一个线程执行 loader，其余线程等待并共享结果。
     *
     * <p>成功、失败都会在 finally 移除占位：失败不移除会让后续请求一直拿到异常；
     * 成功不移除则会让后续请求继续 join 一个已完成 future，看不出问题但会白占内存。
     */
    private <T> T loadSingleFlight(String key, Duration ttl, Supplier<T> loader) {
        CompletableFuture<Object> mine = new CompletableFuture<>();
        CompletableFuture<Object> running = inFlight.putIfAbsent(key, mine);
        if (running != null) {
            return awaitInFlight(key, running);
        }
        try {
            record(METRIC_LOAD);
            T value = loader.get();
            writeBothLayers(key, value, ttl);
            mine.complete(value);
            return value;
        } catch (Throwable failure) {
            mine.completeExceptionally(failure);
            throw asRuntime(key, failure);
        } finally {
            inFlight.remove(key, mine);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T awaitInFlight(String key, CompletableFuture<Object> running) {
        try {
            // leader 直接回传 loader 的原始对象，泛型在运行时已擦除，强转是安全的
            return (T) running.join();
        } catch (CompletionException exception) {
            throw asRuntime(key, exception.getCause() == null ? exception : exception.getCause());
        } catch (CancellationException exception) {
            throw new IllegalStateException("缓存加载被取消：key=" + key, exception);
        }
    }

    /**
     * 提交异步刷新；刷新线程池已满或已关闭时只记日志，不影响本次读请求。
     *
     * <p>先看 {@code inFlight} 是为了在绝大多数情况下避免向线程池投递无用任务；
     * 真正的去重仍由 {@link #loadSingleFlight} 的 {@code putIfAbsent} 保证。
     */
    private <T> void refreshAsync(String key, Duration ttl, Supplier<T> loader) {
        if (inFlight.containsKey(key)) {
            return;
        }
        try {
            refreshExecutor.execute(() -> {
                try {
                    loadSingleFlight(key, ttl, loader);
                } catch (RuntimeException exception) {
                    log.warn("多级缓存异步刷新失败，继续使用旧值：key={}", key, exception);
                }
            });
        } catch (RejectedExecutionException exception) {
            log.warn("多级缓存异步刷新任务被拒绝，继续使用旧值：key={}", key, exception);
        }
    }

    private CacheEnvelope readRedis(String key) {
        try {
            String json = stringRedisTemplate.opsForValue().get(redisKey(key));
            if (json == null || json.isBlank()) {
                return null;
            }
            return OBJECT_MAPPER.readValue(json, CacheEnvelope.class);
        } catch (JsonProcessingException exception) {
            // 旧版本结构或人工写入的脏数据：按未命中处理，下一次回填会覆盖
            log.warn("多级缓存反序列化失败，按未命中处理：key={}", key, exception);
            return null;
        } catch (RuntimeException exception) {
            log.warn("多级缓存读取 Redis 失败，降级到 loader：key={}", key, exception);
            return null;
        }
    }

    /* ---------------- 写路径 ---------------- */

    private void writeBothLayers(String key, Object value, Duration ttl) {
        Duration effectiveTtl = effectiveTtl(value, ttl);
        long expireAt = clock.millis() + effectiveTtl.toMillis();
        CacheEnvelope envelope = new CacheEnvelope(value, value == null, expireAt);
        // 本地先写：即使下面 Redis 失败，本进程也已经能命中
        localCache.put(key, envelope);
        try {
            String json = OBJECT_MAPPER.writeValueAsString(envelope);
            stringRedisTemplate.opsForValue().set(redisKey(key), json, redisPhysicalTtl(effectiveTtl));
        } catch (JsonProcessingException exception) {
            log.warn("多级缓存序列化失败，仅保留本地副本：key={}", key, exception);
        } catch (RuntimeException exception) {
            log.warn("多级缓存写入 Redis 失败，仅保留本地副本：key={}", key, exception);
        }
    }

    private Duration effectiveTtl(Object value, Duration ttl) {
        if (value == null) {
            return properties.getNullTtl();
        }
        return ttl == null ? properties.getRedisTtl() : ttl;
    }

    /** Redis 不接受非正的 PX，逻辑已过期的值给 1ms 物理 TTL，让它尽快自然消失。 */
    private static Duration redisPhysicalTtl(Duration effectiveTtl) {
        return effectiveTtl.isNegative() || effectiveTtl.isZero() ? Duration.ofMillis(1) : effectiveTtl;
    }

    /* ---------------- 工具 ---------------- */

    private <T> Extracted<T> extractSafely(String key, CacheEnvelope envelope, JavaType valueType) {
        try {
            return new Extracted<>(extract(envelope, valueType));
        } catch (RuntimeException exception) {
            log.warn("多级缓存值转换失败，按未命中处理：key={}", key, exception);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T extract(CacheEnvelope envelope, JavaType valueType) {
        if (envelope.isNullValue() || envelope.getValue() == null) {
            return null;
        }
        return (T) OBJECT_MAPPER.convertValue(envelope.getValue(), valueType);
    }

    private void record(String metricName) {
        if (meterRegistry == null) {
            return;
        }
        try {
            Counter counter = meterRegistry.counter(metricName);
            if (counter != null) {
                counter.increment();
            }
        } catch (RuntimeException exception) {
            log.debug("多级缓存指标记录失败，忽略：metric={}", metricName, exception);
        }
    }

    private String redisKey(String key) {
        return properties.getKeyPrefix() + key;
    }

    private static RuntimeException asRuntime(String key, Throwable failure) {
        if (failure instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        return new IllegalStateException("缓存加载失败：key=" + key, failure);
    }

    /** 守护线程池：缓存刷新不应阻止 JVM 退出，单线程足以串行化刷新任务。 */
    private static Executor defaultRefreshExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "localmind-cache-refresh");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** 包装“成功取到 null”与“提取失败”两种情况，避免用 null 表达三种语义。 */
    private record Extracted<T>(T value) {
    }
}
