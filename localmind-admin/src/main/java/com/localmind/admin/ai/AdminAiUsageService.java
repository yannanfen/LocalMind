package com.localmind.admin.ai;

import com.localmind.ai.facade.AiFacade;
import com.localmind.ai.facade.AiUsageSummary;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * AI 用量聚合（AD-02）。
 *
 * <p>后台不直接读 {@code ai_usage} / {@code ai_conversation} / {@code ai_message}，
 * 一律通过 {@link AiFacade} 取数，避免运营端与 AI 模块在表结构上耦合。
 *
 * <p><b>已知限制：</b>{@link AiFacade} 的既有契约是 userId 为 {@code null} 时返回全零
 * （不提供跨用户聚合），所以 {@code userId} 为空时本服务返回 0。要做全平台口径，
 * 需要先在 {@code AiFacade} 上补一个跨用户的聚合方法，而不是在后台重复拼 SQL。
 */
@Service
public class AdminAiUsageService {

    private final AiFacade aiFacade;

    public AdminAiUsageService(AiFacade aiFacade) {
        this.aiFacade = aiFacade;
    }

    /**
     * 查询某个用户在 {@code [from, to]}（含首尾日期）内的用量。
     *
     * @param userId 用户 ID，为空时按 {@link AiFacade} 契约返回全零
     * @param from   起始日期，为空表示不限
     * @param to     结束日期，为空表示不限
     */
    public AdminAiUsageResponse usage(Long userId, LocalDate from, LocalDate to) {
        AiUsageSummary summary = aiFacade.usage(userId, from, to);
        long tokens = summary.promptTokens() + summary.completionTokens();
        BigDecimal cost = summary.cost() == null ? BigDecimal.ZERO : summary.cost();
        return new AdminAiUsageResponse(
                tokens,
                aiFacade.conversationCount(userId),
                aiFacade.messageCount(userId),
                cost);
    }
}
