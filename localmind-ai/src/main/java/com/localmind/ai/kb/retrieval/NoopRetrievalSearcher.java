package com.localmind.ai.kb.retrieval;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * memory 模式下的检索空实现，供 AI-16 检索编排装配使用。
 *
 * <p>{@link ElasticBm25Searcher} 与 {@link ElasticKnnSearcher} 只在
 * {@code localmind.ai.vector-store=es} 时装配；默认的 memory 模式没有 ES 客户端，
 * 若不提供实现，检索编排与其接口会因缺少 {@link Bm25Searcher}/{@link KnnSearcher}
 * 而无法启动。本类在该模式下同时实现两个端口并恒返回空列表，让检索链路统一走
 * “无证据 → 拒答或联网兜底”，而不是让应用启动失败。
 *
 * <p>配置为 es 时本 Bean 不装配，由 Elastic 实现接管。
 */
@Component
@ConditionalOnProperty(name = "localmind.ai.vector-store", havingValue = "memory", matchIfMissing = true)
public class NoopRetrievalSearcher implements Bm25Searcher, KnnSearcher {

    /**
     * 恒返回空列表：memory 模式没有关键词/向量检索索引。
     */
    @Override
    public List<ScoredChunk> search(Long shopId, String query, int limit) {
        return List.of();
    }
}
