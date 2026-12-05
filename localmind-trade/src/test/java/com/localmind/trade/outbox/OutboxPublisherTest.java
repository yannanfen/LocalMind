package com.localmind.trade.outbox;

import com.localmind.trade.order.entity.OutboxEvent;
import com.localmind.trade.order.mapper.OutboxEventMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link OutboxPublisher} 单元测试：纯 Mockito，不启动 Spring/Redis/Kafka。
 *
 * <p>用 {@code CompletableFuture.completedFuture(null)} 模拟 broker ack，
 * 用 {@code failedFuture} 模拟发送失败；锁的 Lua 释放只验证调用，不解析脚本内容。
 */
@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {

    @Mock
    private OutboxEventMapper outboxEventMapper;

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        publisher = new OutboxPublisher(outboxEventMapper, kafkaTemplate, redisTemplate);
    }

    @Test
    @DisplayName("抢不到锁：本轮不查库、不发送")
    void shouldSkipWhenLockNotAcquired() {
        when(valueOperations.setIfAbsent(eq(OutboxPublisher.LOCK_KEY), anyString(), eq(OutboxPublisher.LOCK_TTL)))
                .thenReturn(false);

        publisher.publishPending();

        verifyNoInteractions(outboxEventMapper, kafkaTemplate);
    }

    @Test
    @DisplayName("发送成功：状态置 SENT 并更新")
    void shouldMarkSentOnSuccess() {
        givenLockAcquired();
        OutboxEvent event = newEvent(1L, "ORDER_CREATED");
        when(outboxEventMapper.selectList(any())).thenReturn(List.of(event));
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(ack());

        publisher.publishPending();

        assertThat(event.getStatus()).isEqualTo("SENT");
        assertThat(event.getNextRetryAt()).isNull();
        verify(outboxEventMapper).updateById(event);
        verify(kafkaTemplate).send(eq("localmind-order-events"), eq("ORDER-1"), eq(event.getPayload()));
    }

    @Test
    @DisplayName("发送失败：retry_count+1，按 1s 退避安排下次投递")
    void shouldScheduleRetryWithBackoffOnFailure() {
        givenLockAcquired();
        OutboxEvent event = newEvent(1L, "ORDER_CREATED");
        when(outboxEventMapper.selectList(any())).thenReturn(List.of(event));
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(failedSend());

        LocalDateTime before = LocalDateTime.now();
        publisher.publishPending();
        LocalDateTime after = LocalDateTime.now();

        assertThat(event.getStatus()).isEqualTo(OutboxService.STATUS_NEW);
        assertThat(event.getRetryCount()).isEqualTo(1);
        assertThat(event.getNextRetryAt()).isBetween(before.plusSeconds(1), after.plusSeconds(2));
        verify(outboxEventMapper).updateById(event);
    }

    @Test
    @DisplayName("发送失败：退避时间随失败次数指数增长（第 3 次失败 = 4s）")
    void retryDelayShouldGrowExponentially() {
        givenLockAcquired();
        OutboxEvent event = newEvent(1L, "ORDER_PAID");
        event.setRetryCount(2);
        when(outboxEventMapper.selectList(any())).thenReturn(List.of(event));
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(failedSend());

        LocalDateTime before = LocalDateTime.now();
        publisher.publishPending();
        LocalDateTime after = LocalDateTime.now();

        assertThat(event.getRetryCount()).isEqualTo(3);
        assertThat(event.getNextRetryAt()).isBetween(before.plusSeconds(4), after.plusSeconds(5));
        assertThat(OutboxPublisher.retryDelay(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(OutboxPublisher.retryDelay(2)).isEqualTo(Duration.ofSeconds(2));
        assertThat(OutboxPublisher.retryDelay(4)).isEqualTo(Duration.ofSeconds(8));
        assertThat(OutboxPublisher.retryDelay(30)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("达到 5 次失败：置 FAILED，不再安排重试")
    void shouldMarkFailedWhenAttemptsReachLimit() {
        givenLockAcquired();
        OutboxEvent event = newEvent(1L, "ORDER_CANCELLED");
        event.setRetryCount(OutboxPublisher.MAX_ATTEMPTS - 1);
        when(outboxEventMapper.selectList(any())).thenReturn(List.of(event));
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(failedSend());

        publisher.publishPending();

        assertThat(event.getRetryCount()).isEqualTo(5);
        assertThat(event.getStatus()).isEqualTo("FAILED");
        assertThat(event.getNextRetryAt()).isNull();
        verify(outboxEventMapper).updateById(event);
    }

    @Test
    @DisplayName("批量上限：一次最多处理 100 条")
    void shouldProcessAtMostOneHundredEventsPerRound() {
        givenLockAcquired();
        List<OutboxEvent> events = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            events.add(newEvent(i + 1L, "ORDER_CREATED"));
        }
        when(outboxEventMapper.selectList(any())).thenReturn(events);
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(ack());

        publisher.publishPending();

        verify(kafkaTemplate, times(OutboxPublisher.BATCH_SIZE))
                .send(anyString(), anyString(), anyString());
        verify(outboxEventMapper, times(OutboxPublisher.BATCH_SIZE)).updateById(any(OutboxEvent.class));
    }

    @Test
    @DisplayName("锁：处理完成后通过 Lua 比对 token 释放")
    void shouldReleaseLockWithToken() {
        givenLockAcquired();
        when(outboxEventMapper.selectList(any())).thenThrow(new IllegalStateException("db down"));

        publisher.publishPending();

        verify(redisTemplate).execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(OutboxPublisher.LOCK_KEY)),
                anyString());
    }

    @Test
    @DisplayName("单条异常不中断整批：第一条失败，第二条仍成功")
    void shouldContinueBatchWhenOneEventFails() {
        givenLockAcquired();
        OutboxEvent failed = newEvent(1L, "ORDER_CREATED");
        OutboxEvent succeeded = newEvent(2L, "ORDER_PAID");
        when(outboxEventMapper.selectList(any())).thenReturn(List.of(failed, succeeded));
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(failedSend(), ack());

        publisher.publishPending();

        assertThat(failed.getStatus()).isEqualTo(OutboxService.STATUS_NEW);
        assertThat(failed.getRetryCount()).isEqualTo(1);
        assertThat(succeeded.getStatus()).isEqualTo("SENT");
        verify(outboxEventMapper, times(2)).updateById(any(OutboxEvent.class));
    }

    @Test
    @DisplayName("Redis 抢锁异常：跳过本轮，不查库不发送")
    void shouldSkipWhenLockAcquisitionThrows() {
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        publisher.publishPending();

        verifyNoInteractions(outboxEventMapper, kafkaTemplate);
    }

    @Test
    @DisplayName("topic 映射：已知事件走专属 topic，未知事件走默认 topic")
    void shouldResolveTopicByEventType() {
        assertThat(OutboxPublisher.resolveTopic("ORDER_CREATED")).isEqualTo("localmind-order-events");
        assertThat(OutboxPublisher.resolveTopic("ORDER_CANCELLED")).isEqualTo("localmind-order-events");
        assertThat(OutboxPublisher.resolveTopic("UNKNOWN_EVENT")).isEqualTo(OutboxPublisher.DEFAULT_TOPIC);
    }

    /* ---------------- 辅助方法 ---------------- */

    private void givenLockAcquired() {
        when(valueOperations.setIfAbsent(eq(OutboxPublisher.LOCK_KEY), anyString(), eq(OutboxPublisher.LOCK_TTL)))
                .thenReturn(true);
    }

    private static OutboxEvent newEvent(long id, String eventType) {
        OutboxEvent event = new OutboxEvent();
        event.setId(id);
        event.setAggregateType("ORDER");
        event.setAggregateId("ORDER-" + id);
        event.setEventType(eventType);
        event.setPayload("{\"id\":" + id + "}");
        event.setStatus(OutboxService.STATUS_NEW);
        event.setRetryCount(0);
        return event;
    }

    private static CompletableFuture<SendResult<String, String>> ack() {
        return CompletableFuture.completedFuture(null);
    }

    private static CompletableFuture<SendResult<String, String>> failedSend() {
        return CompletableFuture.failedFuture(new IllegalStateException("broker down"));
    }
}
