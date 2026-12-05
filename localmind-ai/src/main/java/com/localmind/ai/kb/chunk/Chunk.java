package com.localmind.ai.kb.chunk;

import java.util.Objects;

/**
 * 切块结果（AI-07）：一个子块及其所属父块。
 *
 * <p>父子块同时返回是为了后续入库：父块写入 {@code kb_chunk(parent_id=null)} 用于回填
 * 上下文，子块写入 {@code kb_chunk(parent_id=父块ID)} 用于向量检索。
 *
 * @param parentIndex 父块在文档内的序号，从 0 开始
 * @param childIndex  子块在父块内的序号，从 0 开始
 * @param parentText  父块全文，子块一定是它的连续子串
 * @param childText   子块文本，非空白
 * @param tokenCount  {@code childText} 的估算 token 数
 */
public record Chunk(int parentIndex, int childIndex, String parentText, String childText, int tokenCount) {

    public Chunk {
        if (parentIndex < 0 || childIndex < 0) {
            throw new IllegalArgumentException("块序号不能为负数");
        }
        if (tokenCount < 0) {
            throw new IllegalArgumentException("tokenCount 不能为负数");
        }
        Objects.requireNonNull(parentText, "parentText 不能为空");
        Objects.requireNonNull(childText, "childText 不能为空");
    }
}
