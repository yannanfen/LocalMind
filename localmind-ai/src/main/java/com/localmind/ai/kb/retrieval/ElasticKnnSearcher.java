package com.localmind.ai.kb.retrieval;

import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.index.KbChunkEsDocument;
import com.localmind.ai.kb.index.EmbeddingClient;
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
 * 基于 Elasticsearch kNN 的向量召回实现（T-LM-AI-14）。
 *
 * <p>查询形状（Spring Data ES 5.5 的 {@code NativeQueryBuilder#withKnnSearches}，
 * 对应 ES Java Client 8.x 的顶层 {@code knn}）：
 * <ul>
 *   <li>{@code field=content_vector}（mapping：dims=1024、similarity=cosine）；</li>
 *   <li>{@code queryVector} 由 {@link EmbeddingClient} 对查询文本实时向量化得到；</li>
 *   <li>{@code k=limit}，{@code num_candidates=100}；</li>
 *   <li>{@code filter} 与 BM25 完全一致：{@code shop_id}、{@code visibility ∈ {public, merchant}}、
 *       {@code effective_at <= now}，见 {@code KbChunkQuerySupport#shopScopeFilter(Long)}。</li>
 * </ul>
 *
 * <p>降级说明：查询向量维度与索引不一致、ES 未启用 kNN 或 5.3 以下版本不支持
 * {@code withKnnSearches} 时，本实现不做静默改写，异常向上抛出，由 HybridSearchService
 * 按设计“超时/失败降级为 BM25 单路”。向量化返回空数组时直接返回空列表，不发起 ES 请求。
 *
 * <p>与 {@code ElasticKbIndexService} 相同，仅在 {@code localmind.ai.vector-store=es} 时装配。
 */
@Service
@ConditionalOnProperty(name = "localmind.ai.vector-store", havingValue = "es")
public class ElasticKnnSearcher implements KnnSearcher {

    private final ElasticsearchOperations operations;
    private final EmbeddingClient embeddingClient;
    private final IndexCoordinates indexCoordinates;

    public ElasticKnnSearcher(ElasticsearchOperations operations,
                              EmbeddingClient embeddingClient,
                              AiProperties properties) {
        this.operations = operations;
        this.embeddingClient = embeddingClient;
        String indexName = properties.getEs() == null || properties.getEs().getIndex() == null
                ? "localmind_kb" : properties.getEs().getIndex();
        this.indexCoordinates = IndexCoordinates.of(indexName);
    }

    /**
     * {@inheritDoc}
     *
     * <p>空白查询/空门店/非正 limit 直接返回空列表；向量化空结果也不打 ES。
     */
    @Override
    public List<ScoredChunk> search(Long shopId, String query, int limit) {
        if (shopId == null || query == null || query.isBlank() || limit <= 0) {
            return List.of();
        }
        List<Float> vector = embed(query);
        if (vector.isEmpty()) {
            return List.of();
        }
        Query filter = KbChunkQuerySupport.shopScopeFilter(shopId);
        NativeQuery nativeQuery = NativeQuery.builder()
                .withKnnSearches(knn -> knn
                        .field(KbChunkQuerySupport.FIELD_CONTENT_VECTOR)
                        .queryVector(vector)
                        .k(limit)
                        .numCandidates(KbChunkQuerySupport.KNN_NUM_CANDIDATES)
                        .filter(filter))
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
                results.add(KbChunkQuerySupport.toScoredChunk(hit, ScoredChunk.SOURCE_KNN));
            }
        }
        return results;
    }

    /**
     * 查询文本向量化，并把 {@code float[]} 转成 ES 需要的 {@code List<Float>}。
     *
     * @return 空列表表示无法向量化（调用方短路返回，不发起 ES 请求）
     */
    private List<Float> embed(String query) {
        List<float[]> vectors = embeddingClient.embed(List.of(query));
        if (vectors == null || vectors.isEmpty() || vectors.get(0) == null || vectors.get(0).length == 0) {
            return List.of();
        }
        float[] raw = vectors.get(0);
        List<Float> vector = new ArrayList<>(raw.length);
        for (float value : raw) {
            vector.add(value);
        }
        return vector;
    }
}
