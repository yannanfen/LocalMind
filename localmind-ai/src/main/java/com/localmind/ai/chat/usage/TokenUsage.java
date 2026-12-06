package com.localmind.ai.chat.usage;

/**
 * 一次模型调用的 token 用量。
 *
 * <p>优先使用 DeepSeek API 返回的真实用量；流式响应没有 usage 时由
 * {@link UsageExtractor} 按字符估算，并通过 {@code estimated} 标记来源，
 * 便于报表区分真实值与估算值。
 *
 * @param promptTokens     提示词 token 数
 * @param completionTokens 生成 token 数
 * @param totalTokens      总 token 数，不小于 prompt+completion
 * @param estimated        是否为字符估算值
 */
public record TokenUsage(int promptTokens, int completionTokens, int totalTokens, boolean estimated) {

    /** 构造时夹紧负数，并保证 total 至少等于 prompt+completion。 */
    public TokenUsage {
        promptTokens = Math.max(0, promptTokens);
        completionTokens = Math.max(0, completionTokens);
        totalTokens = Math.max(totalTokens, promptTokens + completionTokens);
    }

    /**
     * 真实用量。
     *
     * @param promptTokens     提示词 token 数
     * @param completionTokens 生成 token 数
     * @return 非估算用量
     */
    public static TokenUsage of(int promptTokens, int completionTokens) {
        return new TokenUsage(promptTokens, completionTokens, promptTokens + completionTokens, false);
    }

    /**
     * 估算用量。
     *
     * @param promptTokens     估算的提示词 token 数
     * @param completionTokens 估算的生成 token 数
     * @return 标记为 estimated 的用量
     */
    public static TokenUsage estimated(int promptTokens, int completionTokens) {
        return new TokenUsage(promptTokens, completionTokens, promptTokens + completionTokens, true);
    }

    /**
     * 空用量，表示没有可用的 token 数据。
     *
     * @return 全 0 用量
     */
    public static TokenUsage empty() {
        return new TokenUsage(0, 0, 0, false);
    }

    /**
     * @return true 表示总 token 为 0
     */
    public boolean isEmpty() {
        return totalTokens <= 0;
    }
}
