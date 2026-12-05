package com.localmind.ai.chat;

/**
 * 一轮对话消息（AI-20/AI-21）。
 *
 * <p>{@code role} 取 {@link #ROLE_USER} 或 {@link #ROLE_ASSISTANT}；{@code content}
 * 为该轮文本。record 的规范构造器保持公开，Jackson 2.17+ 可直接反序列化，
 * 因此 {@code ConversationMemory} 无需为该类型额外注册模块。
 *
 * @param role    角色，{@code user} 或 {@code assistant}
 * @param content 消息正文
 */
public record ChatTurn(String role, String content) {

    /** 用户消息角色。 */
    public static final String ROLE_USER = "user";

    /** 助手消息角色。 */
    public static final String ROLE_ASSISTANT = "assistant";
}
