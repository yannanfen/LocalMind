package com.localmind.ai.rag;

/**
 * 回答引用（AI-17）：一条引用对应一个文档，而不是一个 chunk。
 *
 * <p>字段语义：
 * <ul>
 *   <li>{@code chunkId} —— 被引用的代表 chunk，取该文档在检索结果中分数最高的那条；</li>
 *   <li>{@code docId} —— 文档主键，引用按它去重；</li>
 *   <li>{@code title} —— 文档标题，缺失时回退为 {@code "文档 " + docId}；</li>
 *   <li>{@code snippet} —— 原文摘录，已折叠空白并截断到 120 字符（超出部分以 {@code …} 收尾）；</li>
 *   <li>{@code source} —— 召回来源，透传 {@link com.localmind.ai.kb.retrieval.ScoredChunk#source()}。</li>
 * </ul>
 */
public record Citation(
        long chunkId,
        long docId,
        String title,
        String snippet,
        String source) {
}
