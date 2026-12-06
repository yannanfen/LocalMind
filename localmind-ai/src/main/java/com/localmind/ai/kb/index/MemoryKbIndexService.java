package com.localmind.ai.kb.index;

import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存向量索引，默认实现（AI-09）。
 *
 * <p>用 {@code localmind.ai.vector-store=memory}（或该配置缺省）启用，本地开发、
 * 单测和小数据量店铺足够用；重启即失效，生产请切到 {@link ElasticKbIndexService}。
 */
@Service
@ConditionalOnProperty(name = "localmind.ai.vector-store", havingValue = "memory", matchIfMissing = true)
public class MemoryKbIndexService implements KbIndexService {

    /** documentId → 该文档的全部分块（不可变列表，整份替换保证读到的永远是一致快照）。 */
    private final Map<Long, List<IndexedChunk>> chunksByDocument = new ConcurrentHashMap<>();

    @Override
    public void index(KbDocument doc, List<KbChunk> chunks, List<float[]> vectors) {
        List<IndexedChunk> indexed = KbIndexSupport.toIndexedChunks(doc, chunks, vectors);
        chunksByDocument.put(doc.getId(), List.copyOf(indexed));
    }

    @Override
    public void deleteByDocumentId(Long documentId) {
        if (documentId == null) {
            return;
        }
        chunksByDocument.remove(documentId);
    }

    @Override
    public List<IndexedChunk> searchByVector(long shopId, float[] vector, int topK) {
        if (vector == null || vector.length == 0 || topK <= 0) {
            return List.of();
        }
        Comparator<IndexedChunk> byScore = Comparator.comparingDouble((IndexedChunk chunk) -> chunk.score()).reversed();
        Comparator<IndexedChunk> byChunkId = Comparator.comparing(
                IndexedChunk::chunkId, Comparator.nullsLast(Comparator.<Long>naturalOrder()));
        return chunksByDocument.values().stream()
                .flatMap(List::stream)
                .filter(chunk -> Objects.equals(chunk.shopId(), shopId))
                .filter(chunk -> chunk.vector() != null && chunk.vector().length == vector.length)
                .map(chunk -> chunk.withScore(KbIndexSupport.cosine(vector, chunk.vector())))
                .sorted(byScore.thenComparing(byChunkId))
                .limit(topK)
                .toList();
    }

    /**
     * 列出某个门店已索引的全部 chunk（VR-06：memory 模式下的 BM25 关键词检索需要遍历正文）。
     *
     * <p>这是内存实现的特有能力，没有提升到 {@link KbIndexService} 接口：生产环境的 ES 实现
     * 由 {@code ElasticBm25Searcher} 走真实的全文检索，不需要把候选全量拉到本地。
     *
     * @param shopId 门店 ID，跨店分块不会被返回
     * @return 该门店的 chunk 快照，按 documentId、chunkIndex 的写入顺序展开；永不为 {@code null}
     */
    public List<IndexedChunk> chunksOfShop(long shopId) {
        return chunksByDocument.values().stream()
                .flatMap(List::stream)
                .filter(chunk -> Objects.equals(chunk.shopId(), shopId))
                .toList();
    }
}
