package com.localmind.trade.cache;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.timeout;

/**
 * {@link CacheInvalidator} 单元测试：纯 Mockito，不启动 Spring 上下文。
 *
 * <p>重试用例用零间隔构造器 + {@link CacheInvalidator#drainRetries()} 同步驱动，
 * 不依赖 sleep；事务用例直接操作 {@link TransactionSynchronizationManager}，
 * 通过手动调用 {@code afterCommit}/{@code afterCompletion} 模拟提交与回滚。
 */
@ExtendWith(MockitoExtension.class)
class CacheInvalidatorTest {

    private static final String KEY = "product:detail:1001";

    @Mock
    private MultiLevelCache multiLevelCache;

    private CacheInvalidator invalidator;

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        if (invalidator != null) {
            invalidator.close();
        }
    }

    @Test
    @DisplayName("无事务：立即失效")
    void shouldInvalidateImmediatelyWithoutTransaction() {
        invalidator = newInvalidator();

        invalidator.invalidate(KEY);

        verify(multiLevelCache).evict(KEY);
    }

    @Test
    @DisplayName("有事务：提交后才失效，提交前不动缓存")
    void shouldInvalidateOnlyAfterCommit() {
        invalidator = newInvalidator();
        TransactionSynchronizationManager.initSynchronization();

        invalidator.invalidate(KEY);

        verify(multiLevelCache, never()).evict(KEY);
        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
        assertThat(synchronizations).hasSize(1);

        synchronizations.forEach(TransactionSynchronization::afterCommit);

        verify(multiLevelCache).evict(KEY);
    }

    @Test
    @DisplayName("事务回滚：不失效")
    void shouldNotInvalidateOnRollback() {
        invalidator = newInvalidator();
        TransactionSynchronizationManager.initSynchronization();

        invalidator.invalidate(KEY);
        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
        synchronizations.forEach(synchronization ->
                synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verify(multiLevelCache, never()).evict(KEY);
    }

    @Test
    @DisplayName("失效失败：进入重试队列，下一次重试成功")
    void shouldRetryAndSucceed() {
        invalidator = newInvalidator();
        doThrow(new IllegalStateException("redis down"))
                .doNothing()
                .when(multiLevelCache).evict(KEY);

        invalidator.invalidate(KEY);

        assertThat(invalidator.pendingRetries()).isEqualTo(1);
        assertThat(invalidator.drainRetries()).isEqualTo(1);
        verify(multiLevelCache, times(2)).evict(KEY);
        assertThat(invalidator.pendingRetries()).isZero();
    }

    @Test
    @DisplayName("失效持续失败：最多重试 3 次后放弃")
    void shouldGiveUpAfterThreeRetries() {
        invalidator = newInvalidator();
        doThrow(new IllegalStateException("redis down")).when(multiLevelCache).evict(KEY);

        invalidator.invalidate(KEY);
        // 零间隔下，一次 drain 会连续消费所有已到期项：第 2/3/4 次调用分别是三次重试
        assertThat(invalidator.drainRetries()).isEqualTo(3);

        verify(multiLevelCache, times(4)).evict(KEY);
        assertThat(invalidator.pendingRetries()).isZero();
    }

    @Test
    @DisplayName("空 key：忽略，不触碰缓存")
    void shouldIgnoreNullAndBlankKey() {
        invalidator = newInvalidator();

        invalidator.invalidate(null);
        invalidator.invalidate("   ");

        verifyNoInteractions(multiLevelCache);
    }

    @Test
    @DisplayName("本地失效：只清本地，不删 Redis")
    void invalidateLocalShouldOnlyEvictLocal() {
        invalidator = newInvalidator();

        invalidator.invalidateLocal(KEY);

        verify(multiLevelCache).evictLocal(KEY);
        verify(multiLevelCache, never()).evict(KEY);
    }

    @Test
    @DisplayName("调度器：失败后无需手动 drain 也会自动重试")
    void schedulerShouldRetryAutomatically() {
        invalidator = new CacheInvalidator(
                multiLevelCache, List.of(Duration.ZERO, Duration.ZERO, Duration.ZERO), 20L);
        doThrow(new IllegalStateException("redis down"))
                .doNothing()
                .when(multiLevelCache).evict(KEY);

        invalidator.invalidate(KEY);

        verify(multiLevelCache, timeout(2_000).times(2)).evict(KEY);
        assertThat(invalidator.pendingRetries()).isZero();
    }

    private CacheInvalidator newInvalidator() {
        // 零退避让重试在 drainRetries() 内同步完成，测试不需要等待
        return new CacheInvalidator(
                multiLevelCache, List.of(Duration.ZERO, Duration.ZERO, Duration.ZERO), 60_000L);
    }
}
