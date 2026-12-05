package com.localmind.ai.rag;

import com.localmind.ai.kb.retrieval.ScoredChunk;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * 拒答守卫（AI-18）：判断检索证据是否足以支撑回答。
 *
 * <p>两种拒答情形：
 * <ul>
 *   <li>没有任何候选 chunk —— 原因 {@link #REASON_NO_EVIDENCE}；</li>
 *   <li>最高分低于 {@code minScore} 阈值 —— 原因 {@link #REASON_LOW_CONFIDENCE}。</li>
 * </ul>
 *
 * <p>本类只做判断，不生成回答；{@link #refusalMessage()} 提供给对话层作为固定话术，
 * 保证拒答时对用户口径一致。
 */
@Component
public class AnswerGuard {

    /** 无可靠证据时对用户展示的固定话术。 */
    public static final String REFUSAL_MESSAGE =
            "抱歉，我在知识库里没有找到可靠依据。你可以补充相关文档，或换个问法。";

    /** 拒答原因：没有任何候选证据。 */
    public static final String REASON_NO_EVIDENCE = "NO_EVIDENCE";

    /** 拒答原因：有候选但最高分低于阈值。 */
    public static final String REASON_LOW_CONFIDENCE = "LOW_CONFIDENCE";

    /**
     * 是否应当拒答。
     *
     * @param chunks   候选证据，{@code null} 或空视为无证据
     * @param minScore 最低可信分数
     * @return 无证据或最高分低于阈值时返回 {@code true}
     */
    public boolean shouldRefuse(List<ScoredChunk> chunks, double minScore) {
        if (chunks == null || chunks.isEmpty()) {
            return true;
        }
        return topScore(chunks) < minScore;
    }

    /**
     * 拒答原因，供日志与前端排查。
     *
     * @param chunks   候选证据，{@code null} 或空视为无证据
     * @param minScore 最低可信分数
     * @return {@code NO_EVIDENCE}、{@code LOW_CONFIDENCE}，证据充分时返回 {@code null}
     */
    public String refusalReason(List<ScoredChunk> chunks, double minScore) {
        if (chunks == null || chunks.isEmpty()) {
            return REASON_NO_EVIDENCE;
        }
        return topScore(chunks) < minScore ? REASON_LOW_CONFIDENCE : null;
    }

    /**
     * 拒答话术。
     *
     * @return 固定的中文拒答文案
     */
    public String refusalMessage() {
        return REFUSAL_MESSAGE;
    }

    /**
     * 最高分；全为 {@code null} 元素时视为负无穷（必然低于阈值）。
     */
    private static double topScore(List<ScoredChunk> chunks) {
        return chunks.stream()
                .filter(Objects::nonNull)
                .mapToDouble(ScoredChunk::score)
                .max()
                .orElse(Double.NEGATIVE_INFINITY);
    }
}
