package com.localmind.ai.rag;

import com.localmind.ai.kb.retrieval.ScoredChunk;

import java.util.List;

/**
 * 联网检索兜底端口（AI-16 的可选兜底）。
 *
 * <p>只有当 {@code localmind.ai.web-search.enabled=true} 且容器中存在实现时才参与检索：
 * 本地知识库没有任何 chunk 通过阈值时，用它补充证据。联网结果的分数口径与本地检索不同，
 * 编排层不再对其做 {@code min-score} 过滤。
 */
public interface WebSearchService {

    /**
     * 联网检索。
     *
     * @param query 查询原文
     * @param limit 期望返回条数，{@code <=0} 时返回空列表
     * @return 召回结果，永不为 {@code null}
     */
    List<ScoredChunk> search(String query, int limit);
}
