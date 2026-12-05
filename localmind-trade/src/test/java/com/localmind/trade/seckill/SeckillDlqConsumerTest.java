package com.localmind.trade.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.seckill.mq.SeckillDlqConsumer;
import com.localmind.trade.seckill.service.SeckillCompensationService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * TR-36：死信消费者的 ack 策略——补偿成功才 ack，毒消息直接 ack，补偿失败必须外抛。
 */
@ExtendWith(MockitoExtension.class)
class SeckillDlqConsumerTest {

    private static final String DLQ_TOPIC = "seckill-order-dlq";
    private static final long OFFSET = 7L;
    private static final Long ACTIVITY_ID = 5000L;
    private static final Long USER_ID = 2L;

    @Mock
    private SeckillCompensationService compensationService;

    @Mock
    private Acknowledgment acknowledgment;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private SeckillDlqConsumer seckillDlqConsumer;

    @Test
    void shouldCompensateAndAckWhenPayloadValid() {
        seckillDlqConsumer.onMessage(record("{\"activityId\":5000,\"userId\":2}"), acknowledgment);

        verify(compensationService).compensate(ACTIVITY_ID, USER_ID);
        verify(acknowledgment).acknowledge();
    }

    @Test
    void shouldAckWithoutCompensationWhenPayloadIsNotJson() {
        // 死信里的毒消息重试多少次都不会变好，只能 ack 丢弃
        assertThatCode(() -> seckillDlqConsumer.onMessage(record("not-a-json"), acknowledgment))
                .doesNotThrowAnyException();

        verifyNoInteractions(compensationService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    void shouldAckWithoutCompensationWhenPayloadIsEmpty() {
        assertThatCode(() -> seckillDlqConsumer.onMessage(record("  "), acknowledgment))
                .doesNotThrowAnyException();

        verifyNoInteractions(compensationService);
        verify(acknowledgment).acknowledge();
    }

    @Test
    void shouldRethrowAndNotAckWhenCompensationFails() {
        doThrow(new BizException(ErrorCode.INTERNAL, "秒杀补偿失败"))
                .when(compensationService).compensate(anyLong(), anyLong());

        // 补偿失败绝不能 ack：不提交位移，容器重试直到库存退回
        assertThatThrownBy(() -> seckillDlqConsumer.onMessage(
                record("{\"activityId\":5000,\"userId\":2}"), acknowledgment))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(ex.getMessage()).isEqualTo("秒杀补偿失败");
                });

        verify(acknowledgment, never()).acknowledge();
    }

    private ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>(DLQ_TOPIC, 0, OFFSET, String.valueOf(ACTIVITY_ID), value);
    }
}
