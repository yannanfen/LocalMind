package com.localmind.ai.chat;

import com.localmind.ai.chat.entity.AiConversation;
import java.time.LocalDateTime;

/**
 * 会话列表项（AI-23）。
 *
 * @param id        会话 ID
 * @param title     标题
 * @param shopId    店铺 ID
 * @param createdAt 创建时间
 * @param updatedAt 最近更新时间
 */
public record ChatConversationResponse(
        Long id,
        String title,
        Long shopId,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    /** 由实体转换，避免直接暴露实体字段。 */
    public static ChatConversationResponse from(AiConversation conversation) {
        if (conversation == null) {
            return null;
        }
        return new ChatConversationResponse(conversation.getId(), conversation.getTitle(),
                conversation.getShopId(), conversation.getCreatedAt(), conversation.getUpdatedAt());
    }
}
