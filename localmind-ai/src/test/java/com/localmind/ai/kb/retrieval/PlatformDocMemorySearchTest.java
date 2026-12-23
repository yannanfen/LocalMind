package com.localmind.ai.kb.retrieval;

import com.localmind.ai.kb.index.EmbeddingClient;
import com.localmind.ai.kb.index.IndexedChunk;
import com.localmind.ai.kb.index.KbIndexService;
import com.localmind.ai.kb.index.MemoryKbIndexService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * v1.3.0：memory 模式检索在门店分块之外并入平台通用知识库（shopId=0）分块，并按 chunkId 去重。
 */
@ExtendWith(MockitoExtension.class)
class PlatformDocMemorySearchTest {

    private static final long SHOP_ID = 9L;

    private static final long PLATFORM_SHOP_ID = 0L;

    private static final float[] QUERY_VECTOR = {0.6f, 0.8f};

    @Mock
    private MemoryKbIndexService bm25Index;

    @Mock
    private KbIndexService knnIndex;

    @Mock
    private EmbeddingClient embeddingClient;

    @Test
    void bm25ShouldMergePlatformChunksAndDedupeByChunkId() {
        MemoryBm25Searcher searcher = new MemoryBm25Searcher(bm25Index);
        when(bm25Index.chunksOfShop(SHOP_ID)).thenReturn(List.of(
                chunk(1L, 10L, SHOP_ID, "本店招牌过桥米线 26 元", 0.0),
                chunk(2L, 10L, SHOP_ID, "退款说明", 0.0)));
        when(bm25Index.chunksOfShop(PLATFORM_SHOP_ID)).thenReturn(List.of(
                chunk(2L, 10L, SHOP_ID, "退款说明", 0.0),
                chunk(3L, 30L, PLATFORM_SHOP_ID, "平台退款规则：退款 退款 退款，未支付订单可直接取消。", 0.0)));

        List<ScoredChunk> hits = searcher.search(SHOP_ID, "退款", 10);

        assertThat(hits).extracting(ScoredChunk::chunkId).containsExactly(3L, 2L);
        assertThat(hits).extracting(ScoredChunk::shopId).containsExactly(PLATFORM_SHOP_ID, SHOP_ID);
        assertThat(hits).allSatisfy(hit -> assertThat(hit.source()).isEqualTo(ScoredChunk.SOURCE_BM25));
        verify(bm25Index).chunksOfShop(SHOP_ID);
        verify(bm25Index).chunksOfShop(PLATFORM_SHOP_ID);
    }

    @Test
    void bm25ShouldRespectLimitAcrossMergedCandidates() {
        MemoryBm25Searcher searcher = new MemoryBm25Searcher(bm25Index);
        when(bm25Index.chunksOfShop(SHOP_ID)).thenReturn(List.of(
                chunk(1L, 10L, SHOP_ID, "退款 退款", 0.0),
                chunk(2L, 10L, SHOP_ID, "退款说明", 0.0)));
        when(bm25Index.chunksOfShop(PLATFORM_SHOP_ID)).thenReturn(List.of(
                chunk(3L, 30L, PLATFORM_SHOP_ID, "退款 退款 退款 退款", 0.0)));

        List<ScoredChunk> hits = searcher.search(SHOP_ID, "退款", 2);

        assertThat(hits).extracting(ScoredChunk::chunkId).containsExactly(3L, 1L);
    }

    @Test
    void bm25OnPlatformShopShouldNotQueryPlatformTwice() {
        MemoryBm25Searcher searcher = new MemoryBm25Searcher(bm25Index);
        when(bm25Index.chunksOfShop(PLATFORM_SHOP_ID)).thenReturn(List.of(
                chunk(3L, 30L, PLATFORM_SHOP_ID, "平台退款规则", 0.0)));

        assertThat(searcher.search(PLATFORM_SHOP_ID, "退款", 5)).extracting(ScoredChunk::chunkId).containsExactly(3L);
        verify(bm25Index, times(1)).chunksOfShop(PLATFORM_SHOP_ID);
    }

    @Test
    void knnShouldMergeShopAndPlatformHitsDedupeAndApplyLimit() {
        MemoryKnnSearcher searcher = new MemoryKnnSearcher(knnIndex, embeddingClient);
        when(embeddingClient.embed(List.of("wifi"))).thenReturn(List.of(QUERY_VECTOR));
        when(knnIndex.searchByVector(SHOP_ID, QUERY_VECTOR, 2)).thenReturn(List.of(
                chunk(5L, 50L, SHOP_ID, "本店 wifi 密码", 0.90),
                chunk(4L, 40L, SHOP_ID, "本店营业时间", 0.70)));
        when(knnIndex.searchByVector(PLATFORM_SHOP_ID, QUERY_VECTOR, 2)).thenReturn(List.of(
                chunk(4L, 40L, SHOP_ID, "本店营业时间", 0.70),
                chunk(6L, 60L, PLATFORM_SHOP_ID, "平台 wifi 说明", 0.95)));

        List<ScoredChunk> hits = searcher.search(SHOP_ID, "wifi", 2);

        assertThat(hits).extracting(ScoredChunk::chunkId).containsExactly(6L, 5L);
        assertThat(hits).allSatisfy(hit -> assertThat(hit.source()).isEqualTo(ScoredChunk.SOURCE_KNN));
        // 查询只向量化一次，平台与门店两路检索共用查询向量
        verify(embeddingClient, times(1)).embed(any());
        verify(knnIndex).searchByVector(SHOP_ID, QUERY_VECTOR, 2);
        verify(knnIndex).searchByVector(PLATFORM_SHOP_ID, QUERY_VECTOR, 2);
    }

    @Test
    void knnOnPlatformShopShouldNotQueryPlatformTwice() {
        MemoryKnnSearcher searcher = new MemoryKnnSearcher(knnIndex, embeddingClient);
        when(embeddingClient.embed(List.of("wifi"))).thenReturn(List.of(QUERY_VECTOR));
        when(knnIndex.searchByVector(PLATFORM_SHOP_ID, QUERY_VECTOR, 3)).thenReturn(List.of(
                chunk(3L, 30L, PLATFORM_SHOP_ID, "平台 wifi 说明", 0.8)));

        assertThat(searcher.search(PLATFORM_SHOP_ID, "wifi", 3)).extracting(ScoredChunk::chunkId).containsExactly(3L);
        verify(knnIndex, never()).searchByVector(SHOP_ID, QUERY_VECTOR, 3);
    }

    private static IndexedChunk chunk(Long chunkId, Long documentId, long shopId, String content, double score) {
        return new IndexedChunk(documentId, chunkId, shopId, 0, 1, content, new float[]{0.5f, 0.5f}, score);
    }
}
