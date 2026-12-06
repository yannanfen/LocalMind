package com.localmind.ai.chat;

import com.localmind.ai.chat.usage.TokenUsage;

/**
 * 流式对话的一个片段。
 *
 * <p>除了文本增量，还携带该片段附带的 usage。DeepSeek/OpenAI 兼容协议只在
 * 最后一个 chunk 返回 usage（且该 chunk 通常没有文本），因此调用方必须先
 * 读取 usage、再过滤空文本，不能把两者混在一起丢弃。
 *
 * @param content 文本增量，可为 {@code null}
 * @param usage   该片段的 token 用量，通常只有最后一个片段有值
 */
public record ChatStreamChunk(String content, TokenUsage usage) {

    /**
     * 仅文本的片段。
     *
     * @param content 文本增量
     * @return 不含 usage 的片段
     */
    public static ChatStreamChunk text(String content) {
        return new ChatStreamChunk(content, null);
    }
}
