package com.localmind.ai.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.localmind.ai.config.AiProperties;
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

    @Test
    void resolveBaseUrlShouldPreferEnvironmentVariable() {
        assertThat(ChatClientConfig.resolveBaseUrl(" http://env:8080 ", "http://config:9090"))
                .isEqualTo("http://env:8080");
    }

    @Test
    void resolveBaseUrlShouldFallBackToConfiguredOrDefault() {
        assertThat(ChatClientConfig.resolveBaseUrl(null, "http://config:9090"))
                .isEqualTo("http://config:9090");
        assertThat(ChatClientConfig.resolveBaseUrl("  ", null))
                .isEqualTo(ChatClientConfig.DEFAULT_BASE_URL);
    }

    @Test
    void resolveModelShouldPreferExplicitChatModel() {
        AiProperties properties = new AiProperties();
        properties.getProvider().setModel("provider-model");
        properties.getChat().setModel("deepseek-reasoner");

        assertThat(ChatClientConfig.resolveModel(properties)).isEqualTo("deepseek-reasoner");
    }

    @Test
    void resolveModelShouldFallBackToProviderModel() {
        AiProperties properties = new AiProperties();
        properties.getProvider().setModel("env-model");

        assertThat(ChatClientConfig.resolveModel(properties)).isEqualTo("env-model");
    }
}
