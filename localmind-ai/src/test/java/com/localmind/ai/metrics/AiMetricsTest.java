package com.localmind.ai.metrics;

import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.TimeUnit;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AiMetrics} 单元测试（AI-35）。
 *
 * <p>用 {@link SimpleMeterRegistry} 断言计数器、TTFT 计时器与工具调用结果标签；
 * 不启动 Spring，不依赖 Prometheus 注册表。
 */
class AiMetricsTest {

    private SimpleMeterRegistry registry;
    private AiMetrics metrics;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        metrics = new AiMetrics(registry);
    }

    @Test
    void countsChatRequestsAndTokens() {
        metrics.recordChatRequest();
        metrics.recordChatRequest();
        metrics.recordTokens(120);
        metrics.recordTokens(0);
        metrics.recordTokens(-5);

        assertThat(registry.get(AiMetrics.CHAT_REQUESTS).counter().count()).isEqualTo(2.0d);
        assertThat(registry.get(AiMetrics.CHAT_TOKENS).counter().count()).isEqualTo(120.0d);
    }

    @Test
    void recordsFirstTokenLatency() {
        metrics.recordFirstToken(2_000_000L);
        metrics.recordFirstToken(-1L);

        Timer timer = registry.get(AiMetrics.CHAT_FIRST_TOKEN).timer();
        assertThat(timer.count()).isEqualTo(1);
        assertThat(timer.totalTime(TimeUnit.MILLISECONDS))
                .isCloseTo(2.0d, Offset.offset(0.001d));
    }

    @Test
    void countsToolCallsByOutcome() {
        metrics.recordToolCall(true);
        metrics.recordToolCall(true);
        metrics.recordToolCall(false);

        assertThat(registry.get(AiMetrics.TOOL_CALLS).tag(AiMetrics.TAG_SUCCESS, "true")
                .counter().count()).isEqualTo(2.0d);
        assertThat(registry.get(AiMetrics.TOOL_CALLS).tag(AiMetrics.TAG_SUCCESS, "false")
                .counter().count()).isEqualTo(1.0d);
    }

    @Test
    void nullRegistryDegradesToNoOp() {
        AiMetrics noop = new AiMetrics(null);

        noop.recordChatRequest();
        noop.recordTokens(10);
        noop.recordFirstToken(1L);
        noop.recordToolCall(true);
        noop.recordToolCall(false);
    }
}
