package com.localmind.ai.kb.index;

import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.data.elasticsearch.core.query.DeleteQuery;
import org.springframework.data.elasticsearch.core.query.IndexQuery;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ES 实现的纯 Mockito 单测：不建立任何 ES 连接，只验证写入/删除指令的形状与 mapping 常量。
 */
@ExtendWith(MockitoExtension.class)
class ElasticKbIndexServiceTest {

    @Mock
    private ElasticsearchOperations operations;

    private ElasticKbIndexService service() {
        AiProperties properties = new AiProperties();
        properties.getEs().setIndex("localmind_kb_test");
        return new ElasticKbIndexService(operations, properties);
    }

    @Test
    void shouldBulkIndexAllChunksWithMappedFields() {
        when(operations.bulkIndex(anyList(), any(IndexCoordinates.class))).thenReturn(List.of());
        KbDocument document = document(7L, 3L);
        KbChunk parent = chunk(100L, 7L, 3L, 0, "parent");
        KbChunk child = chunk(101L, 7L, 3L, 1, "child");

        service().index(document, List.of(parent, child),
                List.of(new float[]{0.1f, 0.2f}, new float[]{0.3f, 0.4f}));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<IndexQuery>> captor = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<IndexCoordinates> coordinates = ArgumentCaptor.forClass(IndexCoordinates.class);
        verify(operations).bulkIndex(captor.capture(), coordinates.capture());
        assertThat(coordinates.getValue().getIndexName()).isEqualTo("localmind_kb_test");
        List<IndexQuery> queries = captor.getValue();
        assertThat(queries).hasSize(2);
        assertThat(queries).extracting(IndexQuery::getId).containsExactly("100", "101");

        KbChunkEsDocument first = (KbChunkEsDocument) queries.get(0).getObject();
        assertThat(first.getId()).isEqualTo("100");
        assertThat(first.getDocId()).isEqualTo(7L);
        assertThat(first.getChunkId()).isEqualTo(100L);
        assertThat(first.getShopId()).isEqualTo(3L);
        assertThat(first.getParentIndex()).isZero();
        assertThat(first.getChildIndex()).isZero();
        assertThat(first.getContent()).isEqualTo("parent");
        assertThat(first.getContentVector()).containsExactly(0.1f, 0.2f);
    }

    @Test
    void shouldFallBackToDocumentAndIndexForMissingChunkId() {
        when(operations.bulkIndex(anyList(), any(IndexCoordinates.class))).thenReturn(List.of());
        KbChunk chunk = chunk(null, 7L, 3L, 0, "no-id");

        service().index(document(7L, 3L), List.of(chunk), List.of(new float[]{0.1f}));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<IndexQuery>> captor = ArgumentCaptor.forClass(List.class);
        verify(operations).bulkIndex(captor.capture(), any(IndexCoordinates.class));
        assertThat(captor.getValue()).singleElement()
                .extracting(IndexQuery::getId)
                .isEqualTo("7-0");
    }

    @Test
    void shouldDeleteByDocumentIdQuery() {
        service().deleteByDocumentId(7L);

        ArgumentCaptor<DeleteQuery> captor = ArgumentCaptor.forClass(DeleteQuery.class);
        verify(operations).delete(captor.capture(), eq(KbChunkEsDocument.class), any(IndexCoordinates.class));
        assertThat(captor.getValue().getQuery()).isNotNull();
    }

    @Test
    void shouldFailFastOnSearchByVectorUntilM2() {
        assertThatThrownBy(() -> service().searchByVector(3L, new float[]{0.1f}, 5))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("T-LM-AI-14");
    }

    @Test
    void shouldExposeKbChunkMapping() {
        String json = ElasticKbIndexService.mappingJson();

        assertThat(json)
                .contains("\"analyzer\": \"ik_max_word\"")
                .contains("\"search_analyzer\": \"ik_smart\"")
                .contains("\"type\": \"dense_vector\"")
                .contains("\"dims\": 1024")
                .contains("\"similarity\": \"cosine\"");
    }

    private static KbDocument document(long id, long shopId) {
        KbDocument document = new KbDocument();
        document.setId(id);
        document.setShopId(shopId);
        return document;
    }

    private static KbChunk chunk(Long id, long documentId, long shopId, int chunkIndex, String content) {
        KbChunk chunk = new KbChunk();
        chunk.setId(id);
        chunk.setDocumentId(documentId);
        chunk.setShopId(shopId);
        chunk.setChunkIndex(chunkIndex);
        chunk.setContent(content);
        return chunk;
    }
}
