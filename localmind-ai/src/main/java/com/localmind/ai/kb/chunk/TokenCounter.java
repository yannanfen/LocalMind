package com.localmind.ai.kb.chunk;

/**
 * Token 计数器（AI-07）：切块时所有长度约束都通过本接口计算，便于替换成真实分词器
 * （如 jtokkit/模型自带 tokenizer）而不改切块算法。
 *
 * <p>实现必须是「文本越长计数不减」的单调函数，切块算法依赖这一点做二分查找。
 */
@FunctionalInterface
public interface TokenCounter {

    /**
     * 估算文本的 token 数。
     *
     * @param text 文本，允许为 {@code null}（返回 0）
     * @return 非负 token 数
     */
    int count(String text);
}
