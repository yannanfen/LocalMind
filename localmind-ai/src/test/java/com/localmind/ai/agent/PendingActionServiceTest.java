package com.localmind.ai.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.ai.agent.entity.ShopBooking;
import com.localmind.ai.agent.mapper.ShopBookingMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import java.time.Duration;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * {@link PendingActionService} 单元测试（AI-31）。
 *
 * <p>Redis 与数据库都用 Mockito 模拟，不启动 Spring、不联网。
 */
@ExtendWith(MockitoExtension.class)
class PendingActionServiceTest {

    private static final Long USER_ID = 7L;
    private static final Long SHOP_ID = 9L;
    private static final String ACTION_ID = "pa_1";
    private static final String ACTION_KEY = "ai:action:" + ACTION_ID;
    private static final String USED_KEY = "ai:action:used:" + ACTION_ID;
    private static final String RESULT_KEY = "ai:action:result:" + ACTION_ID;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private ShopBookingMapper bookingMapper;

    private PendingActionService service;

    @BeforeEach
    void setUp() {
        service = new PendingActionService(redisTemplate, bookingMapper);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void createStoresPendingActionWithFiveMinuteTtl() throws Exception {
        PendingAction action = service.create(USER_ID, SHOP_ID, 2, "2026-12-06 18:00", " 靠窗 ");

        assertThat(action.id()).startsWith("pa_");
        assertThat(LocalDateTime.parse(action.arriveAt())).isEqualTo(LocalDateTime.of(2026, 12, 6, 18, 0));
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq("ai:action:" + action.id()), jsonCaptor.capture(),
                eq(Duration.ofMinutes(5)));
        PendingAction stored = MAPPER.readValue(jsonCaptor.getValue(), PendingAction.class);
        assertThat(stored.userId()).isEqualTo(USER_ID);
        assertThat(stored.shopId()).isEqualTo(SHOP_ID);
        assertThat(stored.partySize()).isEqualTo(2);
        assertThat(stored.remark()).isEqualTo("靠窗");
    }

    @Test
    void createRejectsInvalidPartySize() {
        assertThatThrownBy(() -> service.create(USER_ID, SHOP_ID, 0, "2026-12-06 18:00", null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("就餐人数");
    }

    @Test
    void getRejectsActionOfAnotherUser() throws Exception {
        when(valueOperations.get(ACTION_KEY)).thenReturn(jsonOf(99L));

        assertThatThrownBy(() -> service.get(USER_ID, ACTION_ID))
                .isInstanceOf(BizException.class)
                .hasMessage(PendingActionService.MESSAGE_NOT_FOUND);
    }

    @Test
    void getRejectsExpiredAction() {
        when(valueOperations.get(ACTION_KEY)).thenReturn(null);

        assertThatThrownBy(() -> service.get(USER_ID, ACTION_ID))
                .isInstanceOf(BizException.class)
                .hasMessage(PendingActionService.MESSAGE_NOT_FOUND);
    }

    @Test
    void confirmCreatesBookingAndWritesResult() throws Exception {
        when(valueOperations.get(ACTION_KEY)).thenReturn(jsonOf(USER_ID));
        when(valueOperations.setIfAbsent(USED_KEY, "1", Duration.ofMinutes(10))).thenReturn(true);
        when(bookingMapper.insert(any(ShopBooking.class))).thenAnswer(invocation -> {
            ShopBooking booking = invocation.getArgument(0);
            booking.setId(500L);
            return 1;
        });

        Long bookingId = service.confirm(USER_ID, ACTION_ID);

        assertThat(bookingId).isEqualTo(500L);
        ArgumentCaptor<ShopBooking> bookingCaptor = ArgumentCaptor.forClass(ShopBooking.class);
        verify(bookingMapper).insert(bookingCaptor.capture());
        ShopBooking booking = bookingCaptor.getValue();
        assertThat(booking.getUserId()).isEqualTo(USER_ID);
        assertThat(booking.getShopId()).isEqualTo(SHOP_ID);
        assertThat(booking.getPartySize()).isEqualTo(2);
        assertThat(booking.getArriveAt()).isEqualTo(LocalDateTime.of(2026, 12, 6, 18, 0));
        assertThat(booking.getStatus()).isEqualTo("CREATED");
        verify(valueOperations).set(RESULT_KEY, "500", Duration.ofMinutes(10));
    }

    @Test
    void confirmIsIdempotentForRepeatedRequests() throws Exception {
        when(valueOperations.get(ACTION_KEY)).thenReturn(jsonOf(USER_ID));
        when(valueOperations.get(RESULT_KEY)).thenReturn(null, "500");
        when(valueOperations.setIfAbsent(USED_KEY, "1", Duration.ofMinutes(10))).thenReturn(true);
        when(bookingMapper.insert(any(ShopBooking.class))).thenAnswer(invocation -> {
            ShopBooking booking = invocation.getArgument(0);
            booking.setId(500L);
            return 1;
        });

        assertThat(service.confirm(USER_ID, ACTION_ID)).isEqualTo(500L);
        assertThat(service.confirm(USER_ID, ACTION_ID)).isEqualTo(500L);

        verify(bookingMapper, times(1)).insert(any(ShopBooking.class));
        verify(valueOperations, times(1)).setIfAbsent(USED_KEY, "1", Duration.ofMinutes(10));
    }

    @Test
    void confirmRejectsConcurrentConfirmationWithoutResult() throws Exception {
        when(valueOperations.get(ACTION_KEY)).thenReturn(jsonOf(USER_ID));
        when(valueOperations.setIfAbsent(USED_KEY, "1", Duration.ofMinutes(10))).thenReturn(false);

        assertThatThrownBy(() -> service.confirm(USER_ID, ACTION_ID))
                .isInstanceOf(BizException.class)
                .hasMessage(PendingActionService.MESSAGE_CONFLICT)
                .isInstanceOfSatisfying(BizException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.CONFLICT));
    }

    private static String jsonOf(Long userId) throws Exception {
        return MAPPER.writeValueAsString(new PendingAction(ACTION_ID, userId, SHOP_ID, 2,
                "2026-12-06T18:00:00", null, "2026-12-06T12:00:00"));
    }
}
