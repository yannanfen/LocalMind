package com.localmind.ai.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * AI 域配置（AI-03）。
 *
 * <p>默认值面向本地开发：DeepSeek 对话 + SiliconFlow embedding + 内存向量库，
 * 无外部依赖即可启动；生产环境通过环境变量覆盖 baseUrl/apiKey。
 *
 * <p>本类用 {@code @Component} 注册，与 {@code CacheProperties} 保持一致，
 * 仓库未开启 {@code @ConfigurationPropertiesScan}；不要再重复
 * {@code @EnableConfigurationProperties(AiProperties.class)}，否则会出现两个同类型 Bean。
 *
 * <p>密钥只从环境变量注入，代码中不写任何默认 secret。
 */
@Getter
@Setter
@Component
@Validated
@ConfigurationProperties(prefix = "localmind.ai")
public class AiProperties {

    /** 对话模型（OpenAI 兼容协议），默认 DeepSeek。 */
    @Valid
    @NotNull
    private Provider provider = new Provider();

    /** 对话参数（模型、温度、单次最大生成 token）。 */
    @Valid
    @NotNull
    private Chat chat = new Chat();

    /** Token 预算（真实 API 用量口径）。 */
    @Valid
    @NotNull
    private Budget budget = new Budget();

    /** 向量化模型，默认 SiliconFlow 的 bge-m3。 */
    @Valid
    @NotNull
    private Embedding embedding = new Embedding();

    /** 检索索引（Elasticsearch）。 */
    @Valid
    @NotNull
    private Es es = new Es();

    /** 向量库实现：memory 本地内存，es 走 Elasticsearch。 */
    @Pattern(regexp = "memory|es", message = "vectorStore 仅支持 memory 或 es")
    private String vectorStore = "memory";

    /** 检索参数。 */
    @Valid
    @NotNull
    private Retrieval retrieval = new Retrieval();

    /** 联网检索兜底；默认关闭，关闭时不发起任何外部搜索请求。 */
    @Valid
    @NotNull
    private WebSearch webSearch = new WebSearch();

    /** 语音能力（ASR/TTS）；默认关闭，关闭时 /ws/voice 只返回未启用错误。 */
    @Valid
    @NotNull
    private Voice voice = new Voice();

    /** 语音合成（TTS）；默认关闭，关闭时只返回文字回答。 */
    @Valid
    @NotNull
    private Tts tts = new Tts();

    @Getter
    @Setter
    public static class Provider {

        /** OpenAI 兼容地址，默认 DeepSeek。 */
        @NotBlank
        private String baseUrl = "https://api.deepseek.com";

        /** 从 DEEPSEEK_API_KEY 等环境变量注入，默认空表示未配置。 */
        private String apiKey = "";

        @NotBlank
        private String model = "deepseek-chat";

        /** 单次调用超时，默认 30s。 */
        @NotNull
        private Duration timeout = Duration.ofSeconds(30);
    }

    /**
     * 对话采样参数。
     *
     * <p>与 {@code provider} 分开：{@code provider} 描述“连哪个服务”，
     * 本类描述“怎么生成”，便于单独覆盖温度与最大 token。
     */
    @Getter
    @Setter
    public static class Chat {

        /** 对话模型名，默认 DeepSeek。 */
        @NotBlank
        private String model = "deepseek-chat";

        /** 采样温度，0 最确定、1 最随机；默认 0.3。 */
        @DecimalMin("0.0")
        @DecimalMax("2.0")
        private Double temperature = 0.3;

        /** 单次回答最大生成 token，默认 1024。 */
        @Min(1)
        private Integer maxTokens = 1024;

        /**
         * 单次对话的连接/读取超时，默认 60s（VR-11）。
         *
         * <p>覆盖建连、等待首字节以及相邻流式片段之间的等待；超过该值即按
         * “AI 响应超时”失败，流式请求仅在尚未发出任何片段时才允许重试一次。
         */
        @NotNull
        private Duration timeout = Duration.ofSeconds(60);
    }

