package com.localmind.admin.ai;

import java.math.BigDecimal;

/**
 * AI 用量汇总（AD-02）。
 *
 * <p>字段口径与前端成本看板一致：token 只给总量，成本单位为元。
 *
 * @param tokens        提问 + 回答的 token 总量
 * @param conversations 会话数
 * @param messages      消息数
 * @param cost          估算成本（元），无可计费调用时为 {@code 0}
 */
public record AdminAiUsageResponse(long tokens, long conversations, long messages, BigDecimal cost) {
}
