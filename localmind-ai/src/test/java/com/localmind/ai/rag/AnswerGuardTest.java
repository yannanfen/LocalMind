package com.localmind.ai.rag;

import com.localmind.ai.kb.retrieval.ScoredChunk;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 拒答守卫的纯单元测试：无证据、低置信、证据充分与固定话术。
 */
class AnswerGuardTest {

    private static final long SHOP_ID = 1L;
    private static final double MIN_SCORE = 0.65;

    private final AnswerGuard guard = new AnswerGuard();

    /**
     * 无候选（null 或空列表）应拒答，原因是 NO_EVIDENCE。
     */
    @Test
    void shouldRefuseWithNoEvidenceWhenChunksAreEmpty() {
        assertThat(guard.shouldRefuse(null, MIN_SCORE)).isTrue();
        assertThat(guard.refusalReason(null, MIN_SCORE)).isEqualTo(AnswerGuard.REASON_NO_EVIDENCE);

        assertThat(guard.shouldRefuse(List.of(), MIN_SCORE)).isTrue();
        assertThat(guard.refusalReason(List.of(), MIN_SCORE))
                .isEqualTo("NO_EVIDENCE");
    }

    /**
     * 最高分低于阈值应拒答，原因是 LOW_CONFIDENCE。
     */
    @Test
    void shouldRefuseWithLowConfidenceWhenTopScoreBelowThreshold() {
        List<ScoredChunk> chunks = List.of(
                chunk(1L, 10L, 0.3),
                chunk(2L, 20L, 0.64));

        assertThat(guard.shouldRefuse(chunks, MIN_SCORE)).isTrue();
        assertThat(guard.refusalReason(chunks, MIN_SCORE))
                .isEqualTo(AnswerGuard.REASON_LOW_CONFIDENCE);
    }

    /**
     * 最高分达到阈值（含等于）不拒答，原因为 null。
     */
    @Test
    void shouldNotRefuseWhenTopScoreMeetsThreshold() {
        List<ScoredChunk> chunks = List.of(
                chunk(1L, 10L, 0.65),
                chunk(2L, 20L, 0.2));

        assertThat(guard.shouldRefuse(chunks, MIN_SCORE)).isFalse();
        assertThat(guard.refusalReason(chunks, MIN_SCORE)).isNull();
    }

    /**
     * 固定话术不可变且面向用户可读。
     */
    @Test
    void shouldReturnFixedRefusalMessage() {
        assertThat(guard.refusalMessage()).isEqualTo(AnswerGuard.REFUSAL_MESSAGE);
        assertThat(guard.refusalMessage()).contains("没有找到可靠依据");
    }

    private static ScoredChunk chunk(long chunkId, long docId, double score) {
        return new ScoredChunk(chunkId, docId, SHOP_ID, "标题" + docId, "内容" + chunkId, 0, score,
                ScoredChunk.SOURCE_RRF);
    }
}
