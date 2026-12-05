package com.localmind.ai.chat;

import com.localmind.ai.rag.Citation;
import java.util.List;

/**
 * 流式对话事件（AI-22）。
 *
 * <p>前端按 {@code type} 渲染：{@code delta} 追加正文、{@code refusal} 展示拒答文案、
 * {@code done} 收尾并携带消息 ID 与引用、{@code error} 展示错误提示。字段刻意保持扁平，
 * 便于直接作为 SSE 的 data 序列化。
 *
 * @param type           事件类型：delta / refusal / done / error
 * @param content        文本内容，delta 为增量 token，refusal/error 为提示文案
 * @param conversationId 会话 ID，delta 阶段也会携带，便于前端立即建立关联
 * @param messageId      assistant 消息 ID，done/refusal 时非空
 * @param citations      引用列表，done/refusal 时非空
 * @param reason         拒答原因，仅 refusal 事件使用
 */
public record ChatEvent(
        String type,
        String content,
        Long conversationId,
        Long messageId,
        List<Citation> citations,
        String reason) {

    /** 正文增量事件。 */
    public static final String TYPE_DELTA = "delta";
    /** 拒答事件。 */
    public static final String TYPE_REFUSAL = "refusal";
    /** 结束事件。 */
    public static final String TYPE_DONE = "done";
    /** 错误事件。 */
    public static final String TYPE_ERROR = "error";

    public ChatEvent {
        citations = citations == null ? List.of() : List.copyOf(citations);
    }

    /** 构造正文增量事件。 */
    public static ChatEvent delta(String content, Long conversationId) {
        return new ChatEvent(TYPE_DELTA, content, conversationId, null, List.of(), null);
    }

    /** 构造拒答事件。 */
    public static ChatEvent refusal(String content, Long conversationId, Long messageId,
                                    List<Citation> citations, String reason) {
        return new ChatEvent(TYPE_REFUSAL, content, conversationId, messageId, citations, reason);
    }

    /** 构造结束事件。 */
    public static ChatEvent done(Long conversationId, Long messageId, List<Citation> citations) {
        return new ChatEvent(TYPE_DONE, null, conversationId, messageId, citations, null);
    }

    /** 构造错误事件。 */
    public static ChatEvent error(String content, Long conversationId) {
        return new ChatEvent(TYPE_ERROR, content, conversationId, null, List.of(), null);
    }
}
