package com.localmind.trade.seckill;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.job.SeckillReconcileJob;
import com.localmind.trade.seckill.mapper.SeckillActivityMapper;
import com.localmind.trade.seckill.support.SeckillStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-37：秒杀对账任务。覆盖一致不告警、不一致告警+计数、库存 key 缺失跳过、查询异常不外抛。
 */
@ExtendWith(MockitoExtension.class)
class SeckillReconcileJobTest {

    /**
     * 直接挂 logback appender 取日志：{@code OutputCaptureExtension} 依赖控制台 appender 在捕获窗口
     * 内初始化，整包跑测试时 logback 早已按旧 {@code System.out} 绑定，断言会静默拿不到日志。
     */
    private static final Logger SERVICE_LOGGER =
            (Logger) LoggerFactory.getLogger(SeckillReconcileJob.class);

    private static final String MISMATCH_METRIC = "localmind.seckill.reconcile.mismatch";

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, SeckillActivity.class);
    }

    @Mock
    private SeckillActivityMapper seckillActivityMapper;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private SetOperations<String, String> setOperations;

    private SimpleMeterRegistry meterRegistry;

    private SeckillReconcileJob seckillReconcileJob;

    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        seckillReconcileJob = new SeckillReconcileJob(
                seckillActivityMapper, stringRedisTemplate, meterRegistry);
        logAppender = new ListAppender<>();
        logAppender.start();
        SERVICE_LOGGER.addAppender(logAppender);
    }

    @AfterEach
    void detachLogAppender() {
        SERVICE_LOGGER.detachAppender(logAppender);
    }

    @Test
    void shouldNotWarnWhenRemainingPlusAllocatedMatchesStock() {
        givenOnlineActivities(activity(7L, 10));
        givenRedisStock("7", "8");
        givenAllocated("7", 2L);

        seckillReconcileJob.reconcile();

        // 8 + 2 == 10：不变量成立，计数器不应被创建
        assertThat(meterRegistry.find(MISMATCH_METRIC).counter()).isNull();
    }

    @Test
    void shouldWarnAndCountWhenRemainingPlusAllocatedDiffersFromStock() {
        givenOnlineActivities(activity(7L, 10));
        givenRedisStock("7", "7");
        givenAllocated("7", 2L);

        seckillReconcileJob.reconcile();

        // 7 + 2 != 10：告警日志必须带全 expected/remaining/allocated 便于定位
        assertThat(logAppender.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .contains("activityId=7", "expected=10", "remaining=7", "allocated=2"));
        assertThat(meterRegistry.get(MISMATCH_METRIC).counter().count()).isEqualTo(1.0d);
    }

    @Test
    void shouldCountEachMismatchedActivity() {
        givenOnlineActivities(activity(7L, 10), activity(8L, 5));
        givenRedisStock("7", "7");
        givenAllocated("7", 2L);
        givenRedisStock("8", "5");
        givenAllocated("8", 1L);

        seckillReconcileJob.reconcile();

        assertThat(meterRegistry.get(MISMATCH_METRIC).counter().count()).isEqualTo(2.0d);
    }

    @Test
    void shouldSkipActivityWhenStockKeyMissing() {
        givenOnlineActivities(activity(7L, 10));
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("seckill:stock:7")).thenReturn(null);

        seckillReconcileJob.reconcile();

        // 未预热/已过期：既不算不一致，也不必读用户集合
        verify(stringRedisTemplate, never()).opsForSet();
        assertThat(meterRegistry.find(MISMATCH_METRIC).counter()).isNull();
    }

    @Test
    void shouldSwallowQueryFailureWithoutTouchingRedis() {
        when(seckillActivityMapper.selectList(any()))
                .thenThrow(new IllegalStateException("db down"));

        assertThatCode(() -> seckillReconcileJob.reconcile()).doesNotThrowAnyException();

        verifyNoInteractions(stringRedisTemplate);
    }

    @Test
    void shouldKeepCheckingOtherActivitiesWhenOneRedisReadFails() {
        givenOnlineActivities(activity(7L, 10), activity(8L, 5));
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("seckill:stock:7"))
                .thenThrow(new IllegalStateException("redis timeout"));
        when(valueOperations.get("seckill:stock:8")).thenReturn("4");
        when(stringRedisTemplate.opsForSet()).thenReturn(setOperations);
        when(setOperations.size("seckill:users:8")).thenReturn(1L);

        assertThatCode(() -> seckillReconcileJob.reconcile()).doesNotThrowAnyException();

        // 8 号活动 4 + 1 == 5：单个活动读失败不影响同批其它活动
        verify(setOperations).size("seckill:users:8");
        assertThat(meterRegistry.find(MISMATCH_METRIC).counter()).isNull();
    }

    private void givenOnlineActivities(SeckillActivity... activities) {
        when(seckillActivityMapper.selectList(any())).thenReturn(List.of(activities));
    }

    private void givenRedisStock(String activityId, String remaining) {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("seckill:stock:" + activityId)).thenReturn(remaining);
    }

    private void givenAllocated(String activityId, long allocated) {
        when(stringRedisTemplate.opsForSet()).thenReturn(setOperations);
        when(setOperations.size("seckill:users:" + activityId)).thenReturn(allocated);
    }

    private static SeckillActivity activity(long id, int stock) {
        SeckillActivity activity = new SeckillActivity();
        activity.setId(id);
        activity.setShopId(100L);
        activity.setProductId(1000L);
        activity.setStock(stock);
        activity.setStatus(SeckillStatus.ONLINE);
        return activity;
    }
}
