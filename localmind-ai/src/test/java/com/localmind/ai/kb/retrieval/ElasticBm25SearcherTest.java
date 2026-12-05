package com.localmind.ai.kb.retrieval;

import com.localmind.ai.config.AiProperties;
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
 * BM25 召回器的纯 Mockito 单测：不建立任何 ES 连接，只验证查询形状、命中映射与 size 传递。
 */
@ExtendWith(MockitoExtension.class)
class ElasticBm25SearcherTest {

    @Mock
    private ElasticsearchOperations operations;

    @Mock
    private SearchHits<KbChunkEsDocument> searchHits;

    private ElasticBm25Searcher searcher() {
        AiProperties properties = new AiProperties();
        properties.getEs().setIndex("localmind_kb_test");
        return new ElasticBm25Searcher(operations, properties);
    }

    /**
     * 查询必须是 content 上的 match，并带 3 段 filter（shop_id / visibility / effective_at），
     * size 由 PageRequest 传递；索引名取配置而非注解默认值。
     */
    @Test
    void shouldBuildMatchQueryWithScopeFiltersAndLimit() {
        stubSearch(List.of());

        searcher().search(3L, "西湖 民宿", 20);

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<IndexCoordinates> indexCaptor = ArgumentCaptor.forClass(IndexCoordinates.class);
        verify(operations).search(queryCaptor.capture(), eq(KbChunkEsDocument.class), indexCaptor.capture());
        assertThat(indexCaptor.getValue().getIndexName()).isEqualTo("localmind_kb_test");

        NativeQuery nativeQuery = (NativeQuery) queryCaptor.getValue();
        var matchQuery = nativeQuery.getQuery();
        assertThat(matchQuery.isMatch()).isTrue();
        assertThat(matchQuery.match().field()).isEqualTo("content");
        assertThat(matchQuery.match().query().stringValue()).isEqualTo("西湖 民宿");

        var filter = nativeQuery.getFilter();
        assertThat(filter.isBool()).isTrue();
        var clauses = filter.bool().filter();
        assertThat(clauses).hasSize(3);

        var shopClause = clauses.get(0);
        assertThat(shopClause.isTerm()).isTrue();
        assertThat(shopClause.term().field()).isEqualTo("shop_id");
        assertThat(shopClause.term().value().longValue()).isEqualTo(3L);

        var visibilityClause = clauses.get(1);
        assertThat(visibilityClause.isBool()).isTrue();
        assertThat(visibilityClause.bool().should())
                .extracting(should -> should.term().value().stringValue())
                .containsExactlyInAnyOrder("public", "merchant");

        var effectiveClause = clauses.get(2);
        assertThat(effectiveClause.isRange()).isTrue();
        assertThat(effectiveClause.range().isDate()).isTrue();
        assertThat(effectiveClause.range().date().field()).isEqualTo("effective_at");
        assertThat(effectiveClause.range().date().lte()).isNotNull();

        assertThat(nativeQuery.getPageable().getPageSize()).isEqualTo(20);
    }

    /**
     * ES 字段到 ScoredChunk 的映射：chunkId 取 _id；_id 非数字时回退 chunk_id；
     * docId 缺失时回退 chunkId；title 用 docId 兜底。
     */
    @Test
    void shouldMapSearchHitsToScoredChunks() {
        KbChunkEsDocument full = new KbChunkEsDocument();
        full.setDocId(7L);
        full.setChunkId(101L);
        full.setShopId(3L);
        full.setParentIndex(2);
        full.setContent("庭院房，含双早");

        @SuppressWarnings("unchecked")
        SearchHit<KbChunkEsDocument> first = mock(SearchHit.class);
        when(first.getId()).thenReturn("101");
        when(first.getContent()).thenReturn(full);
        when(first.getScore()).thenReturn(1.75f);

        KbChunkEsDocument partial = new KbChunkEsDocument();
        partial.setChunkId(55L);

        @SuppressWarnings("unchecked")
        SearchHit<KbChunkEsDocument> second = mock(SearchHit.class);
        when(second.getId()).thenReturn("7-0");
        when(second.getContent()).thenReturn(partial);
        when(second.getScore()).thenReturn(0.5f);

        stubSearch(List.of(first, second));

        List<ScoredChunk> result = searcher().search(3L, "庭院", 5);

        assertThat(result).hasSize(2);
        assertThat(result.get(0).chunkId()).isEqualTo(101L);
        assertThat(result.get(0).docId()).isEqualTo(7L);
        assertThat(result.get(0).shopId()).isEqualTo(3L);
        assertThat(result.get(0).title()).isEqualTo("7");
        assertThat(result.get(0).content()).isEqualTo("庭院房，含双早");
        assertThat(result.get(0).parentIndex()).isEqualTo(2);
        assertThat(result.get(0).score()).isEqualTo(1.75);
        assertThat(result.get(0).source()).isEqualTo(ScoredChunk.SOURCE_BM25);

        assertThat(result.get(1).chunkId()).isEqualTo(55L);
        assertThat(result.get(1).docId()).isEqualTo(55L);
        assertThat(result.get(1).shopId()).isNull();
        assertThat(result.get(1).title()).isEqualTo("55");
        assertThat(result.get(1).content()).isEmpty();
        assertThat(result.get(1).parentIndex()).isZero();
    }

    /**
     * limit 必须转换为 NativeQuery 的 page size（ES 的 size），而不是被忽略。
     */
    @Test
    void shouldPassLimitAsPageSize() {
        stubSearch(List.of());

        searcher().search(9L, "早餐", 7);

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(operations).search(queryCaptor.capture(), eq(KbChunkEsDocument.class), any(IndexCoordinates.class));
        NativeQuery nativeQuery = (NativeQuery) queryCaptor.getValue();
        assertThat(nativeQuery.getPageable().getPageSize()).isEqualTo(7);
        assertThat(nativeQuery.getPageable().getOffset()).isZero();
    }

    private void stubSearch(List<SearchHit<KbChunkEsDocument>> hits) {
        when(operations.search(any(Query.class), eq(KbChunkEsDocument.class), any(IndexCoordinates.class)))
                .thenReturn(searchHits);
        when(searchHits.getSearchHits()).thenReturn(hits);
    }
}
