package com.localmind.ai.kb.index;

/**
 * 已写入向量索引的分块快照（AI-09）。
 *
 * <p>索引服务与检索服务的公共数据形状：{@code score} 在写入时为 0，
 * 检索时由实现按相似度回填（见 {@link #withScore(double)}）。
 *
 * @param documentId 所属文档 ID
 * @param chunkId    分块 ID（{@code kb_chunk.id}）
 * @param shopId     店铺 ID，检索时按此过滤，保证跨店不召回
 * @param parentIndex 父块在文档内的序号；本身就是父块或父块不在本次索引内时等于自身序号
 * @param childIndex  当前块在文档内的序号
 * @param content     分块正文
 * @param vector      向量；数组按约定只读，调用方不要修改
 * @param score       相似度分数，写入索引时为 0
 */
public record IndexedChunk(
        Long documentId,
        Long chunkId,
        Long shopId,
        Integer parentIndex,
        Integer childIndex,
        String content,
        float[] vector,
        double score) {

    /**
     * 返回带相似度分数的副本，便于检索实现不可变地回填分数。
     */
    public IndexedChunk withScore(double score) {
        return new IndexedChunk(documentId, chunkId, shopId, parentIndex, childIndex, content, vector, score);
    }
}
