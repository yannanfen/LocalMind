package com.localmind.ai.chat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 对话短期记忆（AI-21）：用 Redis List 保存最近 10 轮对话，附带一份可选摘要。
 *
 * <p>键与过期时间：
 * <ul>
 *   <li>消息列表 {@code ai:conv:{conversationId}:msgs}，只保留最近
 *       {@value #MAX_MESSAGES} 条（10 轮，一问一答各 1 条）；</li>
 *   <li>摘要 {@code ai:conv:{conversationId}:summary}；</li>
 *   <li>两类键的 TTL 均为 24 小时，每次写入顺带续期。</li>
 * </ul>
 *
 * <p>降级约定：Redis 不可用或数据损坏时只记 warn 并返回空结果，<b>不让对话主流程失败</b>。
 * 日志只记录 {@code conversationId}、文本长度与异常类型，不打印用户原文。
 */
@Component
public class ConversationMemory {

    private static final Logger log = LoggerFactory.getLogger(ConversationMemory.class);

    /** 消息列表最多保留的条数：10 轮（用户 + 助手各一条）。 */
    private static final int MAX_MESSAGES = 20;

    /** 记忆过期时间。 */
    private static final Duration TTL = Duration.ofHours(24);

    private static final String KEY_PREFIX = "ai:conv:";

    private static final String MESSAGES_SUFFIX = ":msgs";

    private static final String SUMMARY_SUFFIX = ":summary";

    private final StringRedisTemplate redisTemplate;

    private final ObjectMapper objectMapper;

    public ConversationMemory(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 追加一轮对话（用户 + 助手各一条），并裁剪到最近 10 轮。
     *
     * <p>写入失败只记日志，不向调用方抛异常。
     *
     * @param conversationId    会话 ID
     * @param userContent       用户消息原文
     * @param assistantContent  助手回答原文
     */
    public void append(long conversationId, String userContent, String assistantContent) {
        String key = messagesKey(conversationId);
        int userLength = lengthOf(userContent);
        int assistantLength = lengthOf(assistantContent);
        try {
            String userJson = objectMapper.writeValueAsString(
                    new ChatTurn(ChatTurn.ROLE_USER, userContent));
            String assistantJson = objectMapper.writeValueAsString(
                    new ChatTurn(ChatTurn.ROLE_ASSISTANT, assistantContent));
            ListOperations<String, String> listOps = redisTemplate.opsForList();
            listOps.rightPushAll(key, List.of(userJson, assistantJson));
            listOps.trim(key, -MAX_MESSAGES, -1);
            redisTemplate.expire(key, TTL);
        } catch (JsonProcessingException ex) {
            // JsonProcessingException 的 message 可能带出原文片段，这里只记录类型。
            log.warn("对话记忆序列化失败 conversationId={} userLength={} assistantLength={} error={}",
                    conversationId, userLength, assistantLength, ex.getClass().getSimpleName());
        } catch (RuntimeException ex) {
            log.warn("对话记忆写入失败 conversationId={} userLength={} assistantLength={} error={}",
                    conversationId, userLength, assistantLength, ex.toString());
        }
    }

    /**
     * 读取最近 {@code limit} 条消息，按写入顺序返回。
     *
     * <p>损坏的 JSON 逐条跳过，不影响其余消息；Redis 异常时返回空列表。
     *
     * @param conversationId 会话 ID
     * @param limit          最多读取条数，{@code <= 0} 返回空列表
     * @return 最近消息，永不为 {@code null}
     */
    public List<ChatTurn> recent(long conversationId, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        String key = messagesKey(conversationId);
        try {
            List<String> rawMessages = redisTemplate.opsForList().range(key, -(long) limit, -1);
            if (rawMessages == null || rawMessages.isEmpty()) {
                return List.of();
            }
            List<ChatTurn> turns = new ArrayList<>(rawMessages.size());
            for (String json : rawMessages) {
                if (json == null || json.isBlank()) {
                    continue;
                }
                try {
                    ChatTurn turn = objectMapper.readValue(json, ChatTurn.class);
                    if (turn != null) {
                        turns.add(turn);
                    }
                } catch (JsonProcessingException | RuntimeException ex) {
                    log.warn("对话记忆反序列化失败 conversationId={} error={}",
                            conversationId, ex.getClass().getSimpleName());
                }
            }
            return List.copyOf(turns);
        } catch (RuntimeException ex) {
            log.warn("对话记忆读取失败 conversationId={} error={}", conversationId, ex.toString());
            return List.of();
        }
    }

    /**
     * 读取摘要。
     *
     * @param conversationId 会话 ID
     * @return 摘要文本；不存在或 Redis 异常时返回 {@code null}
     */
    public String summary(long conversationId) {
        try {
            return redisTemplate.opsForValue().get(summaryKey(conversationId));
        } catch (RuntimeException ex) {
            log.warn("对话摘要读取失败 conversationId={} error={}", conversationId, ex.toString());
            return null;
        }
    }

    /**
     * 保存摘要并续期 24 小时；{@code null} 按空串保存。
     *
     * <p>写入失败只记日志，不向调用方抛异常。
     *
     * @param conversationId 会话 ID
     * @param summary        摘要文本
     */
    public void saveSummary(long conversationId, String summary) {
        try {
            redisTemplate.opsForValue().set(summaryKey(conversationId),
                    summary == null ? "" : summary, TTL);
        } catch (RuntimeException ex) {
            log.warn("对话摘要写入失败 conversationId={} error={}", conversationId, ex.toString());
        }
    }

    /**
     * 是否需要触发摘要：消息条数超过 10 轮（20 条）时返回 {@code true}。
     *
     * <p>正常情况下 {@link #append} 已把列表裁到 20 条，这里的分支主要覆盖
     * 历史脏数据或并发写入导致的超长列表。Redis 异常时按“不需要”降级。
     *
     * @param conversationId 会话 ID
     * @return 消息数 &gt; 20 时为 {@code true}
     */
    public boolean needsSummary(long conversationId) {
        try {
            Long size = redisTemplate.opsForList().size(messagesKey(conversationId));
            return size != null && size > MAX_MESSAGES;
        } catch (RuntimeException ex) {
            log.warn("对话记忆计数失败 conversationId={} error={}", conversationId, ex.toString());
            return false;
        }
    }

    /**
     * 消息列表键。
     */
    private static String messagesKey(long conversationId) {
        return KEY_PREFIX + conversationId + MESSAGES_SUFFIX;
    }

    /**
     * 摘要键。
     */
    private static String summaryKey(long conversationId) {
        return KEY_PREFIX + conversationId + SUMMARY_SUFFIX;
    }

    /**
     * 文本长度，{@code null} 按 0 计；仅用于日志，不落原文。
     */
    private static int lengthOf(String text) {
        return text == null ? 0 : text.length();
    }
}