    /**
     * Token 预算配置，口径为 DeepSeek API 返回的 prompt+completion 真实用量。
     *
     * <p>{@code limit} 为硬上限，达到后拒绝新的模型调用；{@code warn} 为告警阈值，
     * 达到后只记 WARN 日志不阻断；{@code ttl} 为 Redis 累计值的过期时间。
     */
    @Getter
    @Setter
    public static class Budget {

        /** 预算硬上限，默认 90 万 token。 */
        @Min(1)
        private long limit = 900_000L;

        /** 告警阈值，默认 80 万 token。 */
        @Min(0)
        private long warn = 800_000L;

        /** Redis 用量 key 的过期时间，默认 1 天。 */
        @NotNull
        private Duration ttl = Duration.ofDays(1);
    }

    @Getter
    @Setter
    public static class Embedding {

        /** OpenAI 兼容地址，默认 SiliconFlow。 */
        @NotBlank
        private String baseUrl = "https://api.siliconflow.cn";

        /** 从环境变量注入，默认空表示未配置。 */
        private String apiKey = "";

        @NotBlank
        private String model = "BAAI/bge-m3";

        /**
         * 向量化实现：{@code spring-ai} 走真实 Embedding API（默认），
         * {@code hash} 走本地确定性 hash 向量（{@code HashEmbeddingClient}，无网络、无 key）。
         */
        @Pattern(regexp = "spring-ai|hash", message = "embedding.provider 仅支持 spring-ai 或 hash")
        private String provider = "spring-ai";

        /** bge-m3 输出维度。 */
        @Min(1)
        private Integer dimension = 1024;

        /** 单次向量化批量大小。 */
        @Min(1)
        private Integer batchSize = 16;
    }

    @Getter
    @Setter
    public static class Es {

        /** 集群地址列表。 */
        private List<String> uris = new ArrayList<>(List.of("http://127.0.0.1:9200"));

        /** 索引名。 */
        @NotBlank
        private String index = "localmind_kb";

        /** 启用安全认证时填写，默认空。 */
        private String username = "";

        /** 启用安全认证时填写，默认空。 */
        private String password = "";
    }

    @Getter
    @Setter
    public static class Retrieval {

        /** 最终注入上下文的 chunk 数。 */
        @Min(1)
        private Integer topK = 5;

        /** 相似度阈值，低于该值的 chunk 直接丢弃。 */
        @DecimalMin("0.0")
        @DecimalMax("1.0")
        private Double minScore = 0.65;

        /** 检索整体超时，超时后降级为无 RAG 回答。 */
        @NotNull
        private Duration timeout = Duration.ofMillis(800);
    }

    @Getter
    @Setter
    public static class WebSearch {

        /** 是否启用联网检索兜底，默认关闭。 */
        private boolean enabled = false;

        /** 联网检索服务地址，关闭时忽略。 */
        private String endpoint = "";
    }

    @Getter
    @Setter
    public static class Voice {

        /** 是否启用语音 WebSocket；关闭时所有消息统一回“语音功能未启用”。 */
        private boolean enabled = false;

        /** 单次语音识别（ASR）等待上限，超时按识别失败处理。 */
        @NotNull
        private Duration timeout = Duration.ofSeconds(10);
    }

    @Getter
    @Setter
    public static class Tts {

        /** 是否启用语音合成；关闭时前端只展示文字回答。 */
        private boolean enabled = false;

        /** 音色标识，随厂商不同而不同，默认取通用值。 */
        @NotBlank
        private String voice = "alloy";

        /** 合成模型名。 */
        @NotBlank
        private String model = "tts-1";

        /** 单次合成超时，超时降级为纯文本回答。 */
        @NotNull
        private Duration timeout = Duration.ofSeconds(15);
    }
}
