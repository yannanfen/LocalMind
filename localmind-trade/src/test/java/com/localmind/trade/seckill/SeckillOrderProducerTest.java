package com.localmind.trade.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.seckill.mq.SeckillOrderMessage;
import com.localmind.trade.seckill.mq.SeckillOrderProducer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-35：排队消息生产者——topic/key/JSON 形状与失败转译。
 */
@ExtendWith(MockitoExtension.class)
class SeckillOrderProducerTest {

    private static final String TOPIC = "seckill-order";
    private static final Long ACTIVITY_ID = 5000L;
    private static final Long USER_ID = 2L;
    private static final String EXPECTED_KEY = "5000";
    private static final String EXPECTED_PAYLOAD = "{\"activityId\":5000,\"userId\":2}";

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private SeckillOrderProducer seckillOrderProducer;

    @Test
    void shouldSendJsonPayloadWithActivityIdAsKey() {
        when(kafkaTemplate.send(eq(TOPIC), eq(EXPECTED_KEY), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));

        seckillOrderProducer.send(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(eq(TOPIC), eq(EXPECTED_KEY), payloadCaptor.capture());
        assertThat(payloadCaptor.getValue()).isEqualTo(EXPECTED_PAYLOAD);
    }

    @Test
    void shouldThrowInternalWhenKafkaSendFails() {
        CompletableFuture<SendResult<String, String>> failedFuture = new CompletableFuture<>();
        failedFuture.completeExceptionally(new IllegalStateException("broker unavailable"));
        when(kafkaTemplate.send(eq(TOPIC), eq(EXPECTED_KEY), anyString())).thenReturn(failedFuture);

        assertThatThrownBy(() -> seckillOrderProducer.send(new SeckillOrderMessage(ACTIVITY_ID, USER_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(ex.getMessage()).isEqualTo("抢购排队失败，请稍后重试");
                });
    }

    @Test
    void shouldRejectMessageWithoutUserId() {
        assertThatThrownBy(() -> seckillOrderProducer.send(new SeckillOrderMessage(ACTIVITY_ID, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).isEqualTo("秒杀消息缺少活动或用户");
                });

        // 字段缺失时不得触碰 broker
        verifyNoInteractions(kafkaTemplate);
    }
}
