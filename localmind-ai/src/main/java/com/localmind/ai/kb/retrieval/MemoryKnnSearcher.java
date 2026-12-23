package com.localmind.ai.kb.retrieval;

import com.localmind.ai.kb.index.EmbeddingClient;
import com.localmind.ai.kb.index.IndexedChunk;
import com.localmind.ai.kb.index.KbIndexService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * memory 模式下的 KNN 检索（VR-06）：把查询文本向量化后，在内存索引里按余弦相似度取 topN。
 *
 * <p>向量来源由 {@link EmbeddingClient} 决定：
 * <ul>
 *   <li>{@code localmind.ai.embedding.provider=hash} —— 确定性假向量，无网络、无 key，
 *       让「索引 → 向量化 → 相似度排序」整条链路在本地可跑通；</li>
 *   <li>{@code spring-ai}（默认）—— 真实 embedding API；未配置 key 时 {@code embed} 会抛
 *       业务异常，本类不吞掉它，由 {@link com.localmind.ai.rag.RetrieverService} 统一降级成
 *       单路 BM25（与 ES 实现的行为一致）。</li>
 * </ul>
 *
 * <p>入参约定与 {@link KnnSearcher} 一致：{@code shopId} 为 {@code null}、查询为空白、
 * {@code limit <= 0} 时返回空列表；向量化结果为空或维度为 0 时同样返回空列表。
 * 结果按余弦相似度降序、同分按 chunkId 升序，标记 {@code source=KNN}。
 */
@Service
@ConditionalOnProperty(name = "localmind.ai.vector-store", havingValue = "memory", matchIfMissing = true)
public class MemoryKnnSearcher implements KnnSearcher {

    /** 平台通用知识库分块的 shopId：查询任一门店时一并纳入，并在合并后按 chunkId 去重。 */
    private static final long PLATFORM_SHOP_ID = 0L;

    private final KbIndexService indexService;

    private final EmbeddingClient embeddingClient;

    public MemoryKnnSearcher(KbIndexService indexService, EmbeddingClient embeddingClient) {
        this.indexService = indexService;
        this.embeddingClient = embeddingClient;
    }

    @Override
    public List<ScoredChunk> search(Long shopId, String query, int limit) {
        if (shopId == null || query == null || query.isBlank() || limit <= 0) {
            return List.of();
        }
        List<float[]> vectors = embeddingClient.embed(List.of(query.trim()));
        if (vectors == null || vectors.isEmpty() || vectors.get(0) == null || vectors.get(0).length == 0) {
            return List.of();
        }
        float[] queryVector = vectors.get(0);
        Map<Long, IndexedChunk> merged = new LinkedHashMap<>();
        addHits(merged, indexService.searchByVector(shopId, queryVector, limit));
        if (shopId != PLATFORM_SHOP_ID) {
            addHits(merged, indexService.searchByVector(PLATFORM_SHOP_ID, queryVector, limit));
        }
        if (merged.isEmpty()) {
            return List.of();
        }
        List<ScoredChunk> scored = new ArrayList<>(merged.size());
        for (IndexedChunk hit : merged.values()) {
            scored.add(toScoredChunk(hit));
        }
        scored.sort(Comparator.comparingDouble(ScoredChunk::score).reversed()
                .thenComparingLong(ScoredChunk::chunkId));
        return scored.size() <= limit ? List.copyOf(scored) : List.copyOf(scored.subList(0, limit));
    }

    /** 合并门店分块与平台通用分块；同一 chunkId 只保留先出现（门店）的一份。 */
    private static void addHits(Map<Long, IndexedChunk> merged, List<IndexedChunk> hits) {
        if (hits == null) {
            return;
        }
        for (IndexedChunk hit : hits) {
            if (hit != null && hit.chunkId() != null) {
                merged.putIfAbsent(hit.chunkId(), hit);
            }
        }
    }

    /**
     * 把索引快照转成检索结果；索引里不存标题，{@code title} 留空由引用层回退为「文档 + docId」。
     */
    private static ScoredChunk toScoredChunk(IndexedChunk chunk) {
        int parentIndex = chunk.parentIndex() == null ? 0 : chunk.parentIndex();
        long documentId = chunk.documentId() == null ? 0L : chunk.documentId();
        long chunkId = chunk.chunkId() == null ? 0L : chunk.chunkId();
        return new ScoredChunk(chunkId, documentId, chunk.shopId(), null,
                chunk.content(), parentIndex, chunk.score(), ScoredChunk.SOURCE_KNN);
    }
}
