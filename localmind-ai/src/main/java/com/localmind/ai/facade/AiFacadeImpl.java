package com.localmind.ai.facade;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.localmind.ai.chat.entity.AiConversation;
import com.localmind.ai.chat.entity.AiMessage;
import com.localmind.ai.chat.entity.AiUsage;
import com.localmind.ai.chat.mapper.AiConversationMapper;
import com.localmind.ai.chat.mapper.AiMessageMapper;
import com.localmind.ai.chat.mapper.AiUsageMapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * {@link AiFacade} 默认实现：只读聚合，不写库、不抛业务异常。
 *
 * <p>ai_message 表没有 user_id，{@link #messageCount(Long)} 先取用户会话 ID 再按
 * conversation_id 计数，走 idx_user + idx_conv 两次索引查询。
 */
@Service
public class AiFacadeImpl implements AiFacade {

    private static final AiUsageSummary EMPTY_USAGE = new AiUsageSummary(0L, 0L, BigDecimal.ZERO);

    private final AiConversationMapper conversationMapper;
    private final AiMessageMapper messageMapper;
    private final AiUsageMapper usageMapper;

    public AiFacadeImpl(AiConversationMapper conversationMapper,
                        AiMessageMapper messageMapper,
                        AiUsageMapper usageMapper) {
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
        this.usageMapper = usageMapper;
    }

    @Override
    public long conversationCount(Long userId) {
        if (userId == null) {
            return 0L;
        }
        Long count = conversationMapper.selectCount(new LambdaQueryWrapper<AiConversation>()
                .eq(AiConversation::getUserId, userId));
        return count == null ? 0L : count;
    }

    @Override
    public long messageCount(Long userId) {
        if (userId == null) {
            return 0L;
        }
        List<AiConversation> conversations = conversationMapper.selectList(
                new LambdaQueryWrapper<AiConversation>()
                        .select(AiConversation::getId)
                        .eq(AiConversation::getUserId, userId));
        if (conversations == null || conversations.isEmpty()) {
            return 0L;
        }
        List<Long> conversationIds = conversations.stream()
                .map(AiConversation::getId)
                .filter(Objects::nonNull)
                .toList();
        if (conversationIds.isEmpty()) {
            return 0L;
        }
        Long count = messageMapper.selectCount(new LambdaQueryWrapper<AiMessage>()
                .in(AiMessage::getConversationId, conversationIds));
        return count == null ? 0L : count;
    }

    @Override
    public AiUsageSummary usage(Long userId, LocalDate from, LocalDate to) {
        if (userId == null) {
            return EMPTY_USAGE;
        }
        LambdaQueryWrapper<AiUsage> query = new LambdaQueryWrapper<AiUsage>()
                .eq(AiUsage::getUserId, userId)
                .ge(from != null, AiUsage::getCreatedAt, from == null ? null : from.atStartOfDay())
                .lt(to != null, AiUsage::getCreatedAt, to == null ? null : to.plusDays(1).atStartOfDay());
        List<AiUsage> rows = usageMapper.selectList(query);
        if (rows == null || rows.isEmpty()) {
            return EMPTY_USAGE;
        }
        long promptTokens = 0L;
        long completionTokens = 0L;
        BigDecimal cost = BigDecimal.ZERO;
        for (AiUsage row : rows) {
            promptTokens += row.getPromptTokens() == null ? 0 : row.getPromptTokens();
            completionTokens += row.getCompletionTokens() == null ? 0 : row.getCompletionTokens();
            if (row.getCost() != null) {
                cost = cost.add(row.getCost());
            }
        }
        return new AiUsageSummary(promptTokens, completionTokens, cost);
    }
}
