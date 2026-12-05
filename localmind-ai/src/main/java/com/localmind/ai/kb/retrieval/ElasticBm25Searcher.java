package com.localmind.ai.kb.retrieval;

import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.index.KbChunkEsDocument;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 基于 Elasticsearch 的 BM25 召回实现（T-LM-AI-13）。
 *
 * <p>查询形状：{@code match} 命中 {@code content}（mapping 使用 ik_max_word 分词），
 * 过滤条件见 {@code KbChunkQuerySupport#shopScopeFilter(Long)}：{@code shop_id} 相等、
 * {@code visibility ∈ {public, merchant}}、{@code effective_at <= now}；
 * 通过 {@code PageRequest.of(0, limit)} 控制返回条数（NativeQuery 的 size）。
 *
 * <p>本 Bean 与 {@code ElasticKbIndexService} 一样只在 {@code localmind.ai.vector-store=es}
 * 时装配：memory 模式下没有 ES 客户端，装配会失败。检索层（HybridSearchService）负责
 * 800ms 超时与“向量路失败降级为 BM25 单路”的兜底。
 *
 * <p>索引名取 {@code localmind.ai.es.index}，与写入侧保持一致；
 * 不依赖 {@code @Document} 注解里的默认值。
 */
@Service
@ConditionalOnProperty(name = "localmind.ai.vector-store", havingValue = "es")
public class ElasticBm25Searcher implements Bm25Searcher {

    private final ElasticsearchOperations operations;
    private final IndexCoordinates indexCoordinates;

    public ElasticBm25Searcher(ElasticsearchOperations operations, AiProperties properties) {
        this.operations = operations;
        String indexName = properties.getEs() == null || properties.getEs().getIndex() == null
                ? "localmind_kb" : properties.getEs().getIndex();
        this.indexCoordinates = IndexCoordinates.of(indexName);
    }

    /**
     * {@inheritDoc}
     *
     * <p>空白查询/空门店/非正 limit 直接返回空列表，避免把无意义请求打到 ES。
     */
    @Override
    public List<ScoredChunk> search(Long shopId, String query, int limit) {
        if (shopId == null || query == null || query.isBlank() || limit <= 0) {
            return List.of();
        }
        Query filter = KbChunkQuerySupport.shopScopeFilter(shopId);
        NativeQuery nativeQuery = NativeQuery.builder()
                .withQuery(q -> q.match(m -> m.field(KbChunkQuerySupport.FIELD_CONTENT).query(query)))
                .withFilter(filter)
                .withPageable(PageRequest.of(0, limit))
                .build();

        SearchHits<KbChunkEsDocument> hits =
                operations.search(nativeQuery, KbChunkEsDocument.class, indexCoordinates);
        if (hits == null || hits.getSearchHits() == null) {
            return List.of();
        }
        List<ScoredChunk> results = new ArrayList<>(hits.getSearchHits().size());
        for (SearchHit<KbChunkEsDocument> hit : hits.getSearchHits()) {
            if (hit != null) {
                results.add(KbChunkQuerySupport.toScoredChunk(hit, ScoredChunk.SOURCE_BM25));
            }
        }
        return results;
    }
}
