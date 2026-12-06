package com.localmind.ai.kb.retrieval;

import com.localmind.ai.kb.index.IndexedChunk;
import com.localmind.ai.kb.index.MemoryKbIndexService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * VR-06：memory 模式的朴素关键词检索（中英切词、命中排序、上限与来源标记）。
 */
@ExtendWith(MockitoExtension.class)
class MemoryBm25SearcherTest {

    private static final long SHOP_ID = 9L;

    @Mock
    private MemoryKbIndexService indexService;

    @InjectMocks
    private MemoryBm25Searcher searcher;

    @Test
    void shouldReturnEmptyForInvalidArgumentsWithoutTouchingIndex() {
        assertThat(searcher.search(null, "退款规定", 10)).isEmpty();
        assertThat(searcher.search(SHOP_ID, null, 10)).isEmpty();
        assertThat(searcher.search(SHOP_ID, "   ", 10)).isEmpty();
        assertThat(searcher.search(SHOP_ID, "退款规定", 0)).isEmpty();
        verifyNoInteractions(indexService);
    }

    @Test
    void shouldHitChunkContainingQueryBigramAndMarkSourceBm25() {
        when(indexService.chunksOfShop(SHOP_ID)).thenReturn(List.of(
                chunk(1L, 10L, "支持七天无理由退款，运费由商家承担。"),
                chunk(2L, 10L, "营业时间 10:00-22:00，节假日不休。")));

        List<ScoredChunk> hits = searcher.search(SHOP_ID, "退款规定", 10);

        assertThat(hits).hasSize(1);
        ScoredChunk hit = hits.get(0);
        assertThat(hit.chunkId()).isEqualTo(1L);
        assertThat(hit.docId()).isEqualTo(10L);
        assertThat(hit.shopId()).isEqualTo(SHOP_ID);
        assertThat(hit.source()).isEqualTo(ScoredChunk.SOURCE_BM25);
        assertThat(hit.score()).isPositive();
        // 内存索引不存标题，交给引用层回退为「文档 + docId」
        assertThat(hit.title()).isNull();
        verify(indexService).chunksOfShop(SHOP_ID);
    }

    @Test
    void shouldRankMoreFrequentMatchesHigherAndApplyLimit() {
        when(indexService.chunksOfShop(SHOP_ID)).thenReturn(List.of(
                chunk(3L, 20L, "退款 退款 退款 退款"),
                chunk(1L, 20L, "退款说明"),
                chunk(2L, 20L, "无关内容")));

        List<ScoredChunk> hits = searcher.search(SHOP_ID, "退款", 2);

        assertThat(hits).hasSize(2);
        assertThat(hits).extracting(ScoredChunk::chunkId).containsExactly(3L, 1L);
        assertThat(hits).extracting(ScoredChunk::score).isSortedAccordingTo(
                java.util.Comparator.reverseOrder());
    }

    @Test
    void shouldMatchAsciiWordsCaseInsensitively() {
        when(indexService.chunksOfShop(SHOP_ID)).thenReturn(List.of(
                chunk(7L, 30L, "WIFI 密码：localmind2024")));

        assertThat(searcher.search(SHOP_ID, "wifi", 5)).extracting(ScoredChunk::chunkId).containsExactly(7L);
        assertThat(searcher.search(SHOP_ID, "密码", 5)).extracting(ScoredChunk::chunkId).containsExactly(7L);
    }

    @Test
    void shouldReturnEmptyWhenNothingMatches() {
        when(indexService.chunksOfShop(SHOP_ID)).thenReturn(List.of(chunk(1L, 10L, "营业时间 10:00-22:00")));

        assertThat(searcher.search(SHOP_ID, "退款规定", 5)).isEmpty();
    }

    @Test
    void shouldTokenizeChineseBigramsAndEnglishWords() {
        assertThat(MemoryBm25Searcher.tokenize("退款规定")).containsExactly("退款", "款规", "规定");
        assertThat(MemoryBm25Searcher.tokenize("退")).containsExactly("退");
        assertThat(MemoryBm25Searcher.tokenize("Hello World")).containsExactly("hello", "world");
        // 单字母/单数字不成词
        assertThat(MemoryBm25Searcher.tokenize("a b")).isEmpty();
        assertThat(MemoryBm25Searcher.tokenize("  ")).isEmpty();
    }

    private static IndexedChunk chunk(Long chunkId, Long documentId, String content) {
        return new IndexedChunk(documentId, chunkId, SHOP_ID, 0, 1, content, new float[]{0.5f}, 0.0);
    }
}
