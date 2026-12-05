package com.localmind.ai.rag;

import com.localmind.ai.kb.retrieval.ScoredChunk;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 引用构建的纯单元测试：去重、上限、snippet 归一化与截断、标题兜底、空输入。
 */
class CitationServiceTest {

    private static final long SHOP_ID = 2L;

    private final CitationService service = new CitationService();

    /**
     * 同一 docId 只保留首次出现，且最多 3 条；title 空白回退、source 透传。
     */
    @Test
    void shouldDeduplicateByDocIdKeepFirstAndLimitToThree() {
        List<ScoredChunk> chunks = List.of(
                chunk(1L, 10L, "标题A", "内容A", ScoredChunk.SOURCE_BM25),
                chunk(2L, 10L, "标题A-重复", "内容A-重复", ScoredChunk.SOURCE_KNN),
                chunk(3L, 20L, null, "内容B", ScoredChunk.SOURCE_KNN),
                chunk(4L, 30L, "   ", "内容C", ScoredChunk.SOURCE_BM25),
                chunk(5L, 40L, "标题D", "内容D", ScoredChunk.SOURCE_BM25));

        List<Citation> citations = service.build(chunks);

        assertThat(citations).extracting(Citation::docId).containsExactly(10L, 20L, 30L);
        assertThat(citations).extracting(Citation::chunkId).containsExactly(1L, 3L, 4L);
        assertThat(citations.get(0).snippet()).isEqualTo("内容A");
        assertThat(citations.get(0).source()).isEqualTo(ScoredChunk.SOURCE_BM25);
        assertThat(citations.get(1).title()).isEqualTo("文档 20");
        assertThat(citations.get(2).title()).isEqualTo("文档 30");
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
        return new ScoredChunk(chunkId, docId, SHOP_ID, title, content, 0, 0.9, source);
    }
}
