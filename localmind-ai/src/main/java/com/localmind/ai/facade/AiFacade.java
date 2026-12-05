package com.localmind.ai.facade;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * AI 域对外只读门面（AI-04）。
 *
 * <p>其它模块（trade/admin）只依赖本接口，不直接接触 ai 的 Mapper 与实体，
 * 便于后续把 AI 拆成独立服务。
 */
public interface AiFacade {

    /**
     * 用户的会话总数。
     *
     * @param userId 用户 ID；null 返回 0
     */
    long conversationCount(Long userId);

    /**
     * 用户所有会话下的消息总数。
     *
     * @param userId 用户 ID；null 返回 0
     */
    long messageCount(Long userId);

    /**
     * 统计 [from 00:00, to+1 天 00:00) 内的模型用量；from/to 为 null 表示该侧不设界。
     *
     * @param userId 用户 ID；null 返回全零
     * @param from   起始日期（含），可为 null
     * @param to     结束日期（含），可为 null
     */
    AiUsageSummary usage(Long userId, LocalDate from, LocalDate to);
}
