package com.localmind.trade.seckill.job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.entity.SeckillOrder;
import com.localmind.trade.seckill.mapper.SeckillActivityMapper;
import com.localmind.trade.seckill.mapper.SeckillOrderMapper;
import com.localmind.trade.seckill.support.SeckillStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * TR-37 的 DB 口径单测：Redis 剩余 + 有效秒杀订单数 &lt;= 活动库存。
 */
class SeckillReconcileDbCheckTest {

    private SeckillActivityMapper activityMapper;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private SetOperations<String, String> setOps;
    private SeckillOrderMapper orderMapper;
    private SimpleMeterRegistry meters;
    private SeckillReconcileJob job;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        assistant.setCurrentNamespace("com.localmind.trade.seckill.mapper.SeckillOrderMapper");
        TableInfoHelper.initTableInfo(assistant, SeckillOrder.class);
        MapperBuilderAssistant activityAssistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        activityAssistant.setCurrentNamespace("com.localmind.trade.seckill.mapper.SeckillActivityMapper");
        TableInfoHelper.initTableInfo(activityAssistant, SeckillActivity.class);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        activityMapper = mock(SeckillActivityMapper.class);
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        setOps = mock(SetOperations.class);
        orderMapper = mock(SeckillOrderMapper.class);
        meters = new SimpleMeterRegistry();
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForSet()).thenReturn(setOps);

        SeckillActivity activity = new SeckillActivity();
        activity.setId(3001L);
        activity.setStock(10);
        activity.setStatus(SeckillStatus.ONLINE);
        when(activityMapper.selectList(any())).thenReturn(List.of(activity));
        when(valueOps.get("seckill:stock:3001")).thenReturn("3");
        when(setOps.size("seckill:users:3001")).thenReturn(7L);
        job = new SeckillReconcileJob(activityMapper, redis, meters, orderMapper);
    }

    @Test
    void dbOrdersWithinStockIsNotMismatch() {
        when(orderMapper.selectCount(any())).thenReturn(7L);

        job.reconcile();

        assertEquals(0.0, meters.counter(SeckillReconcileJob.MISMATCH_METRIC).count());
    }

    @Test
    void dbOrdersExceedingStockIsOversell() {
        when(orderMapper.selectCount(any())).thenReturn(8L);

        job.reconcile();

        assertEquals(1.0, meters.counter(SeckillReconcileJob.MISMATCH_METRIC).count());
    }

    @Test
    void dbQueryFailureDoesNotBreakReconcile() {
        when(orderMapper.selectCount(any())).thenThrow(new IllegalStateException("db down"));

        job.reconcile();

        assertEquals(0.0, meters.counter(SeckillReconcileJob.MISMATCH_METRIC).count());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dbQueryCountsOnlyCreatedAndPaidOrders() {
        when(orderMapper.selectCount(any())).thenReturn(0L);

        job.reconcile();

        ArgumentCaptor<Wrapper<SeckillOrder>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(orderMapper).selectCount(captor.capture());
        AbstractWrapper<SeckillOrder, ?, ?> wrapper =
                (AbstractWrapper<SeckillOrder, ?, ?>) captor.getValue();
        String sql = wrapper.getSqlSegment();
        assertTrue(sql.contains("activity_id"), sql);
        assertTrue(sql.contains("status IN"), sql);
        assertEquals(2, wrapper.getParamNameValuePairs().values().stream()
                .filter(v -> "CREATED".equals(v) || "PAID".equals(v)).count());
    }
}
