package com.localmind.ai.kb.retrieval;

import java.util.List;

/**
 * KNN（向量）召回端口（T-LM-AI-14）。
 *
 * <p>与 {@link Bm25Searcher} 保持同一签名与同一作用域过滤语义：
 * {@code shop_id} 相等、{@code visibility ∈ {public, merchant}}、{@code effective_at <= now}。
 * 差别只在打分：本端口先把查询文本向量化，再在 {@code content_vector} 上做 kNN。
 *
 * <p>实现不负责阈值拒答（{@code min-score=0.65}）与 rerank，这两步在 HybridSearchService/
 * CitationBuilder 中完成；向量化失败直接抛出，由上层按“降级为单路 BM25”处理。
 */
public interface KnnSearcher {

    /**
     * 按向量相似度召回 chunk。
     *
     * @param shopId 门店 ID，{@code null} 时返回空列表（不做无门店的全库检索）
     * @param query  用户查询原文，空白时返回空列表
     * @param limit  期望返回条数，{@code <=0} 时返回空列表
     * @return 按相似度降序的召回结果，永不为 {@code null}
     */
    List<ScoredChunk> search(Long shopId, String query, int limit);
}
