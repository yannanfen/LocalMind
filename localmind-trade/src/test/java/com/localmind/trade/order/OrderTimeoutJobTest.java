package com.localmind.trade.order;

import com.localmind.trade.order.job.OrderTimeoutJob;
import com.localmind.trade.order.service.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-24：超时关单任务的扫描口径、逐单容错与 ZSet 成员清理。
 *
 * <p>关键不变量：扫描用业务时区的 epoch 秒做上界、单轮 LIMIT 200；每条命令都调用
 * {@code cancelInternal(orderNo, "TIMEOUT")}；无论成功、幂等还是抛异常，成员都要被移除，
 * 否则过期成员会在每 30 秒一轮的扫描中反复命中。
 */
@ExtendWith(MockitoExtension.class)
class OrderTimeoutJobTest {

    private static final String ORDER_NO_A = "LM20261205203000111111";
    private static final String ORDER_NO_B = "LM20261205203000222222";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ZSetOperations<String, String> zSetOperations;

    @Mock
    private OrderService orderService;

    private OrderTimeoutJob job;

    @BeforeEach
    void setUp() {
        when(stringRedisTemplate.opsForZSet()).thenReturn(zSetOperations);
        job = new OrderTimeoutJob(stringRedisTemplate, orderService);
    }

    @Test
    void scanShouldCancelEveryExpiredOrderAndRemoveEveryMember() {
        when(zSetOperations.rangeByScore(eq(OrderService.ORDER_EXPIRE_KEY), eq(0D), anyDouble(), eq(0L), eq(200L)))
                .thenReturn(new LinkedHashSet<>(List.of(ORDER_NO_A, ORDER_NO_B)));

        job.scan();

        // 两单都按 TIMEOUT 关单（reason 字面量必须是 TIMEOUT，直接书写以锁定契约）
        verify(orderService).cancelInternal(ORDER_NO_A, "TIMEOUT");
        verify(orderService).cancelInternal(ORDER_NO_B, "TIMEOUT");
        // 成功关单后移除成员，避免下一轮重复扫描
        verify(zSetOperations).remove(OrderService.ORDER_EXPIRE_KEY, ORDER_NO_A);
        verify(zSetOperations).remove(OrderService.ORDER_EXPIRE_KEY, ORDER_NO_B);
    }

    @Test
    void scanShouldUseBusinessZoneEpochSecondAsUpperBound() {
        when(zSetOperations.rangeByScore(eq(OrderService.ORDER_EXPIRE_KEY), eq(0D), anyDouble(), eq(0L), eq(200L)))
                .thenReturn(new LinkedHashSet<>(List.of(ORDER_NO_A)));

        long before = ZonedDateTime.now(ZONE).toEpochSecond();
        job.scan();
        long after = ZonedDateTime.now(ZONE).toEpochSecond();

        // score 是 expire_at 在 Asia/Shanghai 的 epoch 秒；上界必须与之同口径，且落在本次调用的时间窗内
        ArgumentCaptor<Double> upperBoundCaptor = ArgumentCaptor.forClass(Double.class);
        verify(zSetOperations).rangeByScore(
                eq(OrderService.ORDER_EXPIRE_KEY), eq(0D), upperBoundCaptor.capture(), eq(0L), eq(200L));
        assertThat(upperBoundCaptor.getValue().longValue()).isBetween(before, after);
    }

    @Test
    void scanShouldContinueWithNextOrderWhenOneCancellationFails() {
        when(zSetOperations.rangeByScore(eq(OrderService.ORDER_EXPIRE_KEY), eq(0D), anyDouble(), eq(0L), eq(200L)))
                .thenReturn(new LinkedHashSet<>(List.of(ORDER_NO_A, ORDER_NO_B)));
        // 第一单抛异常（如 DB 瞬时失败），不能中断整轮扫描
        doThrow(new IllegalStateException("db down"))
                .when(orderService).cancelInternal(ORDER_NO_A, "TIMEOUT");

        assertThatCode(() -> job.scan()).doesNotThrowAnyException();

        verify(orderService).cancelInternal(ORDER_NO_A, "TIMEOUT");
        verify(orderService).cancelInternal(ORDER_NO_B, "TIMEOUT");
        // 失败单的成员同样要移除，否则会一直命中并阻塞单轮配额
        verify(zSetOperations).remove(OrderService.ORDER_EXPIRE_KEY, ORDER_NO_A);
        verify(zSetOperations).remove(OrderService.ORDER_EXPIRE_KEY, ORDER_NO_B);
    }

    @Test
    void scanShouldRemoveMembersWhoseOrdersAreAlreadyPaidOrMissing() {
        when(zSetOperations.rangeByScore(eq(OrderService.ORDER_EXPIRE_KEY), eq(0D), anyDouble(), eq(0L), eq(200L)))
                .thenReturn(new LinkedHashSet<>(List.of(ORDER_NO_A, ORDER_NO_B)));
        // cancelInternal 对已支付/不存在的订单静默返回（void 默认什么都不做），任务仍须清理成员
        job.scan();

        verify(orderService).cancelInternal(ORDER_NO_A, "TIMEOUT");
        verify(orderService).cancelInternal(ORDER_NO_B, "TIMEOUT");
        verify(zSetOperations).remove(OrderService.ORDER_EXPIRE_KEY, ORDER_NO_A);
        verify(zSetOperations).remove(OrderService.ORDER_EXPIRE_KEY, ORDER_NO_B);
    }

    @Test
    void scanShouldDoNothingWhenNoOrderExpired() {
        when(zSetOperations.rangeByScore(eq(OrderService.ORDER_EXPIRE_KEY), eq(0D), anyDouble(), eq(0L), eq(200L)))
                .thenReturn(Set.of());

        job.scan();

        verifyNoInteractions(orderService);
        // 没有到期订单时不得产生任何移除调用（remove 是可变参数，这里按单个 member 元素匹配）
        verify(zSetOperations, never()).remove(eq(OrderService.ORDER_EXPIRE_KEY), anyString());
    }
}
