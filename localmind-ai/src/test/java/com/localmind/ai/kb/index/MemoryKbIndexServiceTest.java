package com.localmind.ai.kb.index;

import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.within;

class MemoryKbIndexServiceTest {

    private final MemoryKbIndexService service = new MemoryKbIndexService();

    @Test
    void shouldIndexChunksAndResolveParentIndexFromChunkIndex() {
        KbDocument document = document(7L, 1L);
        KbChunk parent = chunk(100L, 7L, 1L, null, 0, "parent");
        KbChunk child = chunk(101L, 7L, 1L, 100L, 1, "child");

        service.index(document, List.of(parent, child), List.of(new float[]{1f, 0f}, new float[]{0f, 1f}));

        List<IndexedChunk> result = service.searchByVector(1L, new float[]{1f, 0f}, 10);
        assertThat(result).extracting(IndexedChunk::chunkId).containsExactly(100L, 101L);
        assertThat(result).extracting(IndexedChunk::documentId).containsOnly(7L);
        assertThat(result).extracting(IndexedChunk::shopId).containsOnly(1L);
        assertThat(result).extracting(IndexedChunk::parentIndex).containsExactly(0, 0);
        assertThat(result).extracting(IndexedChunk::childIndex).containsExactly(0, 1);
        assertThat(result).extracting(IndexedChunk::content).containsExactly("parent", "child");
        assertThat(result.get(0).score()).isCloseTo(1.0d, within(1e-6));
    }

    @Test
    void shouldOverwriteChunksOfSameDocument() {
        KbDocument document = document(7L, 1L);
        service.index(document, List.of(chunk(100L, 7L, 1L, null, 0, "old")),
                List.of(new float[]{1f, 0f}));

        service.index(document, List.of(chunk(200L, 7L, 1L, null, 0, "new")),
                List.of(new float[]{1f, 0f}));

        List<IndexedChunk> result = service.searchByVector(1L, new float[]{1f, 0f}, 10);
        assertThat(result).hasSize(1);
        assertThat(result.get(0).chunkId()).isEqualTo(200L);
        assertThat(result.get(0).content()).isEqualTo("new");
    }

    @Test
    void shouldDeleteOnlyTargetDocument() {
        service.index(document(7L, 1L), List.of(chunk(100L, 7L, 1L, null, 0, "a")),
                List.of(new float[]{1f, 0f}));
        service.index(document(8L, 1L), List.of(chunk(200L, 8L, 1L, null, 0, "b")),
                List.of(new float[]{1f, 0f}));

        service.deleteByDocumentId(7L);

        List<IndexedChunk> result = service.searchByVector(1L, new float[]{1f, 0f}, 10);
        assertThat(result).extracting(IndexedChunk::documentId).containsExactly(8L);
    }

    @Test
    void shouldIgnoreDeleteOfUnknownDocument() {
        service.index(document(7L, 1L), List.of(chunk(100L, 7L, 1L, null, 0, "a")),
                List.of(new float[]{1f, 0f}));

        service.deleteByDocumentId(999L);
        service.deleteByDocumentId(null);

        assertThat(service.searchByVector(1L, new float[]{1f, 0f}, 10)).hasSize(1);
    }

