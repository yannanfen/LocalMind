package com.localmind.trade.seckill;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.seckill.service.SeckillCompensationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TR-36：秒杀补偿的脚本执行、幂等键、返回值语义与失败上抛。
 *
 * <p>约束：补偿必须可重试——失败要抛 {@code INTERNAL}（DLQ 依赖它不 ack），
 * 但已写入的幂等键要被撤销，否则重试会被误判为“已补偿”而永久跳过。
 */
@ExtendWith(MockitoExtension.class)
class SeckillCompensationServiceTest {

    /**
     * 直接挂 logback appender 取日志：{@code OutputCaptureExtension} 依赖控制台 appender 在捕获窗口
     * 内初始化，整包跑测试时 logback 早已按旧 {@code System.out} 绑定，断言会静默拿不到日志。
     */
    private static final Logger SERVICE_LOGGER =
            (Logger) LoggerFactory.getLogger(SeckillCompensationService.class);

    private static final long ACTIVITY_ID = 5000L;
    private static final long USER_ID = 2L;
    private static final String COMPENSATED_KEY = "seckill:compensated:5000:2";
    private static final List<String> KEYS =
            List.of("seckill:stock:5000", "seckill:users:5000");

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private SeckillCompensationService compensationService;

    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void attachLogAppender() {
        logAppender = new ListAppender<>();
        logAppender.start();
        SERVICE_LOGGER.addAppender(logAppender);
    }

    @AfterEach
    void detachLogAppender() {
        SERVICE_LOGGER.detachAppender(logAppender);
    }

    @Test
    void shouldExecuteRollbackScriptWhenFirstCompensation() {
        givenMarkerAcquired(true);
        when(stringRedisTemplate.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(),
                eq(String.valueOf(USER_ID)))).thenReturn(1L);

        compensationService.compensate(ACTIVITY_ID, USER_ID);

        // KEYS[1]=库存、KEYS[2]=用户集合，ARGV[1]=userId，顺序必须与 Lua 一致
        verify(stringRedisTemplate).execute(ArgumentMatchers.<RedisScript<Long>>any(),
                eq(KEYS), eq(String.valueOf(USER_ID)));
        // 首次补偿成功不得撤销幂等键
        verify(stringRedisTemplate, never()).delete(anyString());
    }

    @Test
    void shouldSkipScriptWhenAlreadyCompensated() {
        givenMarkerAcquired(false);

        compensationService.compensate(ACTIVITY_ID, USER_ID);

        // 幂等键已存在：既不能再跑回滚脚本，也不能删键
        verify(stringRedisTemplate, never()).execute(ArgumentMatchers.<RedisScript<Long>>any(),
                anyList(), anyString());
        verify(stringRedisTemplate, never()).delete(anyString());
    }

    @Test
    void shouldStillSucceedAndLogZeroWhenUserMarkerAlreadyGone() {
        givenMarkerAcquired(true);
        when(stringRedisTemplate.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(),
                eq(String.valueOf(USER_ID)))).thenReturn(0L);

        // 脚本返回 0 表示用户标记已被移除过（库存未重复回补），属于幂等成功
        assertThatCode(() -> compensationService.compensate(ACTIVITY_ID, USER_ID))
                .doesNotThrowAnyException();

        // 返回 0 也要留下“补了但没库存可补”的痕迹，便于核对重复补偿
        assertThat(logAppender.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                .contains("restored=0"));
        verify(stringRedisTemplate, never()).delete(anyString());
    }

    @Test
    void shouldWrapScriptFailureAsInternalAndReleaseMarker() {
        givenMarkerAcquired(true);
        when(stringRedisTemplate.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(),
                eq(String.valueOf(USER_ID))))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        assertThatThrownBy(() -> compensationService.compensate(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(ex.getMessage()).isEqualTo("秒杀补偿失败");
                });

        // 脚本没跑成功：必须撤销幂等键，否则 DLQ 重试会被直接跳过
        verify(stringRedisTemplate).delete(COMPENSATED_KEY);
    }

    @Test
    void shouldWrapMarkerFailureAsInternalWithoutDeletingMarker() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(COMPENSATED_KEY, "1", Duration.ofDays(1)))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        assertThatThrownBy(() -> compensationService.compensate(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(ex.getMessage()).isEqualTo("秒杀补偿失败");
                });

        // 幂等键压根没写成功，不应再去删它
        verify(stringRedisTemplate, never()).delete(anyString());
        verify(stringRedisTemplate, never()).execute(ArgumentMatchers.<RedisScript<Long>>any(),
                anyList(), anyString());
    }

    @Test
    void shouldBuildExactCompensationKey() {
        assertThat(compensationService.compensationKey(ACTIVITY_ID, USER_ID))
                .isEqualTo("seckill:compensated:5000:2");
        assertThat(compensationService.compensationKey(1L, 99L))
                .isEqualTo("seckill:compensated:1:99");
    }

    private void givenMarkerAcquired(boolean acquired) {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(COMPENSATED_KEY, "1", Duration.ofDays(1)))
                .thenReturn(acquired);
    }
}
