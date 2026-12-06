package com.localmind.ai.chat.usage;

import java.util.List;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;

/**
 * 从 Spring AI 响应中提取 token 用量。
 *
 * <p>同步响应的 usage 在 {@code ChatResponse.metadata.usage}；流式响应只有
 * 最后一个 chunk 可能携带 usage（OpenAI 兼容协议的 {@code stream_options.include_usage}）。
 * 拿不到真实值时退化为字符估算：中文按 1 字≈1 token，其余按 4 字符≈1 token，
 * 估算结果会标记 {@code estimated=true}，不会冒充真实用量。
 */
@Component
public class UsageExtractor {

    /** 非中文文本每个 token 约等于的字符数。 */
    static final int CHARS_PER_TOKEN = 4;

    /**
     * 读取单个响应的真实 usage。
     *
     * @param response Spring AI 响应，可为 {@code null}
     * @return 真实用量；无 usage 或用量为 0 时返回 {@code null}
     */
    public TokenUsage fromResponse(ChatResponse response) {
        if (response == null || response.getMetadata() == null) {
            return null;
        }
        Usage usage = response.getMetadata().getUsage();
        if (usage == null) {
            return null;
        }
        int prompt = usage.getPromptTokens() == null ? 0 : Math.max(0, usage.getPromptTokens());
        int completion = usage.getCompletionTokens() == null
                ? 0 : Math.max(0, usage.getCompletionTokens());
        int total = usage.getTotalTokens() == null
                ? prompt + completion : Math.max(0, usage.getTotalTokens());
        if (prompt == 0 && completion == 0 && total == 0) {
            // EmptyUsage：流式中间片段的占位值，不能当成真实用量。
            return null;
        }
        return new TokenUsage(prompt, completion, total, false);
    }

    /**
     * 取一组流式片段中最后一个有效 usage。
     *
     * @param chunks 流式响应片段，可为 {@code null}
     * @return 最后一个非空 usage；都没有时返回 {@code null}
     */
    public TokenUsage fromChunks(List<ChatResponse> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return null;
        }
        TokenUsage result = null;
        for (ChatResponse chunk : chunks) {
            TokenUsage usage = fromResponse(chunk);
            if (usage != null) {
                result = usage;
            }
        }
        return result;
    }

    /**
     * 按字符估算一次调用的用量。
     *
     * @param promptText     提示词全文，可为 {@code null}
     * @param completionText 生成文本，可为 {@code null}
     * @return 标记为 estimated 的用量
     */
    public TokenUsage estimate(String promptText, String completionText) {
        return TokenUsage.estimated(estimateTokens(promptText), estimateTokens(completionText));
    }

    /**
     * 优先使用真实用量，缺失时回退估算。
     *
     * @param streamed       流式片段中提取到的真实用量，可为 {@code null}
     * @param promptText     提示词全文
     * @param completionText 生成文本
     * @return 最终用于落库与计费的用量
     */
    public TokenUsage resolve(TokenUsage streamed, String promptText, String completionText) {
        if (streamed != null && !streamed.isEmpty()) {
            return streamed;
        }
        return estimate(promptText, completionText);
    }

    /**
     * 估算文本 token：中文/日文/全角字符按 1 字 1 token，其余按 4 字符 1 token 向上取整。
     *
     * @param text 文本，可为 {@code null}
     * @return 估算 token 数
     */
    static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int cjk = 0;
        int other = 0;
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            if (isCjk(codePoint)) {
                cjk++;
            } else {
                other++;
            }
            offset += Character.charCount(codePoint);
        }
        return cjk + (other + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN;
    }

    /**
     * 判断是否按“一字一 token”估算的字符。
     */
    private static boolean isCjk(int codePoint) {
        return (codePoint >= 0x4E00 && codePoint <= 0x9FFF)      // CJK 统一表意文字
                || (codePoint >= 0x3400 && codePoint <= 0x4DBF)  // 扩展 A
                || (codePoint >= 0x3040 && codePoint <= 0x30FF)  // 日文假名
                || (codePoint >= 0x3000 && codePoint <= 0x303F)  // 中文标点
                || (codePoint >= 0xFF00 && codePoint <= 0xFFEF); // 全角字符
    }
}
