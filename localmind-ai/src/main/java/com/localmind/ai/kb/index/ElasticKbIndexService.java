package com.localmind.ai.kb.index;

import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.data.elasticsearch.core.query.Criteria;
import org.springframework.data.elasticsearch.core.query.CriteriaQuery;
import org.springframework.data.elasticsearch.core.query.DeleteQuery;
import org.springframework.data.elasticsearch.core.query.IndexQuery;
import org.springframework.data.elasticsearch.core.query.IndexQueryBuilder;
import org.springframework.data.elasticsearch.core.query.Query;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Elasticsearch 向量索引，{@code localmind.ai.vector-store=es} 时启用（AI-09）。
 *
 * <p>索引结构见 {@link #MAPPING_RESOURCE}：分词用 ik_max_word，向量字段
 * {@code content_vector} 为 dims=1024、similarity=cosine 的 dense_vector。
 * 该 mapping 需要在建索引时由运维/初始化脚本下发，本类只负责写入与删除。
 *
 * <p>向量检索（KNN）留待 M2 的 T-LM-AI-14 实现，当前直接抛
 * {@link UnsupportedOperationException}，避免半成品查询语义被误用。
 */
@Service
@ConditionalOnProperty(name = "localmind.ai.vector-store", havingValue = "es")
public class ElasticKbIndexService implements KbIndexService {

    /** 索引 mapping 的 classpath 位置，同时作为运维下发文件的唯一事实来源。 */
    public static final String MAPPING_RESOURCE = "es/kb-chunk-mapping.json";

    private static final String FIELD_DOC_ID = "doc_id";

    private final ElasticsearchOperations operations;
    private final IndexCoordinates indexCoordinates;

    public ElasticKbIndexService(ElasticsearchOperations operations, AiProperties properties) {
        this.operations = operations;
        String indexName = properties.getEs() == null || properties.getEs().getIndex() == null
                ? "localmind_kb" : properties.getEs().getIndex();
        this.indexCoordinates = IndexCoordinates.of(indexName);
    }

    @Override
    public void index(KbDocument doc, List<KbChunk> chunks, List<float[]> vectors) {
        List<IndexedChunk> indexed = KbIndexSupport.toIndexedChunks(doc, chunks, vectors);
        if (indexed.isEmpty()) {
            return;
        }
        List<IndexQuery> queries = indexed.stream().map(this::toIndexQuery).toList();
        operations.bulkIndex(queries, indexCoordinates);
    }

    @Override
    public void deleteByDocumentId(Long documentId) {
        if (documentId == null) {
            return;
        }
        Query query = new CriteriaQuery(new Criteria(FIELD_DOC_ID).is(documentId));
        operations.delete(DeleteQuery.builder(query).build(), KbChunkEsDocument.class, indexCoordinates);
    }

    /**
     * 向量检索留给 M2（T-LM-AI-14）：需要 KNN 查询与 filter(shop_id)，此处不提供半成品。
     */
    @Override
    public List<IndexedChunk> searchByVector(long shopId, float[] vector, int topK) {
        throw new UnsupportedOperationException("ES 向量检索将在 M2（T-LM-AI-14）实现");
    }

    /**
     * 读取索引 mapping JSON，供建索引流程使用。
     */
    public static String mappingJson() {
        try (InputStream in = ElasticKbIndexService.class.getClassLoader()
                .getResourceAsStream(MAPPING_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("未找到 ES mapping 资源：" + MAPPING_RESOURCE);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取 ES mapping 资源失败：" + MAPPING_RESOURCE, e);
        }
    }

    private IndexQuery toIndexQuery(IndexedChunk chunk) {
        KbChunkEsDocument source = KbChunkEsDocument.from(chunk);
        return new IndexQueryBuilder().withId(source.getId()).withObject(source).build();
    }
}
