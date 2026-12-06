package com.localmind.ai.rag;

/**
 * 回答引用（AI-17 / VR-07）：一条引用对应一条被注入提示词的 chunk。
 *
 * <p>字段语义：
 * <ul>
 *   <li>{@code chunkId} —— 被引用的 chunk，引用按它去重；</li>
 *   <li>{@code docId} —— 所属文档主键；</li>
 *   <li>{@code title} —— 文档标题，缺失时回退为 {@code "文档 " + docId}；</li>
 *   <li>{@code snippet} —— 原文摘录，已折叠空白并截断到 120 字符（超出部分以 {@code …} 收尾）；</li>
 *   <li>{@code source} —— 召回来源，透传 {@link com.localmind.ai.kb.retrieval.ScoredChunk#source()}；</li>
 *   <li>{@code score} —— 该 chunk 的召回分数（RRF 融合分或单路分数），用于排序与排障。</li>
 * </ul>
 *
 * <p>编号约定：引用<b>没有</b>独立的编号字段，编号就是它在列表中的位置，从 1 开始；
 * {@link CitationService} 保证列表顺序与提示词里 {@code [1] [2] …} 的注入顺序一致，
 * 因此回答里的 {@code [n]} 可以直接按下标 {@code n - 1} 找到对应引用。
 *
 * <p>兼容性：{@code score} 追加在末尾，并保留了 5 参构造器，老的调用点（控制器/持久化测试）
 * 无需改动；持久化进 {@code citations} JSON 时属于附加字段，旧数据反序列化后 {@code score}
 * 为 0。
 */
public record Citation(
        long chunkId,
        long docId,
        String title,
        String snippet,
        String source,
        double score) {

    /**
     * 兼容构造器：未提供分数时按 0 处理（仅用于展示，不参与排序）。
     */
    public Citation(long chunkId, long docId, String title, String snippet, String source) {
        this(chunkId, docId, title, snippet, source, 0.0);
    }
}
