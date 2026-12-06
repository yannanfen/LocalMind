package com.localmind.ai.rag;

import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.retrieval.Bm25Searcher;
import com.localmind.ai.kb.retrieval.KnnSearcher;
import com.localmind.ai.kb.retrieval.RrfFuser;
import com.localmind.ai.kb.retrieval.ScoredChunk;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 检索编排的纯单元测试（无 Spring 上下文、无 ES）。
 *
 * <p>用真实 {@link RrfFuser}/{@link CitationService}/{@link AnswerGuard} 验证编排结果，
 * 只 mock 检索端口与联网兜底；覆盖参数校验、两路融合、阈值过滤、截断、单路降级、
 * 门店透传、联网兜底与引用对齐。
 */
class RetrieverServiceTest {

    private static final long SHOP_ID = 3L;

    private Bm25Searcher bm25Searcher;
    private KnnSearcher knnSearcher;
    private WebSearchService webSearchService;
    private AiProperties properties;
    private RetrieverService service;

    @BeforeEach
    void setUp() {
        bm25Searcher = mock(Bm25Searcher.class);
        knnSearcher = mock(KnnSearcher.class);
        webSearchService = mock(WebSearchService.class);
        properties = new AiProperties();
        // RRF 分数量纲约 0.016，默认 0.65 会全部过滤；常规用例把阈值降到 0 以便观察融合结果。
        properties.getRetrieval().setMinScore(0.0);
        service = new RetrieverService(bm25Searcher, knnSearcher, new RrfFuser(),
                new CitationService(), new AnswerGuard(), webSearchService, properties,
                Runnable::run);
    }

    /**
     * null 与空白查询都应抛 PARAM_INVALID，且不触发任何检索。
     */
    @Test
    void blankQueryShouldThrowParamInvalid() {
        assertThatThrownBy(() -> service.retrieve(SHOP_ID, null))
                .isInstanceOf(BizException.class)
                .hasMessage("查询内容不能为空")
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> service.retrieve(SHOP_ID, "   "))
                .isInstanceOf(BizException.class)
                .hasMessage("查询内容不能为空");

