package com.localmind.ai.chat;

import com.localmind.ai.config.AiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * 对话模型客户端配置（AI-25）。
 *
 * <p>DeepSeek 走 OpenAI 兼容协议，因此复用 Spring AI 的 {@link OpenAiApi} 与
 * {@link OpenAiChatModel}；连接参数只取 {@code localmind.ai.provider}，与
 * {@code spring.ai.openai}（SiliconFlow，仅用于 embedding）互不干扰。
 *
 * <p>密钥解析优先级：环境变量 {@value #API_KEY_ENV} → {@code AiProperties} →
 * 占位串 {@value #MISSING_API_KEY}。最后一级保证未配置密钥时应用也能启动，
 * 只有真正发起对话时才会收到服务端的 401，而不是在启动期抛异常。
 *
 * <p>Bean 的返回类型声明为 {@link OpenAiChatModel} 而不是 {@code ChatModel}，
 * 这样 Spring AI 的自动配置会因 {@code @ConditionalOnMissingBean(OpenAiChatModel.class)}
 * 退让，避免创建第二个同类型客户端；注入点仍可按 {@code ChatModel} 使用。
 */
@Configuration
public class ChatClientConfig {

    /** 读取 DeepSeek 密钥的环境变量名。 */
    public static final String API_KEY_ENV = "DEEPSEEK_API_KEY";

    /** 读取 DeepSeek 服务地址的环境变量名。 */
    public static final String BASE_URL_ENV = "DEEPSEEK_BASE_URL";

    /** 未配置密钥时的占位串，确保启动期不抛异常。 */
    public static final String MISSING_API_KEY = "localmind-missing-key";

    /** 配置缺失时的兜底地址。 */
    public static final String DEFAULT_BASE_URL = "https://api.deepseek.com";

    /** 配置缺失时的兜底模型。 */
    public static final String DEFAULT_MODEL = "deepseek-chat";

    private static final Logger log = LoggerFactory.getLogger(ChatClientConfig.class);

    /**
     * 使用 JDK 系统 DNS 的 WebClient。
     *
     * <p>Reactor Netty 默认走自带的 DNS 解析器；在部分 Windows 网络上，内网 DNS
     * 对 A/AAAA 查询会 5 秒超时（而系统解析与 curl 正常），导致真实对话只能报
     * “AI 服务暂时不可用”。这里改用 {@link JdkClientHttpConnector}，由 JDK
     * {@link HttpClient} 走系统解析，并显式设置 10 秒建连超时，避免 TCP 阶段无限等待。
     */
    private static final WebClient.Builder WEB_CLIENT_WITH_SYSTEM_DNS = WebClient.builder()
            .clientConnector(new JdkClientHttpConnector(
                    HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()));

    /**
     * 构造 DeepSeek 对话模型。
     *
     * @param properties AI 域配置，{@code provider} 为空时全部使用兜底值
     * @return 对话模型，标记为 {@code @Primary} 保证业务注入到的是 DeepSeek 客户端
     */
    @Bean
    @Primary
    public OpenAiChatModel chatModel(AiProperties properties) {
        AiProperties.Provider provider = properties == null ? null : properties.getProvider();
        AiProperties.Chat chat = properties == null ? null : properties.getChat();
        String baseUrl = resolveBaseUrl(
                System.getenv(BASE_URL_ENV), provider == null ? null : provider.getBaseUrl());
        String model = resolveModel(properties);
        String apiKey = resolveApiKey(
                System.getenv(API_KEY_ENV), provider == null ? null : provider.getApiKey());

        if (MISSING_API_KEY.equals(apiKey)) {
            // 只提示一次配置缺失，不阻断启动；真实调用会由服务端返回鉴权失败。
            log.warn("未配置 {}，AI 调用将失败", API_KEY_ENV);
        }
        // 只打印模型与服务地址，密钥永不进入日志。
        log.info("DeepSeek 对话配置: model={}, baseUrl={}", model, baseUrl);

        OpenAiApi openAiApi = OpenAiApi.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .webClientBuilder(WEB_CLIENT_WITH_SYSTEM_DNS)
                .build();
        Double temperature = chat == null || chat.getTemperature() == null
                ? 0.3 : chat.getTemperature();
        Integer maxTokens = chat == null || chat.getMaxTokens() == null
                ? 1024 : chat.getMaxTokens();
        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .model(model)
                .temperature(temperature)
                .maxTokens(maxTokens)
                .build();
        return OpenAiChatModel.builder()
                .openAiApi(openAiApi)
                .defaultOptions(options)
                .build();
    }

    /**
     * 通用 {@link ChatClient}，供 {@link SpringAiChatCompletionAdapter} 使用。
     *
     * @param chatModel 上一步构造的 {@code @Primary} 模型
     */
    @Bean
    public ChatClient chatClient(org.springframework.ai.chat.model.ChatModel chatModel) {
        return ChatClient.builder(chatModel).build();
    }

    /**
     * 解析密钥：环境变量优先，其次配置值，最后使用占位串。
     *
     * <p>包级可见，便于不依赖环境变量的单元测试直接断言优先级。
     *
     * @param environmentValue 环境变量值，可为 {@code null}
     * @param configuredValue  配置值，可为 {@code null}
     * @return 非空白密钥；两者都为空时返回 {@value #MISSING_API_KEY}
     */
    static String resolveApiKey(String environmentValue, String configuredValue) {
        if (StringUtils.hasText(environmentValue)) {
            return environmentValue.trim();
        }
        if (StringUtils.hasText(configuredValue)) {
            return configuredValue.trim();
        }
        return MISSING_API_KEY;
    }

    /**
     * 解析服务地址：环境变量优先，其次配置值，最后使用官方地址。
     *
     * <p>包级可见，便于不修改进程环境变量的单元测试直接断言优先级。
     *
     * @param environmentValue 环境变量值，可为 {@code null}
     * @param configuredValue  配置值，可为 {@code null}
     * @return 非空白地址
     */
    static String resolveBaseUrl(String environmentValue, String configuredValue) {
        if (StringUtils.hasText(environmentValue)) {
            return environmentValue.trim();
        }
        if (StringUtils.hasText(configuredValue)) {
            return configuredValue.trim();
        }
        return DEFAULT_BASE_URL;
    }

    /**
     * 解析模型名：{@code localmind.ai.chat.model} 显式配置优先；
     * 未显式配置（仍是默认值）时保留 {@code provider.model}，兼容既有的
     * {@code DEEPSEEK_MODEL} 环境变量映射。
     *
     * @param properties AI 域配置，可为 {@code null}
     * @return 非空白模型名
     */
    static String resolveModel(AiProperties properties) {
        AiProperties.Chat chat = properties == null ? null : properties.getChat();
        AiProperties.Provider provider = properties == null ? null : properties.getProvider();
        String chatModel = chat != null && StringUtils.hasText(chat.getModel())
                ? chat.getModel().trim() : null;
        String providerModel = provider != null && StringUtils.hasText(provider.getModel())
                ? provider.getModel().trim() : null;
        if (chatModel != null && !DEFAULT_MODEL.equals(chatModel)) {
            return chatModel;
        }
        if (providerModel != null) {
            return providerModel;
        }
        return chatModel == null ? DEFAULT_MODEL : chatModel;
    }
}
