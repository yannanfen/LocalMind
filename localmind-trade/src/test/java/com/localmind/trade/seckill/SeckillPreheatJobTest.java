package com.localmind.trade.seckill;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.job.SeckillPreheatJob;
import com.localmind.trade.seckill.mapper.SeckillActivityMapper;
import com.localmind.trade.seckill.support.SeckillStatus;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-33：秒杀预热任务。覆盖窗口内写库存+清用户集合、已预热跳过、无活动零交互、DB 异常不外抛。
 */
@ExtendWith(MockitoExtension.class)
class SeckillPreheatJobTest {

    private static final long ACTIVITY_ID = 7L;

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

    @InjectMocks
    private SeckillPreheatJob seckillPreheatJob;

    @Test
    @SuppressWarnings("unchecked")
    void shouldWriteStockClearUsersAndQueryOnlyNextFiveMinutes() {
        when(seckillActivityMapper.selectList(any())).thenReturn(List.of(activity(12)));
        when(stringRedisTemplate.hasKey("seckill:stock:7")).thenReturn(false);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        seckillPreheatJob.preheat();

        verify(valueOperations).set("seckill:stock:7", "12");
        verify(stringRedisTemplate).delete("seckill:users:7");

        ArgumentCaptor<LambdaQueryWrapper<SeckillActivity>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(seckillActivityMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment().toLowerCase();
        assertThat(sql).contains("status", "start_at");

        Map<String, Object> params = captor.getValue().getParamNameValuePairs();
        assertThat(params.values()).contains(SeckillStatus.ONLINE);

        // 窗口为 [now, now+5min]：两个时间参数相差正好 5 分钟
        List<LocalDateTime> window = params.values().stream()
                .filter(LocalDateTime.class::isInstance)
                .map(LocalDateTime.class::cast)
                .toList();
        assertThat(window).hasSize(2);
        LocalDateTime earliest = window.stream().min(LocalDateTime::compareTo).orElseThrow();
        LocalDateTime latest = window.stream().max(LocalDateTime::compareTo).orElseThrow();
        assertThat(Duration.between(earliest, latest)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void shouldSkipActivityAlreadyPreheated() {
        when(seckillActivityMapper.selectList(any())).thenReturn(List.of(activity(12)));
        when(stringRedisTemplate.hasKey("seckill:stock:7")).thenReturn(true);

        seckillPreheatJob.preheat();

        // 库存 key 已存在：不得覆盖库存，也不得清空用户集合
        verify(stringRedisTemplate, never()).opsForValue();
        verify(stringRedisTemplate, never()).delete(anyString());
    }

    @Test
    void shouldNotTouchRedisWhenNoActivityInWindow() {
        when(seckillActivityMapper.selectList(any())).thenReturn(List.of());

        seckillPreheatJob.preheat();

        verifyNoInteractions(stringRedisTemplate);
    }

    @Test
    void shouldSwallowDatabaseFailureWithoutTouchingRedis() {
        when(seckillActivityMapper.selectList(any()))
                .thenThrow(new IllegalStateException("db down"));

        assertThatCode(() -> seckillPreheatJob.preheat()).doesNotThrowAnyException();

        verifyNoInteractions(stringRedisTemplate);
    }

    private static SeckillActivity activity(int stock) {
        SeckillActivity activity = new SeckillActivity();
        activity.setId(ACTIVITY_ID);
        activity.setShopId(100L);
        activity.setProductId(1000L);
        activity.setStock(stock);
        activity.setStartAt(LocalDateTime.now().plusMinutes(2));
        activity.setEndAt(LocalDateTime.now().plusHours(1));
        activity.setStatus(SeckillStatus.ONLINE);
        return activity;
    }
}
