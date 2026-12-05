package com.localmind.ai.kb.retrieval;

import java.util.List;

/**
 * BM25（关键词）召回端口（T-LM-AI-13）。
 *
 * <p>语义约束：
 * <ul>
 *   <li>只返回 {@code shop_id} 等于入参的门店数据（跨店隔离）；</li>
 *   <li>只返回 {@code visibility=public} 或 {@code visibility=merchant} 的 chunk；</li>
 *   <li>只返回 {@code effective_at <= now} 的 chunk（未来生效的文档不参与召回）。</li>
 * </ul>
 *
 * <p>实现需自行保证查询失败/超时不污染调用方事务；上层 HybridSearchService
 * 负责两路并行、800ms 超时与单路降级。
 */
public interface Bm25Searcher {

    /**
     * 按关键词召回 chunk。
     *
     * @param shopId 门店 ID，{@code null} 时返回空列表（不做无门店的全库检索）
     * @param query  用户查询原文，空白时返回空列表
     * @param limit  期望返回条数，{@code <=0} 时返回空列表
     * @return 按 BM25 分数降序的召回结果，永不为 {@code null}
     */
    List<ScoredChunk> search(Long shopId, String query, int limit);
}
