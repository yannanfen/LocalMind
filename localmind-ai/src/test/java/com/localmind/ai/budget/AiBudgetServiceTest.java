package com.localmind.ai.budget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.localmind.ai.chat.mapper.AiUsageMapper;
import com.localmind.ai.chat.usage.TokenUsage;
import com.localmind.ai.config.AiProperties;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * {@link AiBudgetService} 单元测试（VR-03）。
 *
 * <p>不启动 Spring、不连 Redis：累计值读取、阈值判断、429、Redis 异常回源
 * 全部用 Mockito 控制；告警日志通过 Logback {@link ListAppender} 断言。
 */
@ExtendWith(MockitoExtension.class)
class AiBudgetServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private AiUsageMapper usageMapper;

    private AiBudgetService budgetService;

    @BeforeEach
    void setUp() {
        budgetService = new AiBudgetService(redisTemplate, usageMapper, new AiProperties());
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void ensureBudgetShouldAllowWhenBelowWarn() {
        when(valueOperations.get(AiBudgetService.BUDGET_KEY)).thenReturn("100");

        assertThatCode(budgetService::ensureBudget).doesNotThrowAnyException();

        verifyNoInteractions(usageMapper);
    }

    @Test
    void ensureBudgetShouldWarnOnEveryCallBetweenWarnAndLimit() {
        when(valueOperations.get(AiBudgetService.BUDGET_KEY)).thenReturn("850000");
        ListAppender<ILoggingEvent> appender = attachAppender();
        try {
            budgetService.ensureBudget();
            budgetService.ensureBudget();
        } finally {
            detachAppender(appender);
        }

        assertThat(appender.list).hasSize(2);
        assertThat(appender.list).allSatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                    .contains("850000")
                    .contains("800000")
                    .contains("900000");
        });
    }

    @Test
    void ensureBudgetShouldThrow429WhenLimitReached() {
        when(valueOperations.get(AiBudgetService.BUDGET_KEY)).thenReturn("900000");

        Throwable error = catchThrowable(budgetService::ensureBudget);

        assertThat(error).isInstanceOf(BizException.class);
        assertThat(((BizException) error).getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS);
        assertThat(error).hasMessage("AI 预算已用尽，请稍后再试");
    }

    @Test
    void currentTotalTokensShouldFallBackToDatabaseWhenRedisFails() {
        when(valueOperations.get(AiBudgetService.BUDGET_KEY))
                .thenThrow(new IllegalStateException("redis down"));
        when(usageMapper.sumTotalTokens()).thenReturn(1234L);

        assertThat(budgetService.currentTotalTokens()).isEqualTo(1234L);

        verify(usageMapper).sumTotalTokens();
    }

    @Test
    void currentTotalTokensShouldFallBackToDatabaseWhenKeyMissing() {
        when(valueOperations.get(AiBudgetService.BUDGET_KEY)).thenReturn(null);
        when(usageMapper.sumTotalTokens()).thenReturn(42L);

        assertThat(budgetService.currentTotalTokens()).isEqualTo(42L);
    }

    @Test
    void currentTotalTokensShouldFallBackToDatabaseWhenCacheValueInvalid() {
        when(valueOperations.get(AiBudgetService.BUDGET_KEY)).thenReturn("not-a-number");
        when(usageMapper.sumTotalTokens()).thenReturn(7L);

        assertThat(budgetService.currentTotalTokens()).isEqualTo(7L);
    }

    @Test
    void addTokensShouldIncrementRedisAndSetTtlWhenMissing() {
        when(valueOperations.increment(AiBudgetService.BUDGET_KEY, 25L)).thenReturn(1025L);
        when(redisTemplate.getExpire(AiBudgetService.BUDGET_KEY)).thenReturn(-1L);

        budgetService.addTokens(TokenUsage.of(20, 5));

        verify(valueOperations).increment(AiBudgetService.BUDGET_KEY, 25L);
        verify(redisTemplate).expire(AiBudgetService.BUDGET_KEY, Duration.ofDays(1));
    }

    @Test
    void addTokensShouldIgnoreRedisFailure() {
        when(valueOperations.increment(AiBudgetService.BUDGET_KEY, 25L))
                .thenThrow(new IllegalStateException("redis down"));

        assertThatCode(() -> budgetService.addTokens(TokenUsage.of(20, 5)))
                .doesNotThrowAnyException();
    }

    @Test
    void addTokensShouldIgnoreEmptyUsage() {
        budgetService.addTokens(TokenUsage.empty());

        verifyNoInteractions(valueOperations);
    }

    private static ListAppender<ILoggingEvent> attachAppender() {
        Logger logger = (Logger) LoggerFactory.getLogger(AiBudgetService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private static void detachAppender(ListAppender<ILoggingEvent> appender) {
        Logger logger = (Logger) LoggerFactory.getLogger(AiBudgetService.class);
        logger.detachAppender(appender);
        appender.stop();
    }
}
