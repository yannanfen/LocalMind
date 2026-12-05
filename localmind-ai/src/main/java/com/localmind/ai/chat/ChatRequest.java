package com.localmind.ai.chat;

/**
 * 对话请求（AI-22）。
 *
 * @param conversationId 会话 ID；为空表示新建会话
 * @param shopId         店铺 ID，用于知识库检索，可为空
 * @param question       用户问题，由 {@link Guardrail} 做长度与安全校验
 */
public record ChatRequest(Long conversationId, Long shopId, String question) {
}
