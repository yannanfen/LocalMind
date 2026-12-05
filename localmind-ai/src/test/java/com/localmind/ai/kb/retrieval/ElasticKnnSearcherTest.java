package com.localmind.ai.kb.retrieval;

import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.index.EmbeddingClient;
import com.localmind.ai.kb.index.KbChunkEsDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.data.elasticsearch.core.query.Query;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * KNN 召回器的纯 Mockito 单测：不建立任何 ES 连接、不调用真实 embedding 服务。
 *
 * <p>覆盖：knn 字段/num_candidates/filter 形状、查询向量与命中映射、limit 到 k 的传递。
 */
@ExtendWith(MockitoExtension.class)
class ElasticKnnSearcherTest {

    @Mock
    private ElasticsearchOperations operations;

    @Mock
    private EmbeddingClient embeddingClient;

    @Mock
    private SearchHits<KbChunkEsDocument> searchHits;

    private ElasticKnnSearcher searcher() {
        AiProperties properties = new AiProperties();
        properties.getEs().setIndex("localmind_kb_test");
        return new ElasticKnnSearcher(operations, embeddingClient, properties);
    }

    /**
     * knn 查询必须落在 content_vector 上，k=limit、num_candidates=100，
     * 并把同一套 shop/visibility/effective_at 过滤下推到 knn 的 filter。
     */
    @Test
    void shouldBuildKnnSearchWithCandidatesAndScopeFilter() {
        when(embeddingClient.embed(List.of("西湖 民宿"))).thenReturn(List.of(new float[]{0.1f, 0.2f, 0.3f}));
        stubSearch(List.of());

        searcher().search(3L, "西湖 民宿", 20);

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<IndexCoordinates> indexCaptor = ArgumentCaptor.forClass(IndexCoordinates.class);
        verify(operations).search(queryCaptor.capture(), eq(KbChunkEsDocument.class), indexCaptor.capture());
        assertThat(indexCaptor.getValue().getIndexName()).isEqualTo("localmind_kb_test");

        NativeQuery nativeQuery = (NativeQuery) queryCaptor.getValue();
        assertThat(nativeQuery.getKnnSearches()).hasSize(1);
        var knn = nativeQuery.getKnnSearches().get(0);
        assertThat(knn.field()).isEqualTo("content_vector");
        assertThat(knn.k()).isEqualTo(20);
        assertThat(knn.numCandidates()).isEqualTo(100);
        assertThat(knn.queryVector()).containsExactly(0.1f, 0.2f, 0.3f);

        assertThat(knn.filter()).hasSize(1);
        var filter = knn.filter().get(0);
        assertThat(filter.isBool()).isTrue();
        var clauses = filter.bool().filter();
        assertThat(clauses).hasSize(3);
        assertThat(clauses.get(0).term().field()).isEqualTo("shop_id");
        assertThat(clauses.get(0).term().value().longValue()).isEqualTo(3L);
        assertThat(clauses.get(1).isBool()).isTrue();
        assertThat(clauses.get(1).bool().should()).hasSize(2);
        assertThat(clauses.get(2).range().date().field()).isEqualTo("effective_at");

        assertThat(nativeQuery.getPageable().getPageSize()).isEqualTo(20);
        verify(embeddingClient).embed(List.of("西湖 民宿"));
    }

    /**
     * 查询文本先向量化，命中按 ScoredChunk 映射，source=KNN；chunkId 取 _id、docId 取字段。
     */
    @Test
    void shouldEmbedQueryAndMapHits() {
        when(embeddingClient.embed(List.of("庭院"))).thenReturn(List.of(new float[]{0.4f, 0.5f}));

        KbChunkEsDocument document = new KbChunkEsDocument();
        document.setDocId(7L);
        document.setChunkId(101L);
        document.setShopId(3L);
        document.setParentIndex(1);
        document.setContent("庭院房，含双早");

        @SuppressWarnings("unchecked")
        SearchHit<KbChunkEsDocument> hit = mock(SearchHit.class);
        when(hit.getId()).thenReturn("101");
        when(hit.getContent()).thenReturn(document);
        when(hit.getScore()).thenReturn(0.75f);
        stubSearch(List.of(hit));

        List<ScoredChunk> result = searcher().search(3L, "庭院", 5);

        assertThat(result).singleElement().satisfies(chunk -> {
            assertThat(chunk.chunkId()).isEqualTo(101L);
            assertThat(chunk.docId()).isEqualTo(7L);
            assertThat(chunk.shopId()).isEqualTo(3L);
            assertThat(chunk.title()).isEqualTo("7");
            assertThat(chunk.content()).isEqualTo("庭院房，含双早");
            assertThat(chunk.parentIndex()).isEqualTo(1);
            assertThat(chunk.score()).isEqualTo(0.75);
            assertThat(chunk.source()).isEqualTo(ScoredChunk.SOURCE_KNN);
        });
        verify(embeddingClient).embed(List.of("庭院"));
    }

    /**
     * limit 同时决定 knn 的 k 与 page size，避免召回数与最终返回数不一致。
     */
    @Test
    void shouldPassLimitAsKAndPageSize() {
        when(embeddingClient.embed(List.of("早餐"))).thenReturn(List.of(new float[]{0.6f}));
        stubSearch(List.of());

        searcher().search(9L, "早餐", 7);

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(operations).search(queryCaptor.capture(), eq(KbChunkEsDocument.class), any(IndexCoordinates.class));
        NativeQuery nativeQuery = (NativeQuery) queryCaptor.getValue();
        assertThat(nativeQuery.getKnnSearches().get(0).k()).isEqualTo(7);
        assertThat(nativeQuery.getPageable().getPageSize()).isEqualTo(7);
    }

    private void stubSearch(List<SearchHit<KbChunkEsDocument>> hits) {
        when(operations.search(any(Query.class), eq(KbChunkEsDocument.class), any(IndexCoordinates.class)))
                .thenReturn(searchHits);
        when(searchHits.getSearchHits()).thenReturn(hits);
    }
}
