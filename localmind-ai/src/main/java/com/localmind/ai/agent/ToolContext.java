package com.localmind.ai.agent;

import java.util.Objects;

/**
 * 一次工具调用的安全上下文（AI-27）。
 *
 * <p>用户与店铺都来自服务端登录态 / 会话，而不是模型生成的参数：
 * 模型即使伪造 {@code userId} 字段也不会进入这里，从根上避免越权查询。
 *
 * @param userId 当前登录用户，必填
 * @param shopId 当前会话店铺，可为 {@code null}（通用会话）
 */
public record ToolContext(Long userId, Long shopId) {

    public ToolContext {
        Objects.requireNonNull(userId, "userId 不能为空");
    }
}
