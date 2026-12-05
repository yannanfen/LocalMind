package com.localmind.ai.chat;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * {@link ChatClientConfig} 密钥解析测试（AI-25/AI-26）。
 *
 * <p>只验证纯函数式的解析优先级，不构造 Spring 上下文，也不访问网络。
 */
class ChatClientConfigTest {

    @Test
    void resolveApiKeyShouldPreferEnvironmentVariable() {
        assertThat(ChatClientConfig.resolveApiKey("env-key", "config-key"))
                .isEqualTo("env-key");
    }

    @Test
    void resolveApiKeyShouldFallBackToConfiguredValue() {
        assertThat(ChatClientConfig.resolveApiKey(null, "config-key"))
                .isEqualTo("config-key");
        assertThat(ChatClientConfig.resolveApiKey("  ", "config-key"))
                .isEqualTo("config-key");
    }

    @Test
    void resolveApiKeyShouldUsePlaceholderWhenBothMissing() {
        assertThat(ChatClientConfig.resolveApiKey(null, null))
                .isEqualTo(ChatClientConfig.MISSING_API_KEY);
        assertThat(ChatClientConfig.resolveApiKey("", ""))
                .isEqualTo(ChatClientConfig.MISSING_API_KEY);
    }

    @Test
    void resolveApiKeyShouldTrimValues() {
        assertThat(ChatClientConfig.resolveApiKey(" env-key ", null))
                .isEqualTo("env-key");
        assertThat(ChatClientConfig.resolveApiKey(null, " config-key "))
                .isEqualTo("config-key");
    }
}