    @Test
    void shouldFilterChunksByShopId() {
        service.index(document(7L, 1L), List.of(chunk(100L, 7L, 1L, null, 0, "shop-1")),
                List.of(new float[]{1f, 0f}));
        service.index(document(8L, 2L), List.of(chunk(200L, 8L, 2L, null, 0, "shop-2")),
                List.of(new float[]{1f, 0f}));

        List<IndexedChunk> result = service.searchByVector(1L, new float[]{1f, 0f}, 10);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).content()).isEqualTo("shop-1");
        assertThat(service.searchByVector(2L, new float[]{1f, 0f}, 10))
                .extracting(IndexedChunk::content).containsExactly("shop-2");
    }

    @Test
    void shouldOrderByCosineSimilarityDescending() {
        KbChunk orthogonal = chunk(1L, 7L, 1L, null, 0, "orthogonal");
        KbChunk diagonal = chunk(2L, 7L, 1L, null, 1, "diagonal");
        KbChunk same = chunk(3L, 7L, 1L, null, 2, "same");
        service.index(document(7L, 1L), List.of(orthogonal, diagonal, same),
                List.of(new float[]{0f, 1f}, new float[]{0.6f, 0.8f}, new float[]{1f, 0f}));

        List<IndexedChunk> result = service.searchByVector(1L, new float[]{1f, 0f}, 10);

        assertThat(result).extracting(IndexedChunk::content)
                .containsExactly("same", "diagonal", "orthogonal");
        assertThat(result.get(0).score()).isCloseTo(1.0d, within(1e-6));
        assertThat(result.get(1).score()).isCloseTo(0.6d, within(1e-6));
        assertThat(result.get(2).score()).isCloseTo(0.0d, within(1e-6));
    }

    @Test
    void shouldTruncateResultsToTopK() {
        List<KbChunk> chunks = new ArrayList<>();
        List<float[]> vectors = new ArrayList<>();
        float[][] rawVectors = {
                {1f, 0f}, {0.8f, 0.6f}, {0.6f, 0.8f}, {0f, 1f}, {-1f, 0f}
        };
        for (int i = 0; i < rawVectors.length; i++) {
            chunks.add(chunk((long) i, 7L, 1L, null, i, "chunk-" + i));
            vectors.add(rawVectors[i]);
        }
        service.index(document(7L, 1L), chunks, vectors);

        List<IndexedChunk> result = service.searchByVector(1L, new float[]{1f, 0f}, 2);

        assertThat(result).hasSize(2);
        assertThat(result).extracting(IndexedChunk::chunkId).containsExactly(0L, 1L);
        assertThat(result.get(0).score()).isCloseTo(1.0d, within(1e-6));
        assertThat(result.get(1).score()).isCloseTo(0.8d, within(1e-6));
    }

    @Test
    void shouldReturnEmptyListForInvalidQueryArguments() {
        service.index(document(7L, 1L), List.of(chunk(100L, 7L, 1L, null, 0, "a")),
                List.of(new float[]{1f, 0f}));

        assertThat(service.searchByVector(1L, null, 10)).isEmpty();
        assertThat(service.searchByVector(1L, new float[0], 10)).isEmpty();
        assertThat(service.searchByVector(1L, new float[]{1f, 0f}, 0)).isEmpty();
        assertThat(service.searchByVector(1L, new float[]{1f, 0f}, -1)).isEmpty();
    }

    @Test
    void shouldSkipStoredVectorsWithDifferentDimensions() {
        service.index(document(7L, 1L), List.of(chunk(100L, 7L, 1L, null, 0, "a")),
                List.of(new float[]{1f, 0f, 0f}));

        assertThat(service.searchByVector(1L, new float[]{1f, 0f}, 10)).isEmpty();
    }

    @Test
    void shouldRejectMismatchedChunkAndVectorCount() {
        KbDocument document = document(7L, 1L);
        KbChunk parent = chunk(100L, 7L, 1L, null, 0, "a");
        KbChunk child = chunk(101L, 7L, 1L, 100L, 1, "b");

        BizException exception = catchThrowableOfType(
                () -> service.index(document, List.of(parent, child), List.of(new float[]{1f, 0f})),
                BizException.class);

        assertThat(exception).isNotNull();
        assertThat(exception.getMessage()).isEqualTo("分块数与向量数不一致");
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
    }

    @Test
    void shouldRejectDocumentWithoutId() {
        KbDocument document = new KbDocument();
        document.setShopId(1L);

        BizException exception = catchThrowableOfType(
                () -> service.index(document, List.of(chunk(100L, 7L, 1L, null, 0, "a")),
                        List.of(new float[]{1f, 0f})),
                BizException.class);

        assertThat(exception).isNotNull();
        assertThat(exception.getMessage()).isEqualTo("文档 ID 不能为空");
        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
    }

    private static KbDocument document(long id, long shopId) {
        KbDocument document = new KbDocument();
        document.setId(id);
        document.setShopId(shopId);
        return document;
    }

    private static KbChunk chunk(long id, long documentId, long shopId, Long parentId,
                                 int chunkIndex, String content) {
        KbChunk chunk = new KbChunk();
        chunk.setId(id);
        chunk.setDocumentId(documentId);
        chunk.setShopId(shopId);
        chunk.setParentId(parentId);
        chunk.setChunkIndex(chunkIndex);
        chunk.setContent(content);
        return chunk;
    }
}
