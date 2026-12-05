package com.localmind.ai.kb.index;

import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;

import java.util.List;

/**
 * 知识库向量索引（AI-09）。
 *
 * <p>两种实现由 {@code localmind.ai.vector-store} 选择：
 * <ul>
 *   <li>{@code memory}（默认）——{@link MemoryKbIndexService}，本地开发与测试使用；</li>
 *   <li>{@code es}——{@link ElasticKbIndexService}，生产走 Elasticsearch。</li>
 * </ul>
 * 调用方只依赖本接口，测试与本地启动不需要真实 ES。
 */
public interface KbIndexService {

    /**
     * 写入一份文档的全部分块向量。
     *
     * <p>同一 {@code documentId} 重复写入是覆盖语义（文档重建/版本切换），
     * {@code chunks} 与 {@code vectors} 必须一一对应。
     *
     * @param doc     文档元数据，{@code id} 必须非空
     * @param chunks  分块列表，顺序与 {@code vectors} 一致
     * @param vectors 分块向量列表
     */
    void index(KbDocument doc, List<KbChunk> chunks, List<float[]> vectors);

    /**
     * 删除一份文档在索引中的全部分块，幂等。
     */
    void deleteByDocumentId(Long documentId);

    /**
     * 向量检索（M2 混合检索使用）。
     *
     * @param shopId 店铺 ID，跨店分块不会被召回
     * @param vector 查询向量
     * @param topK   最多返回条数
     * @return 按相似度降序排列的分块，分数已回填
     */
    List<IndexedChunk> searchByVector(long shopId, float[] vector, int topK);
}
