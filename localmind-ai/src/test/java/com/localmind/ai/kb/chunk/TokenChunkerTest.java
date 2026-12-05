package com.localmind.ai.kb.chunk;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class TokenChunkerTest {

    /** 每个字符算 1 token 的确定性计数器，便于精确断言切分位置。 */
    private final TokenChunker chunker = new TokenChunker(String::length);

    @Test
    void splitShouldReturnSingleChunkForShortText() {
        List<Chunk> chunks = chunker.split("hello");

        assertThat(chunks).hasSize(1);
        Chunk chunk = chunks.get(0);
        assertThat(chunk.parentIndex()).isZero();
        assertThat(chunk.childIndex()).isZero();
        assertThat(chunk.parentText()).isEqualTo("hello");
        assertThat(chunk.childText()).isEqualTo("hello");
        assertThat(chunk.tokenCount()).isEqualTo(5);
    }

    @Test
    void splitShouldReturnEmptyListForNullOrBlankText() {
        assertThat(chunker.split(null)).isEmpty();
        assertThat(chunker.split("")).isEmpty();
        assertThat(chunker.split("  \n\t ")).isEmpty();
    }

    @Test
    void splitShouldHonorParent1200AndParentOverlap180() {
        String text = "a".repeat(2400);

        List<Chunk> chunks = chunker.split(text);

        List<String> parents = distinctParents(chunks);
        assertThat(parents).hasSize(3);
        assertThat(parents.get(0)).hasSize(TokenChunker.PARENT_TOKENS);
        assertThat(parents.get(0)).isEqualTo(text.substring(0, 1200));
        assertThat(parents.get(1)).isEqualTo(text.substring(1020, 2220));
        assertThat(parents.get(2)).isEqualTo(text.substring(2040));
        // 父块间重叠 180 token
        assertThat(parents.get(0).substring(1200 - TokenChunker.PARENT_OVERLAP))
                .isEqualTo(parents.get(1).substring(0, TokenChunker.PARENT_OVERLAP));
        assertThat(chunks).hasSize(12);
    }

    @Test
    void splitShouldHonorChild300AndChildOverlap45() {
        String text = "a".repeat(1200);

        List<Chunk> chunks = chunker.split(text);

        assertThat(chunks).hasSize(5);
        Chunk first = chunks.get(0);
        Chunk second = chunks.get(1);
        assertThat(first.childText()).hasSize(TokenChunker.CHILD_TOKENS);
        assertThat(second.childText()).hasSize(300);
        assertThat(second.childText()).isEqualTo(first.parentText().substring(255, 555));
        assertThat(second.childText().substring(0, TokenChunker.CHILD_OVERLAP))
                .isEqualTo(first.childText().substring(300 - TokenChunker.CHILD_OVERLAP));
        assertThat(chunks).extracting(Chunk::childIndex).containsExactly(0, 1, 2, 3, 4);
    }

    @Test
    void splitShouldKeepChildrenInsideParentsAndCountTokensConsistently() {
        String text = "a".repeat(2400);

        for (Chunk chunk : chunker.split(text)) {
            assertThat(chunk.parentText()).contains(chunk.childText());
            assertThat(chunk.parentText()).isNotBlank();
            assertThat(chunk.childText()).isNotBlank();
            assertThat(chunk.tokenCount()).isEqualTo(chunk.childText().length());
            assertThat(chunk.tokenCount()).isLessThanOrEqualTo(TokenChunker.CHILD_TOKENS);
        }
    }

    @Test
    void splitShouldNotLoseTailContentOnExactBoundary() {
        String text = "a".repeat(2401);

        List<String> parents = distinctParents(chunker.split(text));

        assertThat(parents.get(parents.size() - 1)).endsWith("a");
        assertThat(parents.get(parents.size() - 1)).isEqualTo(text.substring(2040));
        assertThat(parents.get(parents.size() - 1)).hasSize(361);
    }

    @Test
    void splitShouldHardCutLongParagraphWithoutPunctuation() {
        String text = "b".repeat(5000);

        List<Chunk> chunks = chunker.split(text);

        assertThat(chunks).isNotEmpty();
        assertThat(chunks.get(0).parentText()).startsWith("b");
        assertThat(chunks.get(chunks.size() - 1).parentText()).endsWith("b");
        assertThat(distinctParents(chunks)).allSatisfy(parent ->
                assertThat(parent).hasSizeLessThanOrEqualTo(TokenChunker.PARENT_TOKENS));
        assertThat(chunks).allSatisfy(chunk ->
                assertThat(chunk.childText()).isNotBlank());
        // 末块必须包含最后一个字符，不能因取整丢内容
        assertThat(chunks.get(chunks.size() - 1).childText()).endsWith("b");
    }

    @Test
    void splitShouldCutChildAtSentenceEndWhenBoundaryIsPastHalfWindow() {
        String text = "中".repeat(200) + "。" + "中".repeat(100);

        List<Chunk> chunks = chunker.split(text);

        assertThat(chunks).hasSize(2);
        Chunk first = chunks.get(0);
        assertThat(first.childText()).endsWith("。");
        assertThat(first.childText()).hasSize(201);
        assertThat(first.tokenCount()).isEqualTo(201);
        assertThat(chunks.get(1).childText()).isEqualTo(first.parentText().substring(156));
        // 句末截断不应丢字：两个子块覆盖父块全文
        assertThat(first.parentText()).startsWith(first.childText().substring(0, 150));
    }

    @Test
    void splitShouldIgnoreSentenceBoundaryTooEarlyInWindow() {
        String text = "中".repeat(100) + "。" + "中".repeat(400);

        List<Chunk> chunks = chunker.split(text);

        Chunk first = chunks.get(0);
        // 句号在 101 token，不足窗口一半（150），应硬切到 300
        assertThat(first.childText()).hasSize(TokenChunker.CHILD_TOKENS);
        assertThat(first.childText()).doesNotEndWith("。");
        assertThat(first.tokenCount()).isEqualTo(TokenChunker.CHILD_TOKENS);
    }

    @Test
    void splitShouldPreferNewlineBoundaryForLongMultilineText() {
        String paragraph = "中".repeat(250) + "\n";
        String text = paragraph.repeat(10);

        List<Chunk> chunks = chunker.split(text);

        assertThat(chunks).isNotEmpty();
        assertThat(chunks.get(0).childText()).endsWith("\n");
        assertThat(chunks).allSatisfy(chunk ->
                assertThat(chunk.childText().length()).isLessThanOrEqualTo(300));
    }

    @Test
    void estimateCounterShouldFollowDocumentedRatio() {
        TokenCounter counter = new EstimateTokenCounter();

        assertThat(counter.count(null)).isZero();
        assertThat(counter.count("")).isZero();
        assertThat(counter.count("  \n ")).isZero();
        assertThat(counter.count("中文")).isEqualTo(2);
        assertThat(counter.count("hello")).isEqualTo(2);
        assertThat(counter.count("hello world")).isEqualTo(4);
        assertThat(counter.count("中文abc")).isEqualTo(3);
    }

    private static List<String> distinctParents(List<Chunk> chunks) {
        return chunks.stream()
                .collect(Collectors.toMap(Chunk::parentIndex, Chunk::parentText, (left, right) -> left,
                        java.util.LinkedHashMap::new))
                .values()
                .stream()
                .toList();
    }
}
