package com.localmind.ai.kb.index;

import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 索引实现的公共装配逻辑，包内可见：两种实现拿到的是同一形状的 {@link IndexedChunk}。
 */
final class KbIndexSupport {

    private KbIndexSupport() {
    }

    /**
     * 校验入参并把 (文档, 分块, 向量) 装配成 {@link IndexedChunk} 列表。
     *
     * <p>父块序号解析：{@code parentId} 指向同批次内的分块时取其 {@code chunkIndex}，
     * 否则退化为自身序号，保证下游拿到的永远是「文档内序号」而不是数据库 ID。
     */
    static List<IndexedChunk> toIndexedChunks(KbDocument doc, List<KbChunk> chunks, List<float[]> vectors) {
        if (doc == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "文档不能为空");
        }
        Long documentId = doc.getId();
        if (documentId == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "文档 ID 不能为空");
        }
        if (chunks == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "分块列表不能为空");
        }
        if (vectors == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "向量列表不能为空");
        }
        if (chunks.size() != vectors.size()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "分块数与向量数不一致");
        }

        Map<Long, Integer> indexByChunkId = new HashMap<>();
        for (KbChunk chunk : chunks) {
            if (chunk != null && chunk.getId() != null && chunk.getChunkIndex() != null) {
                indexByChunkId.put(chunk.getId(), chunk.getChunkIndex());
            }
        }

        List<IndexedChunk> indexed = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            KbChunk chunk = chunks.get(i);
            float[] vector = vectors.get(i);
            if (chunk == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "分块不能为空");
            }
            if (vector == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "向量不能为空");
            }
            Integer childIndex = chunk.getChunkIndex();
            Integer parentIndex = childIndex;
            if (chunk.getParentId() != null) {
                Integer resolved = indexByChunkId.get(chunk.getParentId());
                if (resolved != null) {
                    parentIndex = resolved;
                }
            }
            Long shopId = chunk.getShopId() != null ? chunk.getShopId() : doc.getShopId();
            indexed.add(new IndexedChunk(documentId, chunk.getId(), shopId,
                    parentIndex, childIndex, chunk.getContent(), vector, 0.0d));
        }
        return indexed;
    }

    /**
     * 余弦相似度；任一向量为空或维度不同时返回 0，避免脏数据把排序打乱。
     */
    static double cosine(float[] left, float[] right) {
        if (left == null || right == null || left.length == 0 || left.length != right.length) {
            return 0.0d;
        }
        double dot = 0.0d;
        double leftNorm = 0.0d;
        double rightNorm = 0.0d;
        for (int i = 0; i < left.length; i++) {
            dot += (double) left[i] * right[i];
            leftNorm += (double) left[i] * left[i];
            rightNorm += (double) right[i] * right[i];
        }
        if (leftNorm == 0.0d || rightNorm == 0.0d) {
            return 0.0d;
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }
}
