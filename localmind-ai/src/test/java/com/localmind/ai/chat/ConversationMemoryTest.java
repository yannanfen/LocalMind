package com.localmind.ai.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 对话记忆的单元测试：写入与裁剪、读取与坏数据跳过、摘要、计数、Redis 异常降级。
 *
 * <p>只用 Mockito 模拟 Redis 模板，ObjectMapper 使用真实实例，不启动 Spring 上下文。
 */
@ExtendWith(MockitoExtension.class)
class ConversationMemoryTest {

    private static final long CONVERSATION_ID = 42L;

    private static final String MESSAGES_KEY = "ai:conv:42:msgs";

    private static final String SUMMARY_KEY = "ai:conv:42:summary";

    private static final Duration TTL = Duration.ofHours(24);

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ListOperations<String, String> listOperations;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private ConversationMemory memory;

    private ConversationMemory memory() {
        if (memory == null) {
            memory = new ConversationMemory(redisTemplate, objectMapper);
        }
        return memory;
    }

    /**
     * append 应一次写入两条 JSON（user + assistant），裁剪到最近 20 条并续期 24 小时。
     */
    @Test
    @SuppressWarnings("unchecked")
    void shouldAppendTwoTurnsAndTrimWithTtl() {
        when(redisTemplate.opsForList()).thenReturn(listOperations);

        memory().append(CONVERSATION_ID, "你好", "你好，有什么可以帮你？");

        ArgumentCaptor<List<String>> payloadCaptor = ArgumentCaptor.forClass(List.class);
        verify(listOperations).rightPushAll(eq(MESSAGES_KEY), payloadCaptor.capture());
        List<String> payload = payloadCaptor.getValue();
        assertThat(payload).hasSize(2);
        assertThat(payload.get(0))
                .contains("\"role\":\"user\"")
                .contains("\"content\":\"你好\"");
        assertThat(payload.get(1))
                .contains("\"role\":\"assistant\"")
                .contains("你好，有什么可以帮你？");

        verify(listOperations).trim(MESSAGES_KEY, -20, -1);
        verify(redisTemplate).expire(MESSAGES_KEY, TTL);
    }

    /**
     * recent 按写入顺序反序列化；损坏 JSON 跳过，limit<=0 直接返回空。
     */
    @Test
    void shouldReadRecentTurnsAndSkipBrokenJson() {
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.range(MESSAGES_KEY, -5L, -1L)).thenReturn(List.of(
                "{\"role\":\"user\",\"content\":\"问题\"}",
                "{not-json",
                "{\"role\":\"assistant\",\"content\":\"回答\"}"));

        List<ChatTurn> turns = memory().recent(CONVERSATION_ID, 5);

        assertThat(turns).extracting(ChatTurn::role)
                .containsExactly(ChatTurn.ROLE_USER, ChatTurn.ROLE_ASSISTANT);
        assertThat(turns).extracting(ChatTurn::content)
                .containsExactly("问题", "回答");
        assertThat(memory().recent(CONVERSATION_ID, 0)).isEmpty();
        assertThat(memory().recent(CONVERSATION_ID, -3)).isEmpty();
    }

    /**
     * 摘要读取与写入：写入时带 24 小时 TTL 与摘要键。
     */
    @Test
    void shouldSaveAndLoadSummaryWithTtl() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(SUMMARY_KEY)).thenReturn("历史摘要");

        assertThat(memory().summary(CONVERSATION_ID)).isEqualTo("历史摘要");

        memory().saveSummary(CONVERSATION_ID, "新的摘要");

        verify(valueOperations).set(SUMMARY_KEY, "新的摘要", TTL);
    }

    /**
     * 消息数超过 20 条才需要摘要。
     */
    @Test
    void shouldNeedSummaryOnlyWhenMessageCountExceedsTwenty() {
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        when(listOperations.size(MESSAGES_KEY)).thenReturn(20L);
        assertThat(memory().needsSummary(CONVERSATION_ID)).isFalse();

        when(listOperations.size(MESSAGES_KEY)).thenReturn(21L);
        assertThat(memory().needsSummary(CONVERSATION_ID)).isTrue();
    }

    /**
     * Redis 抛 RuntimeException 时全部降级：写不抛、读返回空、summary 返回 null。
     */
    @Test
    void shouldDegradeGracefullyWhenRedisFails() {
        when(redisTemplate.opsForList()).thenThrow(new RuntimeException("redis down"));
        when(redisTemplate.opsForValue()).thenThrow(new RuntimeException("redis down"));

        assertThatCode(() -> memory().append(CONVERSATION_ID, "你好", "回答"))
                .doesNotThrowAnyException();
        assertThat(memory().recent(CONVERSATION_ID, 5)).isEmpty();
        assertThat(memory().needsSummary(CONVERSATION_ID)).isFalse();
        assertThat(memory().summary(CONVERSATION_ID)).isNull();
        assertThatCode(() -> memory().saveSummary(CONVERSATION_ID, "摘要"))
                .doesNotThrowAnyException();
    }
}
