package com.localmind.trade.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.seckill.mq.SeckillOrderConsumer;
import com.localmind.trade.seckill.mq.SeckillOrderMessage;
import com.localmind.trade.seckill.service.SeckillOrderService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * TR-35：消费端 ack 策略——成功、毒消息、业务失败、基础设施异常四条分支。
 *
 * <p>约定：只有“重试也不会成功”的失败才 ack；其它异常必须抛回容器，交给
 * {@code DefaultErrorHandler} 重试并最终进死信。
 */
@ExtendWith(MockitoExtension.class)
class SeckillOrderConsumerTest {

    private static final String TOPIC = "seckill-order";
    private static final long OFFSET = 42L;
    private static final Long ACTIVITY_ID = 5000L;
    private static final Long USER_ID = 2L;

    @Mock
    private SeckillOrderService seckillOrderService;

    @Mock
    private Acknowledgment acknowledgment;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private SeckillOrderConsumer seckillOrderConsumer;

    @Test
    void shouldCreateOrderAndAckWhenPayloadValid() {
        seckillOrderConsumer.onMessage(record(validPayload()), acknowledgment);

        verify(seckillOrderService).createFromMessage(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));
        verify(acknowledgment).acknowledge();
    }

    @Test
    void shouldAckWithoutCallingServiceWhenPayloadIsNotJson() {
        // 毒消息：解析失败重试多少次都不会成功，只能 ack 丢弃
        assertThatCode(() -> seckillOrderConsumer.onMessage(record("not-a-json"), acknowledgment))
                .doesNotThrowAnyException();

        verifyNoInteractions(seckillOrderService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    void shouldAckWithoutCallingServiceWhenPayloadIsEmpty() {
        assertThatCode(() -> seckillOrderConsumer.onMessage(record("  "), acknowledgment))
                .doesNotThrowAnyException();

        verifyNoInteractions(seckillOrderService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    void shouldAckWithoutCallingServiceWhenPayloadMissesUserId() {
        assertThatCode(() -> seckillOrderConsumer.onMessage(
                record("{\"activityId\":5000}"), acknowledgment))
                .doesNotThrowAnyException();

        verifyNoInteractions(seckillOrderService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    void shouldAckWhenServiceThrowsBizException() {
        doThrow(new BizException(ErrorCode.CONFLICT, "活动已结束"))
                .when(seckillOrderService).createFromMessage(any(SeckillOrderMessage.class));

        // 业务失败不重试：重放结果一致，ack 掉避免无限重投
        assertThatCode(() -> seckillOrderConsumer.onMessage(record(validPayload()), acknowledgment))
                .doesNotThrowAnyException();

        verify(acknowledgment).acknowledge();
    }

    @Test
    void shouldRethrowAndNotAckWhenServiceThrowsRuntimeException() {
        doThrow(new IllegalStateException("db down"))
                .when(seckillOrderService).createFromMessage(any(SeckillOrderMessage.class));

        // 基础设施异常交给 DefaultErrorHandler 重试 + 死信，绝不能 ack
        assertThatThrownBy(() -> seckillOrderConsumer.onMessage(record(validPayload()), acknowledgment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("db down");

        verify(acknowledgment, never()).acknowledge();
    }

    private String validPayload() {
        return "{\"activityId\":5000,\"userId\":2}";
    }

    private ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>(TOPIC, 0, OFFSET, String.valueOf(ACTIVITY_ID), value);
    }
}
