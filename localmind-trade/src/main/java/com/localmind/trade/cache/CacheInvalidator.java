package com.localmind.trade.cache;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.Delayed;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 写后缓存失效（TR-41）：把“数据库已提交”与“缓存已删除”的先后顺序固定下来。
 *
 * <p><b>为什么必须等提交</b>：在事务内直接删缓存，可能出现“缓存已删、事务随后回滚”，
 * 或“缓存已删、并发读又用未提交的旧数据回填”的窗口。这里把删除动作注册到 Spring 的
 * {@link TransactionSynchronization#afterCommit()}，只有提交成功才失效；回滚时缓存保持原样。
 * 没有事务同步时（如定时任务、消息消费）立即失效。
 *
 * <p><b>失败重试</b>：失效动作失败时进入进程内 {@link DelayQueue}，按 1s / 5s / 30s
 * 指数退避重试，最多 3 次；仍失败只记 error，不再阻塞业务线程。重试由单线程守护调度器
 * 每 1s 消费一次，用内部线程而不是 {@code @Scheduled}，避免与业务调度线程池共享配置。
 *
 * <p><b>局限</b>：{@link MultiLevelCache#evict(String)} 自身会吞掉 Redis 删除异常（只 warn，
 * 保证本地层仍然失效），因此真实 Redis 故障不会进入本类的重试队列；重试队列覆盖的是
 * evict 调用本身抛错的情况（例如自定义缓存实现或代理层异常）。需要 Redis 删除也重试时，
 * 应让 MultiLevelCache 暴露严格版本，属于后续增强。
 *
 * <p><b>重试队列是进程内的</b>：多实例部署时每个实例只重试自己的失败；缓存失效本身是幂等的，
 * 重复删除无副作用。
 */
@Component
public class CacheInvalidator {

    /** 默认重试间隔：指数退避的三档。 */
    static final List<Duration> DEFAULT_RETRY_DELAYS =
            List.of(Duration.ofSeconds(1), Duration.ofSeconds(5), Duration.ofSeconds(30));

    /** 重试队列的消费周期。 */
    static final long DEFAULT_POLL_INTERVAL_MILLIS = 1_000L;

    private static final Logger log = LoggerFactory.getLogger(CacheInvalidator.class);

    private final MultiLevelCache multiLevelCache;

    /** 第 n 次重试前的等待时间，长度即最大重试次数。 */
    private final List<Duration> retryDelays;

    private final long pollIntervalMillis;

    private final DelayQueue<RetryEntry> retryQueue = new DelayQueue<>();

    private final ScheduledExecutorService retryScheduler;

    /** 只有第一次入队时才启动调度线程，避免应用启动即创建线程。 */
    private final AtomicBoolean schedulerStarted = new AtomicBoolean(false);

    private final AtomicBoolean closed = new AtomicBoolean(false);

    @Autowired
    public CacheInvalidator(MultiLevelCache multiLevelCache) {
        this(multiLevelCache, DEFAULT_RETRY_DELAYS, DEFAULT_POLL_INTERVAL_MILLIS);
    }

    /** 供单元测试注入可控的重试间隔与消费周期；业务代码不要直接调用。 */
    CacheInvalidator(MultiLevelCache multiLevelCache,
                     List<Duration> retryDelays,
                     long pollIntervalMillis) {
        this.multiLevelCache = Objects.requireNonNull(multiLevelCache, "multiLevelCache 不能为空");
        this.retryDelays = List.copyOf(retryDelays);
        this.pollIntervalMillis = pollIntervalMillis;
        this.retryScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "localmind-cache-invalidator");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 失效一个缓存 key：有事务时在提交后执行，否则立即执行。
     *
     * <p>key 为 {@code null} 或空白时直接忽略：调用方经常从可能为空的业务字段拼 key，
     * 为此抛异常只会把缓存问题升级成业务失败。
     *
     * @param key 业务 key（不含 {@code lm:cache:} 前缀）
     */
    public void invalidate(String key) {
        if (key == null || key.isBlank()) {
            log.debug("忽略空的缓存失效 key");
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    runInvalidate(key);
                }
            });
            log.debug("缓存失效已注册到事务提交后：key={}", key);
            return;
        }
        runInvalidate(key);
    }

    /**
     * 只失效本机缓存，供跨实例广播使用：收到广播的实例清掉自己的 Caffeine 副本，
     * 不需要（也不应该）再删一次 Redis。
     *
     * @param key 业务 key（不含前缀）
     */
    public void invalidateLocal(String key) {
        if (key == null || key.isBlank()) {
            log.debug("忽略空的本地缓存失效 key");
            return;
        }
        multiLevelCache.evictLocal(key);
    }

    /** 应用关闭时停止调度线程；重复调用安全。 */
    @PreDestroy
    public void close() {
        if (closed.compareAndSet(false, true)) {
            retryScheduler.shutdownNow();
        }
    }

    /* ---------------- 失效与重试 ---------------- */

    private void runInvalidate(String key) {
        try {
            multiLevelCache.evict(key);
        } catch (RuntimeException exception) {
            scheduleRetry(key, 0, exception);
        }
    }

    /**
     * 把失败 key 放入重试队列。
     *
     * @param key      业务 key
     * @param attempts 已经失败的次数（首次失败为 0）
     * @param cause    本次失败原因
     */
    private void scheduleRetry(String key, int attempts, RuntimeException cause) {
        if (attempts >= retryDelays.size()) {
            log.error("缓存失效重试 {} 次仍失败，放弃：key={}", retryDelays.size(), key, cause);
            return;
        }
        long delayMillis = Math.max(0L, retryDelays.get(attempts).toMillis());
        long readyAtNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMillis);
        retryQueue.offer(new RetryEntry(key, attempts + 1, readyAtNanos));
        ensureSchedulerStarted();
        log.warn("缓存失效失败，{}ms 后进行第 {} 次重试：key={}", delayMillis, attempts + 1, key, cause);
    }

    private void ensureSchedulerStarted() {
        if (closed.get()) {
            return;
        }
        if (schedulerStarted.compareAndSet(false, true)) {
            retryScheduler.scheduleWithFixedDelay(
                    this::drainRetriesSafely, pollIntervalMillis, pollIntervalMillis, TimeUnit.MILLISECONDS);
        }
    }

    private void drainRetriesSafely() {
        try {
            drainRetries();
        } catch (RuntimeException exception) {
            // 单次消费异常不能让调度线程退出，否则后续失败将永远得不到重试
            log.error("缓存失效重试队列消费异常", exception);
        }
    }

    /**
     * 消费所有已到期的重试项。
     *
     * <p>package-private 供单测同步驱动，避免测试依赖真实时钟；生产路径由调度器调用。
     *
     * @return 本次实际处理的条数
     */
    int drainRetries() {
        int processed = 0;
        RetryEntry entry;
        while ((entry = retryQueue.poll()) != null) {
            processed++;
            try {
                multiLevelCache.evict(entry.key());
            } catch (RuntimeException exception) {
                // entry.attempts 是“已失败次数”，下一次重试下标正好等于它
                scheduleRetry(entry.key(), entry.attempts(), exception);
            }
        }
        return processed;
    }

    /** package-private 供单测断言队列状态。 */
    int pendingRetries() {
        return retryQueue.size();
    }

    /**
     * 待重试项：{@link Delayed} 的到期时间用 {@link System#nanoTime()} 计算，不受系统时钟回拨影响。
     */
    private record RetryEntry(String key, int attempts, long readyAtNanos) implements Delayed {

        @Override
        public long getDelay(TimeUnit unit) {
            return unit.convert(readyAtNanos - System.nanoTime(), TimeUnit.NANOSECONDS);
        }

        @Override
        public int compareTo(Delayed other) {
            if (other == this) {
                return 0;
            }
            return Long.compare(readyAtNanos, ((RetryEntry) other).readyAtNanos);
        }
    }
}
