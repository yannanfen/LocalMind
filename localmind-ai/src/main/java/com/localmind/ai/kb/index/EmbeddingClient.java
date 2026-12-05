package com.localmind.ai.kb.index;

import java.util.List;

/**
 * 文本向量化客户端（AI-08）。
 *
 * <p>对上只暴露「文本列表 → 向量列表」：调用方不必关心批大小、重试与维度校验，
 * 这些策略由 {@link SpringAiEmbeddingClient} 统一实现，便于后续替换模型供应商。
 */
public interface EmbeddingClient {

    /**
     * 批量向量化。
     *
     * @param texts 待向量化文本，允许为 {@code null} 或空列表
     * @return 与入参顺序、数量一致的向量；空输入返回空列表
     */
    List<float[]> embed(List<String> texts);
}