        verifyNoInteractions(bm25Searcher, knnSearcher, webSearchService);
    }

    /**
     * 两路结果应经 RRF 融合；候选条数为 max(topK*2, 10)，查询需 trim 后下传。
     */
    @Test
    void shouldFuseBothPathsWithWidenedCandidateLimit() {
        properties.getRetrieval().setTopK(8);
        when(bm25Searcher.search(SHOP_ID, "退款", 16)).thenReturn(List.of(
                chunk(1L, 10L, "bm25-a", ScoredChunk.SOURCE_BM25),
                chunk(2L, 20L, "bm25-b", ScoredChunk.SOURCE_BM25)));
        when(knnSearcher.search(SHOP_ID, "退款", 16)).thenReturn(List.of(
                chunk(2L, 20L, "knn-b", ScoredChunk.SOURCE_KNN),
                chunk(3L, 30L, "knn-c", ScoredChunk.SOURCE_KNN)));

        RetrievalResult result = service.retrieve(SHOP_ID, "  退款  ");

        assertThat(result.chunks()).extracting(ScoredChunk::chunkId).containsExactly(2L, 1L, 3L);
        assertThat(result.chunks()).allSatisfy(item ->
                assertThat(item.source()).isEqualTo(ScoredChunk.SOURCE_RRF));
        assertThat(result.refused()).isFalse();
        assertThat(result.refusalReason()).isNull();
    }

    /**
     * 融合结果超过 topK 时只保留前 topK 条，且保持分数降序。
     */
    @Test
    void shouldTruncateFusedResultsToTopK() {
        properties.getRetrieval().setTopK(2);
        when(bm25Searcher.search(SHOP_ID, "发票", 10)).thenReturn(List.of(
                chunk(1L, 10L, "a", ScoredChunk.SOURCE_BM25),
                chunk(2L, 20L, "b", ScoredChunk.SOURCE_BM25),
                chunk(3L, 30L, "c", ScoredChunk.SOURCE_BM25),
                chunk(4L, 40L, "d", ScoredChunk.SOURCE_BM25)));
        when(knnSearcher.search(SHOP_ID, "发票", 10)).thenReturn(List.of());

        RetrievalResult result = service.retrieve(SHOP_ID, "发票");

        assertThat(result.chunks()).extracting(ScoredChunk::chunkId).containsExactly(1L, 2L);
        assertThat(result.chunks().get(0).score()).isGreaterThan(result.chunks().get(1).score());
    }

    /**
     * KNN 全部低于阈值且 BM25 无命中时结果为空、拒答 LOW_CONFIDENCE。
     */
    @Test
    void shouldFilterBelowThresholdAndRefuseWithLowConfidence() {
        properties.getRetrieval().setMinScore(0.9);
        when(bm25Searcher.search(SHOP_ID, "退货", 10)).thenReturn(List.of());
        when(knnSearcher.search(SHOP_ID, "退货", 10)).thenReturn(List.of(
                knnChunk(1L, 10L, 0.4)));

        RetrievalResult result = service.retrieve(SHOP_ID, "退货");

        assertThat(result.chunks()).isEmpty();
        assertThat(result.citations()).isEmpty();
        assertThat(result.refused()).isTrue();
        assertThat(result.refusalReason()).isEqualTo(AnswerGuard.REASON_LOW_CONFIDENCE);
        verifyNoInteractions(webSearchService);
    }

    /**
     * KNN 低于阈值但 BM25 有关键字命中时仍返回 BM25 结果：阈值只约束向量相似度。
     */
    @Test
    void shouldKeepBm25HitsWhenKnnIsBelowThreshold() {
        properties.getRetrieval().setMinScore(0.9);
        when(bm25Searcher.search(SHOP_ID, "退货", 10)).thenReturn(List.of(
                chunk(1L, 10L, "退货政策", ScoredChunk.SOURCE_BM25)));
        when(knnSearcher.search(SHOP_ID, "退货", 10)).thenReturn(List.of(
                knnChunk(2L, 20L, 0.3)));

        RetrievalResult result = service.retrieve(SHOP_ID, "退货");

        assertThat(result.chunks()).extracting(ScoredChunk::chunkId).containsExactly(1L);
        assertThat(result.refused()).isFalse();
    }

    /**
     * 本地无结果且开关打开时走联网兜底；联网结果不再做 min-score 过滤，且不标记拒答。
     */
    @Test
    void shouldFallBackToWebSearchWhenLocalResultsAreEmpty() {
        properties.getWebSearch().setEnabled(true);
        when(bm25Searcher.search(SHOP_ID, "营业时间", 10)).thenReturn(List.of());
        when(knnSearcher.search(SHOP_ID, "营业时间", 10)).thenReturn(List.of());
        when(webSearchService.search("营业时间", 5)).thenReturn(List.of(
                webChunk(101L, 1001L),
                webChunk(102L, 1002L)));

        RetrievalResult result = service.retrieve(SHOP_ID, "营业时间");

        assertThat(result.chunks()).extracting(ScoredChunk::chunkId).containsExactly(101L, 102L);
        assertThat(result.citations()).hasSize(2);
        assertThat(result.refused()).isFalse();
        assertThat(result.refusalReason()).isNull();
        verify(webSearchService).search("营业时间", 5);
    }

    /**
     * 本地与联网都没有结果时拒答，原因 NO_EVIDENCE。
     */
    @Test
    void shouldRefuseWithNoEvidenceWhenEverythingIsEmpty() {
        when(bm25Searcher.search(SHOP_ID, "不存在的问题", 10)).thenReturn(List.of());
        when(knnSearcher.search(SHOP_ID, "不存在的问题", 10)).thenReturn(List.of());

        RetrievalResult result = service.retrieve(SHOP_ID, "不存在的问题");

        assertThat(result.chunks()).isEmpty();
        assertThat(result.citations()).isEmpty();
        assertThat(result.refused()).isTrue();
        assertThat(result.refusalReason()).isEqualTo(AnswerGuard.REASON_NO_EVIDENCE);
    }

    /**
     * BM25 抛 RuntimeException 时降级为空路，KNN 结果仍能返回。
     */
    @Test
    void shouldDegradeToKnnWhenBm25Fails() {
        when(bm25Searcher.search(SHOP_ID, "活动", 10))
                .thenThrow(new IllegalStateException("es bm25 down"));
        when(knnSearcher.search(SHOP_ID, "活动", 10)).thenReturn(List.of(
                chunk(5L, 50L, "knn-hit", ScoredChunk.SOURCE_KNN)));

        RetrievalResult result = service.retrieve(SHOP_ID, "活动");

        assertThat(result.chunks()).extracting(ScoredChunk::chunkId).containsExactly(5L);
        assertThat(result.refused()).isFalse();
    }

    /**
     * KNN 抛 RuntimeException 时降级为空路，BM25 结果仍能返回。
     */
    @Test
    void shouldDegradeToBm25WhenKnnFails() {
        when(bm25Searcher.search(SHOP_ID, "停车", 10)).thenReturn(List.of(
                chunk(6L, 60L, "bm25-hit", ScoredChunk.SOURCE_BM25)));
        when(knnSearcher.search(SHOP_ID, "停车", 10))
                .thenThrow(new IllegalStateException("embedding timeout"));

        RetrievalResult result = service.retrieve(SHOP_ID, "停车");

        assertThat(result.chunks()).extracting(ScoredChunk::chunkId).containsExactly(6L);
        assertThat(result.refused()).isFalse();
    }

    /**
     * shopId 与候选条数应原样透传给两路检索。
     */
    @Test
    void shouldPassShopIdToBothSearchers() {
        when(bm25Searcher.search(99L, "门店问题", 10)).thenReturn(List.of());
        when(knnSearcher.search(99L, "门店问题", 10)).thenReturn(List.of());

        service.retrieve(99L, "门店问题");

        verify(bm25Searcher).search(99L, "门店问题", 10);
        verify(knnSearcher).search(99L, "门店问题", 10);
    }

    /**
     * 本地已有通过阈值的结果时不得再调用联网兜底。
     */
    @Test
    void shouldNotCallWebSearchWhenLocalResultsExist() {
        properties.getWebSearch().setEnabled(true);
        when(bm25Searcher.search(SHOP_ID, "菜单", 10)).thenReturn(List.of(
                chunk(7L, 70L, "菜单", ScoredChunk.SOURCE_BM25)));
        when(knnSearcher.search(SHOP_ID, "菜单", 10)).thenReturn(List.of());

        RetrievalResult result = service.retrieve(SHOP_ID, "菜单");

        assertThat(result.chunks()).hasSize(1);
        assertThat(result.refused()).isFalse();
        verifyNoInteractions(webSearchService);
    }

    /**
     * 引用条数与 chunk 一致（文档互不重复时），且顺序与分数降序一致。
     */
    @Test
    void shouldBuildOneCitationPerChunkWhenDocumentsAreDistinct() {
        when(bm25Searcher.search(SHOP_ID, "会员", 10)).thenReturn(List.of(
                chunk(11L, 101L, "会员规则", ScoredChunk.SOURCE_BM25),
                chunk(12L, 102L, "积分规则", ScoredChunk.SOURCE_BM25),
                chunk(13L, 103L, "等级规则", ScoredChunk.SOURCE_BM25)));
        when(knnSearcher.search(SHOP_ID, "会员", 10)).thenReturn(List.of());

        RetrievalResult result = service.retrieve(SHOP_ID, "会员");

        assertThat(result.citations()).extracting(Citation::docId).containsExactly(101L, 102L, 103L);
        assertThat(result.chunks()).hasSize(result.citations().size());
    }

    /**
     * 单路超时（默认 800ms）应按空结果降级，另一路结果仍然返回。
     */
    @Test
    void shouldDegradeWhenOnePathTimesOut() {
        properties.getRetrieval().setTimeout(java.time.Duration.ofMillis(30));
        when(bm25Searcher.search(SHOP_ID, "营业", 10)).thenReturn(List.of(
                chunk(8L, 80L, "营业时间", ScoredChunk.SOURCE_BM25)));
        when(knnSearcher.search(SHOP_ID, "营业", 10)).thenAnswer(invocation -> {
            Thread.sleep(300);
            return List.of(knnChunk(9L, 90L, 0.9));
        });
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            RetrieverService parallel = new RetrieverService(bm25Searcher, knnSearcher, new RrfFuser(),
                    new CitationService(), new AnswerGuard(), webSearchService, properties, pool);
            RetrievalResult result = parallel.retrieve(SHOP_ID, "营业");

            assertThat(result.chunks()).extracting(ScoredChunk::chunkId).containsExactly(8L);
            assertThat(result.refused()).isFalse();
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * 其他门店无召回：检索应带 shopId 下传，两路都空时拒答。
     */
    @Test
    void shouldRefuseWhenOtherShopHasNoEvidence() {
        when(bm25Searcher.search(99L, "跨店问题", 10)).thenReturn(List.of());
        when(knnSearcher.search(99L, "跨店问题", 10)).thenReturn(List.of());

        RetrievalResult result = service.retrieve(99L, "跨店问题");

        assertThat(result.chunks()).isEmpty();
        assertThat(result.refused()).isTrue();
        assertThat(result.refusalReason()).isEqualTo(AnswerGuard.REASON_NO_EVIDENCE);
        verify(bm25Searcher).search(99L, "跨店问题", 10);
        verify(knnSearcher).search(99L, "跨店问题", 10);
    }

    /**
     * VR-08：KNN 分数恰好等于 minScore 时视为命中（阈值语义是 >=），不得拒答。
     */
    @Test
    void shouldKeepKnnHitExactlyAtMinScoreBoundary() {
        properties.getRetrieval().setMinScore(0.65);
        when(bm25Searcher.search(SHOP_ID, "押金", 10)).thenReturn(List.of());
        when(knnSearcher.search(SHOP_ID, "押金", 10)).thenReturn(List.of(
                knnChunk(22L, 220L, 0.65)));

        RetrievalResult result = service.retrieve(SHOP_ID, "押金");

        assertThat(result.refused()).isFalse();
        assertThat(result.refusalReason()).isNull();
        assertThat(result.chunks()).extracting(ScoredChunk::chunkId).containsExactly(22L);
    }

    /**
     * VR-08：BM25 故障降级后仅剩低于阈值的向量候选，应判 LOW_CONFIDENCE 而不是 NO_EVIDENCE。
     */
    @Test
    void shouldRefuseWithLowConfidenceWhenOnlyDegradedSubThresholdVectorsExist() {
        properties.getRetrieval().setMinScore(0.65);
        when(bm25Searcher.search(SHOP_ID, "退押金", 10))
                .thenThrow(new IllegalStateException("es bm25 down"));
        when(knnSearcher.search(SHOP_ID, "退押金", 10)).thenReturn(List.of(
                knnChunk(21L, 210L, 0.2)));

        RetrievalResult result = service.retrieve(SHOP_ID, "退押金");

        assertThat(result.chunks()).isEmpty();
        assertThat(result.citations()).isEmpty();
        assertThat(result.refused()).isTrue();
        assertThat(result.refusalReason()).isEqualTo(AnswerGuard.REASON_LOW_CONFIDENCE);
    }

    private static ScoredChunk chunk(long chunkId, long docId, String content, String source) {
        return new ScoredChunk(chunkId, docId, SHOP_ID, "标题" + docId, content, 0, 0.0, source);
    }

    private static ScoredChunk knnChunk(long chunkId, long docId, double score) {
        return new ScoredChunk(chunkId, docId, SHOP_ID, "标题" + docId, "向量内容", 0, score,
                ScoredChunk.SOURCE_KNN);
    }

    private static ScoredChunk webChunk(long chunkId, long docId) {
        return new ScoredChunk(chunkId, docId, SHOP_ID, "网页" + docId, "网页内容" + docId, 0, 0.9, "WEB");
    }
}
