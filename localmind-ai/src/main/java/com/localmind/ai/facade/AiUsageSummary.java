package com.localmind.ai.facade;

import java.math.BigDecimal;

/**
 * 用户模型用量汇总。
 *
 * @param promptTokens     输入 token 总数
 * @param completionTokens 输出 token 总数
 * @param cost             预估费用，单位元
 */
public record AiUsageSummary(long promptTokens, long completionTokens, BigDecimal cost) {
}
