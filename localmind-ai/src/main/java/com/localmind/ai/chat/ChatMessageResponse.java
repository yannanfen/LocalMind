package com.localmind.ai.chat;

import com.localmind.ai.rag.Citation;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 历史消息响应（AI-23）。
 *
 * @param id             消息 ID
 * @param conversationId 会话 ID
 * @param role           user / assistant
 * @param content        正文
 * @param tokens         估算 token 数
 * @param latencyMs      生成耗时，毫秒
 * @param citations      引用列表，仅 assistant 消息有值
 * @param feedback       1 赞、-1 踩、null 未评价
 * @param createdAt      创建时间
 */
public record ChatMessageResponse(
        Long id,
        Long conversationId,
        String role,
        String content,
        Integer tokens,
        Integer latencyMs,
        List<Citation> citations,
        Integer feedback,
        LocalDateTime createdAt) {
}
