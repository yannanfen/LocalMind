package com.localmind.ai.kb.retrieval;

import com.localmind.ai.kb.index.EmbeddingClient;
import com.localmind.ai.kb.index.IndexedChunk;
import com.localmind.ai.kb.index.KbIndexService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * VR-06：memory 模式的 KNN 检索（查询向量化、按相似度降序、来源标记与降级边界）。
 */
@ExtendWith(MockitoExtension.class)
class MemoryKnnSearcherTest {

    private static final long SHOP_ID = 9L;

    private static final float[] QUERY_VECTOR = {0.6f, 0.8f};

    @Mock
    private KbIndexService indexService;

    @Mock
    private EmbeddingClient embeddingClient;

    @InjectMocks
    private MemoryKnnSearcher searcher;

    @Test
    void shouldReturnEmptyForInvalidArgumentsWithoutEmbedding() {
        assertThat(searcher.search(null, "退款规定", 10)).isEmpty();
        assertThat(searcher.search(SHOP_ID, null, 10)).isEmpty();
        assertThat(searcher.search(SHOP_ID, "  ", 10)).isEmpty();
        assertThat(searcher.search(SHOP_ID, "退款规定", 0)).isEmpty();
        verifyNoInteractions(embeddingClient, indexService);
    }

    @Test
    void shouldEmbedQueryAndMapHitsToScoredChunksInDescendingScore() {
        when(embeddingClient.embed(List.of("退款规定"))).thenReturn(List.of(QUERY_VECTOR));
        when(indexService.searchByVector(SHOP_ID, QUERY_VECTOR, 2)).thenReturn(List.of(
                indexedChunk(5L, 50L, "退款流程说明", 0.91),
                indexedChunk(4L, 40L, "退款到账时间", 0.72)));

        List<ScoredChunk> hits = searcher.search(SHOP_ID, " 退款规定 ", 2);

        assertThat(hits).extracting(ScoredChunk::chunkId).containsExactly(5L, 4L);
        assertThat(hits).extracting(ScoredChunk::docId).containsExactly(50L, 40L);
        assertThat(hits).allSatisfy(hit -> {
            assertThat(hit.source()).isEqualTo(ScoredChunk.SOURCE_KNN);
            assertThat(hit.shopId()).isEqualTo(SHOP_ID);
            assertThat(hit.title()).isNull();
        });
        assertThat(hits).extracting(ScoredChunk::score).containsExactly(0.91, 0.72);
        // 查询先 trim 再向量化
        verify(embeddingClient).embed(List.of("退款规定"));
    }

    @Test
    void shouldPassQueryVectorToIndexAndRespectLimitArgument() {
        when(embeddingClient.embed(any())).thenReturn(List.of(QUERY_VECTOR));
        when(indexService.searchByVector(anyLong(), any(float[].class), anyInt())).thenReturn(List.of(
                indexedChunk(1L, 10L, "A", 0.5), indexedChunk(2L, 10L, "B", 0.4), indexedChunk(3L, 10L, "C", 0.3)));

        List<ScoredChunk> hits = searcher.search(SHOP_ID, "退款", 2);

        assertThat(hits).hasSize(2);
        ArgumentCaptor<float[]> vectorCaptor = ArgumentCaptor.forClass(float[].class);
        verify(indexService).searchByVector(eq(SHOP_ID), vectorCaptor.capture(), eq(2));
        assertThat(vectorCaptor.getValue()).containsExactly(QUERY_VECTOR);
    }

    @Test
    void shouldReturnEmptyWhenEmbeddingProducesNothing() {
        when(embeddingClient.embed(any())).thenReturn(List.of());

        assertThat(searcher.search(SHOP_ID, "退款", 5)).isEmpty();
        verifyNoInteractions(indexService);
    }

    @Test
    void shouldReturnEmptyWhenIndexHasNoHits() {
        when(embeddingClient.embed(any())).thenReturn(List.of(QUERY_VECTOR));
        when(indexService.searchByVector(SHOP_ID, QUERY_VECTOR, 5)).thenReturn(List.of());

        assertThat(searcher.search(SHOP_ID, "退款", 5)).isEmpty();
    }

    @Test
    void shouldPropagateEmbeddingFailureSoRetrieverCanDegrade() {
        when(embeddingClient.embed(any())).thenThrow(new IllegalStateException("未配置 Embedding API Key"));

        assertThatThrownBy(() -> searcher.search(SHOP_ID, "退款", 5))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Embedding API Key");
        verifyNoInteractions(indexService);
    }

    private static IndexedChunk indexedChunk(Long chunkId, Long documentId, String content, double score) {
        return new IndexedChunk(documentId, chunkId, SHOP_ID, 0, 1, content, new float[]{0.5f, 0.5f}, score);
    }
}
