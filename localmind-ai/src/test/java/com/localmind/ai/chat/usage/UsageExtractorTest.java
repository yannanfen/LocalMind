package com.localmind.ai.chat.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;

/**
 * {@link UsageExtractor} 单元测试（VR-02）。
 *
 * <p>不启动 Spring、不联网：ChatResponse 与其 metadata 用 Mockito 构造，
 * 只验证 usage 提取与字符估算两条路径。
 */
class UsageExtractorTest {

    private final UsageExtractor extractor = new UsageExtractor();

    @Test
    void fromResponseShouldReadRealUsage() {
        ChatResponse response = responseWithUsage(new DefaultUsage(120, 30, 150));

        TokenUsage usage = extractor.fromResponse(response);

        assertThat(usage).isNotNull();
        assertThat(usage.promptTokens()).isEqualTo(120);
        assertThat(usage.completionTokens()).isEqualTo(30);
        assertThat(usage.totalTokens()).isEqualTo(150);
        assertThat(usage.estimated()).isFalse();
    }

    @Test
    void fromResponseShouldReturnNullWhenUsageMissing() {
        ChatResponse response = mock(ChatResponse.class);

        assertThat(extractor.fromResponse(response)).isNull();
        assertThat(extractor.fromResponse(null)).isNull();
    }

    @Test
    void fromResponseShouldIgnoreEmptyUsage() {
        ChatResponse response = responseWithUsage(new DefaultUsage(0, 0, 0));

        assertThat(extractor.fromResponse(response)).isNull();
    }

    @Test
    void fromChunksShouldUseLastChunkWithUsage() {
        ChatResponse textOnly = responseWithUsage(null);
        ChatResponse first = responseWithUsage(new DefaultUsage(10, 2, 12));
        ChatResponse last = responseWithUsage(new DefaultUsage(10, 50, 60));

        TokenUsage usage = extractor.fromChunks(List.of(textOnly, first, last, textOnly));

        assertThat(usage).isNotNull();
        assertThat(usage.totalTokens()).isEqualTo(60);
        assertThat(usage.completionTokens()).isEqualTo(50);
    }

    @Test
    void fromChunksShouldReturnNullWhenNoChunkHasUsage() {
        assertThat(extractor.fromChunks(List.of(responseWithUsage(null)))).isNull();
        assertThat(extractor.fromChunks(List.of())).isNull();
    }

    @Test
    void estimateShouldCountChinesePerCharacterAndEnglishPerFourChars() {
        TokenUsage usage = extractor.estimate("你好", "hello world");

        // 中文 2 字 = 2 token；"hello world" 11 字符按 4 字符向上取整 = 3 token。
        assertThat(usage.promptTokens()).isEqualTo(2);
        assertThat(usage.completionTokens()).isEqualTo(3);
        assertThat(usage.totalTokens()).isEqualTo(5);
        assertThat(usage.estimated()).isTrue();
    }

    @Test
    void estimateShouldMixChineseAndNonChineseText() {
        TokenUsage usage = extractor.estimate("退款 refund", "");

        // 中文 2 字 + 其余 7 字符向上取整 2 token = 4。
        assertThat(usage.promptTokens()).isEqualTo(4);
        assertThat(usage.completionTokens()).isZero();
        assertThat(usage.totalTokens()).isEqualTo(4);
    }

    @Test
    void resolveShouldPreferStreamedUsageOverEstimate() {
        TokenUsage streamed = TokenUsage.of(100, 20);

        TokenUsage resolved = extractor.resolve(streamed, "问题", "回答");

        assertThat(resolved).isSameAs(streamed);
    }

    @Test
    void resolveShouldEstimateWhenStreamedUsageMissing() {
        TokenUsage resolved = extractor.resolve(null, "问题", "回答");

        assertThat(resolved.estimated()).isTrue();
        assertThat(resolved.promptTokens()).isEqualTo(2);
        assertThat(resolved.completionTokens()).isEqualTo(2);
    }

    private static ChatResponse responseWithUsage(DefaultUsage usage) {
        ChatResponseMetadata metadata = mock(ChatResponseMetadata.class);
        when(metadata.getUsage()).thenReturn(usage);
        ChatResponse response = mock(ChatResponse.class);
        when(response.getMetadata()).thenReturn(metadata);
        return response;
    }
}
