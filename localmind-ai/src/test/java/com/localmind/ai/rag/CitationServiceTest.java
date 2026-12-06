package com.localmind.ai.rag;

import com.localmind.ai.kb.retrieval.ScoredChunk;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * VR-07：引用构建的纯单元测试——按 chunk 去重、按分数降序、编号（列表下标）从 1 开始、
 * 上限 3 条、snippet 归一化与截断、标题兜底、空输入。
 */
class CitationServiceTest {

    private static final long SHOP_ID = 2L;

    private final CitationService service = new CitationService();

    /**
     * 同一 chunkId 只保留首次出现；不同 chunk 各自成条；最多 3 条。
     */
    @Test
    void shouldDeduplicateByChunkIdKeepFirstAndLimitToThree() {
        List<ScoredChunk> chunks = List.of(
                chunk(1L, 10L, "标题A", "内容A", ScoredChunk.SOURCE_BM25),
                chunk(1L, 10L, "标题A-重复", "内容A-重复", ScoredChunk.SOURCE_KNN),
                chunk(2L, 10L, "同文档另一块", "内容A2", ScoredChunk.SOURCE_KNN),
                chunk(3L, 20L, null, "内容B", ScoredChunk.SOURCE_KNN),
                chunk(4L, 30L, "   ", "内容C", ScoredChunk.SOURCE_BM25),
                chunk(5L, 40L, "标题D", "内容D", ScoredChunk.SOURCE_BM25));

        List<Citation> citations = service.build(chunks);

        // 去重按 chunkId（不再按 docId），上限 3 条：chunk 1、2、3
        assertThat(citations).extracting(Citation::chunkId).containsExactly(1L, 2L, 3L);
        assertThat(citations).extracting(Citation::docId).containsExactly(10L, 10L, 20L);
        assertThat(citations.get(0).snippet()).isEqualTo("内容A");
        assertThat(citations.get(0).source()).isEqualTo(ScoredChunk.SOURCE_BM25);
        assertThat(citations.get(2).title()).isEqualTo("文档 20");
    }

    /**
     * 输入乱序时按分数降序重排，并把分数带进引用（编号即下标 + 1）。
     */
    @Test
    void shouldSortByScoreDescendingAndCarryScore() {
        List<ScoredChunk> chunks = List.of(
                chunkWithScore(1L, 10L, "低", "内容低", 0.21),
                chunkWithScore(2L, 20L, "高", "内容高", 0.93),
                chunkWithScore(3L, 30L, "中", "内容中", 0.55));

        List<Citation> citations = service.build(chunks);

        assertThat(citations).extracting(Citation::chunkId).containsExactly(2L, 3L, 1L);
        assertThat(citations).extracting(Citation::score).containsExactly(0.93, 0.55, 0.21);
        // 编号从 1 开始：第 1 条就是分数最高的那条
        assertThat(citations.get(0)).extracting(Citation::title).isEqualTo("高");
    }

    /**
     * 同分时保持入参顺序（稳定排序），保证引用编号与提示词注入顺序一致。
     */
    @Test
    void shouldKeepInputOrderForEqualScores() {
        List<ScoredChunk> chunks = List.of(
                chunkWithScore(7L, 70L, "第一", "内容1", 0.5),
                chunkWithScore(8L, 80L, "第二", "内容2", 0.5),
                chunkWithScore(9L, 90L, "第三", "内容3", 0.5));

        assertThat(service.build(chunks)).extracting(Citation::chunkId).containsExactly(7L, 8L, 9L);
    }

    /**
     * snippet 折叠换行与连续空白；超长内容截断到 120 字符并追加省略号。
     */
    @Test
    void shouldNormalizeWhitespaceAndTruncateLongSnippet() {
        String longContent = "字".repeat(130);
        List<ScoredChunk> chunks = List.of(
                chunk(1L, 10L, "标题A", "第一行\n\n  第二行\t第三行  ", ScoredChunk.SOURCE_BM25),
                chunk(2L, 20L, "标题B", longContent, ScoredChunk.SOURCE_BM25));

        List<Citation> citations = service.build(chunks);

        assertThat(citations.get(0).snippet()).isEqualTo("第一行 第二行 第三行");

        String snippet = citations.get(1).snippet();
        assertThat(snippet).hasSize(121);
        assertThat(snippet).startsWith("字".repeat(120));
        assertThat(snippet).endsWith("…");
    }

    /**
     * 恰好 120 字符不截断、不追加省略号。
     */
    @Test
    void shouldNotTruncateSnippetAtExactlyMaxLength() {
        String content = "a".repeat(120);
        List<Citation> citations = service.build(List.of(
                chunk(1L, 10L, "标题", content, ScoredChunk.SOURCE_BM25)));

        assertThat(citations.get(0).snippet()).isEqualTo(content);
        assertThat(citations.get(0).snippet()).hasSize(120);
    }

    /**
     * 非空标题原样保留；null 内容归一为空字符串。
     */
    @Test
    void shouldKeepNonBlankTitleAndNullContentAsEmptySnippet() {
        List<Citation> citations = service.build(List.of(
                chunk(1L, 7L, "正式标题", null, ScoredChunk.SOURCE_KNN)));

        assertThat(citations).hasSize(1);
        assertThat(citations.get(0).title()).isEqualTo("正式标题");
        assertThat(citations.get(0).snippet()).isEmpty();
        assertThat(citations.get(0).source()).isEqualTo(ScoredChunk.SOURCE_KNN);
    }

    /**
     * null 与空列表都返回空引用列表。
     */
    @Test
    void shouldReturnEmptyListForNullOrEmptyInput() {
        assertThat(service.build(null)).isEmpty();
        assertThat(service.build(List.of())).isEmpty();
    }

    private static ScoredChunk chunk(long chunkId, long docId, String title, String content, String source) {
        return chunkWithScore(chunkId, docId, title, content, 0.9, source);
    }

    private static ScoredChunk chunkWithScore(long chunkId, long docId, String title, String content, double score) {
        return chunkWithScore(chunkId, docId, title, content, score, ScoredChunk.SOURCE_RRF);
    }

    private static ScoredChunk chunkWithScore(long chunkId, long docId, String title, String content,
                                              double score, String source) {
        return new ScoredChunk(chunkId, docId, SHOP_ID, title, content, 0, score, source);
    }
}
