package com.localmind.ai.chat.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

/**
 * 单条会话消息，role 决定其在提示词中的位置。
 */
@Getter
@Setter
@TableName("ai_message")
public class AiMessage extends BaseEntity {

    private Long conversationId;

    /** USER/ASSISTANT/SYSTEM/TOOL。 */
    private String role;

    private String content;

    /** 本消息消耗的 token 数，用于会话裁剪与用量核算。 */
    private Integer tokens;

    /** 端到端耗时，毫秒。 */
    private Integer latencyMs;

    /** 回答引用 JSON，仅 assistant 消息使用，结构为 {@code List<Citation>}。 */
    private String citations;

    /** 用户反馈：1 赞、-1 踩、null 表示未评价。 */
    private Integer feedback;
}
