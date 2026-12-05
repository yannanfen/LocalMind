package com.localmind.ai.kb.retrieval;

/**
 * 混合检索的单条召回结果（AI-13/14/15 的公共数据载体）。
 *
 * <p>字段语义：
 * <ul>
 *   <li>{@code chunkId} —— chunk 的业务主键。正常来自 ES 文档 {@code _id}（数字字符串）；
 *       若 {@code _id} 是 {@code documentId-childIndex} 形态，则回退到文档的 {@code chunk_id}，
 *       再回退到 {@code doc_id}，最终兜底为 {@code 0}（未知）。</li>
 *   <li>{@code docId} —— 文档主键，取 ES 文档字段 {@code doc_id}；缺失时回退为 {@code chunkId}。</li>
 *   <li>{@code shopId} —— 门店 ID，取 ES 文档字段 {@code shop_id}，可能为 {@code null}（脏数据）。</li>
 *   <li>{@code title} —— 标题。chunk 索引 mapping 中没有 title（标题在 {@code kb_document}），
 *       当前用 {@code docId} 的字符串形式兜底（{@code docId} 不可用时退回 {@code chunkId}），
 *       待 AI-16/17 的引用构建阶段从文档表补齐。</li>
 *   <li>{@code content} —— chunk 原文；缺失时为空串。</li>
 *   <li>{@code parentIndex} —— 父块序号，取 ES 文档字段 {@code parent_index}；缺失时为 {@code 0}。</li>
 *   <li>{@code score} —— 路径相关分数：BM25 为 ES {@code _score}，KNN 为向量相似度，
 *       RRF 为 {@code sum(1.0 / (k + rank))}。三条路径的分数不可直接比较。</li>
 *   <li>{@code source} —— 召回来源，取 {@link #SOURCE_BM25}、{@link #SOURCE_KNN} 或 {@link #SOURCE_RRF}。</li>
 * </ul>
 *
 * <p>本 record 不可变；融合/重排阶段用 {@link #withScore(double)} 生成新实例，保留其余元数据。
 */
public record ScoredChunk(
        long chunkId,
        long docId,
        Long shopId,
        String title,
        String content,
        int parentIndex,
        double score,
        String source) {

    /** BM25（关键词）召回来源。 */
    public static final String SOURCE_BM25 = "BM25";

    /** KNN（向量）召回来源。 */
    public static final String SOURCE_KNN = "KNN";

    /** RRF 融合后的来源。 */
    public static final String SOURCE_RRF = "RRF";

    /**
     * 返回仅替换分数的副本，其余字段（含 {@code source}）保持不变。
     *
     * @param newScore 新分数，通常是 RRF 融合分或 rerank 分
     * @return 新的不可变实例
     */
    public ScoredChunk withScore(double newScore) {
        return new ScoredChunk(chunkId, docId, shopId, title, content, parentIndex, newScore, source);
    }
}
