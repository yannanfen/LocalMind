package com.localmind.ai.chat.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

/**
 * AI 会话：按用户隔离；shopId 为空表示通用会话。
 */
@Getter
@Setter
@TableName("ai_conversation")
public class AiConversation extends BaseEntity {

    private Long userId;

    /** 店铺维度会话；null 表示通用会话。 */
    private Long shopId;

    private String title;
}
