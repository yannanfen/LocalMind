package com.localmind.ai.rag;

import com.localmind.ai.kb.retrieval.ScoredChunk;

import java.util.List;

/**
 * 检索编排结果（AI-16）。
 *
 * <p>{@code refused=true} 表示本次没有可用证据：此时 {@code chunks} 与 {@code citations}
 * 通常为空，{@code refusalReason} 取 {@link AnswerGuard} 的 {@code NO_EVIDENCE}
 * （完全没有候选）或 {@code LOW_CONFIDENCE}（有候选但最高分低于阈值）。
 * 调用方应据此直接返回 {@link AnswerGuard#REFUSAL_MESSAGE}，而不是让模型自由发挥。
 *
 * <p>两个列表字段在紧凑构造器中把 {@code null} 归一为空列表，调用方无需判空。
 */
public record RetrievalResult(
        List<ScoredChunk> chunks,
        List<Citation> citations,
        boolean refused,
        String refusalReason) {

    /**
     * 归一化列表入参：{@code null} 视为空列表。
     */
    public RetrievalResult {
        chunks = chunks == null ? List.of() : chunks;
        citations = citations == null ? List.of() : citations;
    }
}
