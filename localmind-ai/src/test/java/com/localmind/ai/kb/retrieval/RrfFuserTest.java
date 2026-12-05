package com.localmind.ai.kb.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * RRF 融合的纯单元测试（无 Spring 上下文、无 ES）。
 *
 * <p>覆盖：公式精确值、两路交集累加、排序、k 缺省、同分稳定性。
 */
class RrfFuserTest {

    private final RrfFuser fuser = new RrfFuser();

    /**
     * 单路第 1、2 名应分别得到 1/(60+1)、1/(60+2)，且输出 source=RRF。
     */
    @Test
    void shouldScoreSinglePathWithReciprocalRank() {
        List<ScoredChunk> fused = fuser.fuse(
                List.of(chunk(11L, "A", "content-a", ScoredChunk.SOURCE_BM25),
                        chunk(12L, "B", "content-b", ScoredChunk.SOURCE_BM25)),
                List.of(),
                60);

        assertThat(fused).hasSize(2);
        assertThat(fused.get(0).chunkId()).isEqualTo(11L);
        assertThat(fused.get(0).score()).isCloseTo(1.0 / 61, within(1e-12));
        assertThat(fused.get(1).chunkId()).isEqualTo(12L);
        assertThat(fused.get(1).score()).isCloseTo(1.0 / 62, within(1e-12));
        assertThat(fused).allSatisfy(item -> assertThat(item.source()).isEqualTo(ScoredChunk.SOURCE_RRF));
    }

    /**
     * 同一 chunk 在两路出现：分数为 1/62 + 1/61，元数据保留首见（BM25 那条）。
     */
    @Test
    void shouldAccumulateBothPathsForSameChunk() {
        List<ScoredChunk> fused = fuser.fuse(
                List.of(chunk(7L, "bm25-first", "from-bm25", ScoredChunk.SOURCE_BM25),
                        chunk(8L, "target", "target-from-bm25", ScoredChunk.SOURCE_BM25)),
                List.of(chunk(8L, "target-knn", "target-from-knn", ScoredChunk.SOURCE_KNN)),
                60);

        assertThat(fused).hasSize(2);
        ScoredChunk merged = fused.get(0);
        assertThat(merged.chunkId()).isEqualTo(8L);
        assertThat(merged.score()).isCloseTo(1.0 / 62 + 1.0 / 61, within(1e-12));
        assertThat(merged.content()).isEqualTo("target-from-bm25");
        assertThat(merged.source()).isEqualTo(ScoredChunk.SOURCE_RRF);
    }

    /**
     * 两路各自的第 1 名都只得 1/61；交集命中的 chunk 分数更高，必须排在前面。
     */
    @Test
    void shouldSortByFusedScoreDescending() {
        List<ScoredChunk> fused = fuser.fuse(
                List.of(chunk(1L, "A", "a", ScoredChunk.SOURCE_BM25),
                        chunk(2L, "B", "b", ScoredChunk.SOURCE_BM25)),
                List.of(chunk(2L, "B-knn", "b-knn", ScoredChunk.SOURCE_KNN)),
                60);

        assertThat(fused).extracting(ScoredChunk::chunkId).containsExactly(2L, 1L);
        assertThat(fused.get(0).score()).isGreaterThan(fused.get(1).score());
    }

    /**
     * k 传 0 或负数时回退为默认 60；与显式传 60 的分数完全一致。
     */
    @Test
    void shouldFallBackToDefaultKWhenNonPositive() {
        ScoredChunk candidate = chunk(3L, "C", "c", ScoredChunk.SOURCE_BM25);

        double withDefault = fuser.fuse(List.of(candidate), List.of(), 0).get(0).score();
        double withNegative = fuser.fuse(List.of(candidate), List.of(), -5).get(0).score();
        double withExplicit = fuser.fuse(List.of(candidate), List.of(), 60).get(0).score();

        assertThat(withDefault).isCloseTo(1.0 / 61, within(1e-12));
        assertThat(withNegative).isEqualTo(withDefault);
        assertThat(withExplicit).isEqualTo(withDefault);
    }

    /**
     * 同分时按 chunkId 升序，结果不依赖入参顺序（稳定可断言）。
     */
    @Test
    void shouldBreakTiesByChunkIdAscending() {
        List<ScoredChunk> fused = fuser.fuse(
                List.of(chunk(9L, "nine", "nine", ScoredChunk.SOURCE_BM25)),
                List.of(chunk(3L, "three", "three", ScoredChunk.SOURCE_KNN)),
                60);

        assertThat(fused).extracting(ScoredChunk::chunkId).containsExactly(3L, 9L);
        assertThat(fused.get(0).score()).isEqualTo(fused.get(1).score());
        assertThat(fused.get(0).score()).isCloseTo(1.0 / 61, within(1e-12));
    }

    private static ScoredChunk chunk(long chunkId, String title, String content, String source) {
        return new ScoredChunk(chunkId, chunkId * 10, 3L, title, content, 0, 0.0, source);
    }
}
