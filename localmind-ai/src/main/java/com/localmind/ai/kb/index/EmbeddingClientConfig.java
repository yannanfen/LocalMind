package com.localmind.ai.kb.index;

import com.localmind.ai.config.AiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Embedding 实现装配（VR-05）。
 *
 * <p>选择口径是 {@code localmind.ai.embedding.provider}：
 * <ul>
 *   <li>{@code spring-ai}（默认）——沿用 {@link SpringAiEmbeddingClient}，真实调用
 *       SiliconFlow/OpenAI 兼容接口；缺 key 时构造阶段不报错，只有真正向量化时才抛业务异常；</li>
 *   <li>{@code hash}——注册 {@link HashEmbeddingClient} 并标记 {@code @Primary}，
 *       无网络、无 key、结果确定，用于本地开发与集成测试跑通「索引 → KNN 检索」链路。</li>
 * </ul>
 *
 * <p>切换方式（不需要改 application.yml，按环境覆盖即可）：
 * <pre>
 * --localmind.ai.embedding.provider=hash
 * 或 LOCALMIND_AI_EMBEDDING_PROVIDER=hash
 * </pre>
 *
 * <p>维度取自 {@code localmind.ai.embedding.dimension}（默认 1024），与 bge-m3 保持一致，
 * 这样 hash 模式产出的向量与真实向量同维，索引与检索不需要区分来源。
 */
@Configuration
public class EmbeddingClientConfig {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingClientConfig.class);

    /** {@code localmind.ai.embedding.provider} 的 hash 取值。 */
    public static final String PROVIDER_HASH = "hash";

    /** {@code localmind.ai.embedding.provider} 的默认取值，沿用真实 Embedding API。 */
    public static final String PROVIDER_SPRING_AI = "spring-ai";

    /**
     * hash 模式下的主 Embedding 实现。
     *
     * @param properties AI 配置，取 {@code embedding.dimension}
     * @return 确定性 hash 向量实现
     */
    @Bean
    @Primary
    @ConditionalOnProperty(name = "localmind.ai.embedding.provider", havingValue = PROVIDER_HASH)
    public HashEmbeddingClient hashEmbeddingClient(AiProperties properties) {
        Integer configured = properties.getEmbedding().getDimension();
        int dimension = configured == null || configured <= 0 ? HashEmbeddingClient.DEFAULT_DIMENSION : configured;
        log.info("Embedding 使用 hash 实现（确定性伪向量，不调用外部 API），dimension={}", dimension);
        return new HashEmbeddingClient(dimension);
    }
}
