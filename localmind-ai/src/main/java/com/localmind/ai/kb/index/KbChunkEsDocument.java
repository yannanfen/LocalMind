package com.localmind.ai.kb.index;

import lombok.Getter;
import lombok.Setter;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;

import java.util.ArrayList;
import java.util.List;

/**
 * ES 索引 {@code kb_chunk} 的读写实体（AI-09）。
 *
 * <p>字段形态与 {@code resources/es/kb-chunk-mapping.json} 对齐：ES 字段名为 snake_case，
 * 分词与 dense_vector 参数以 mapping 为准（实体注解只声明字段名，不参与建索引）。
 * 索引名注解取默认值 {@code localmind_kb}；实际写入/删除一律使用显式
 * {@code IndexCoordinates}（来自 {@code localmind.ai.es.index}），注解值仅作兜底。
 *
 * <p>之所以需要本实体：Spring Data ES 的 delete-by-query 要求实体类型带
 * {@code @Document}；写入也走对象序列化，避免手工拼 JSON。
 * 向量用 {@code List<Float>} 而不是 {@code float[]}，确保转换器按数值数组写出。
 */
@Getter
@Setter
@Document(indexName = "localmind_kb")
public class KbChunkEsDocument {

    @Id
    private String id;

    @Field(name = "doc_id")
    private Long docId;

    @Field(name = "chunk_id")
    private Long chunkId;

    @Field(name = "shop_id")
    private Long shopId;

    @Field(name = "parent_index")
    private Integer parentIndex;

    @Field(name = "child_index")
    private Integer childIndex;

    @Field(name = "content")
    private String content;

    @Field(name = "content_vector")
    private List<Float> contentVector;

    /**
     * 由索引视图构造 ES 实体，主键优先用 chunkId，缺失时用 {@code documentId-childIndex}。
     */
    static KbChunkEsDocument from(IndexedChunk chunk) {
        KbChunkEsDocument document = new KbChunkEsDocument();
        document.setId(chunk.chunkId() != null
                ? String.valueOf(chunk.chunkId())
                : chunk.documentId() + "-" + chunk.childIndex());
        document.setDocId(chunk.documentId());
        document.setChunkId(chunk.chunkId());
        document.setShopId(chunk.shopId());
        document.setParentIndex(chunk.parentIndex());
        document.setChildIndex(chunk.childIndex());
        document.setContent(chunk.content());
        document.setContentVector(toList(chunk.vector()));
        return document;
    }

    private static List<Float> toList(float[] vector) {
        if (vector == null) {
            return null;
        }
        List<Float> values = new ArrayList<>(vector.length);
        for (float value : vector) {
            values.add(value);
        }
        return values;
    }
}
