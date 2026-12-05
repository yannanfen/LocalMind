package com.localmind.trade.seckill;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.seckill.dto.SeckillGrabResult;
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.mq.SeckillOrderMessage;
import com.localmind.trade.seckill.mq.SeckillOrderProducer;
import com.localmind.trade.seckill.service.SeckillCompensationService;
import com.localmind.trade.seckill.service.SeckillGrabService;
import com.localmind.trade.seckill.service.SeckillService;
import com.localmind.trade.seckill.support.SeckillStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-34/TR-35：抢购入口校验、临时入口限流、Lua 原子扣减返回码与排队消息投递。
 */
@ExtendWith(MockitoExtension.class)
class SeckillGrabServiceTest {

    private static final Long ACTIVITY_ID = 5000L;
    private static final Long USER_ID = 2L;
    private static final String STOCK_KEY = "seckill:stock:5000";
    private static final String USERS_KEY = "seckill:users:5000";
    private static final String REQUEST_KEY = "seckill:req:2:5000";

    @Mock
    private SeckillService seckillService;

    @Mock
    private RedisTemplate<String, String> redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private SeckillOrderProducer seckillOrderProducer;

    @Mock
    private SeckillCompensationService compensationService;

    @InjectMocks
    private SeckillGrabService seckillGrabService;

    /* ---------------- 成功与 Lua 返回码 ---------------- */

    @Test
    void grabShouldReturnQueuedAndUseExpectedKeysWhenScriptReturnsOne() {
        givenAvailableActivity();
        givenRequestCount(1L);
        givenScriptResult(1L);

        SeckillGrabResult result = seckillGrabService.grab(ACTIVITY_ID, USER_ID);

        assertThat(result.activityId()).isEqualTo(ACTIVITY_ID);
        assertThat(result.status()).isEqualTo("QUEUED");

        // 首次请求设置 60 秒限流窗口
        verify(redisTemplate).expire(REQUEST_KEY, Duration.ofSeconds(60));
        // KEYS[1]=库存、KEYS[2]=用户集合，顺序与 Lua 脚本一致
        verify(redisTemplate).execute(ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(STOCK_KEY, USERS_KEY)), eq(String.valueOf(USER_ID)));
        // 返回 QUEUED 之前必须已把 (activityId, userId) 投递给 Kafka
        verify(seckillOrderProducer).send(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));
    }

    @Test
    void grabShouldThrowConflictWhenUserAlreadyGrabbed() {
        givenAvailableActivity();
        givenRequestCount(1L);
        givenScriptResult(-2L);

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("请勿重复抢购");
                });
    }

    @Test
    void grabShouldThrowConflictWhenSoldOut() {
        givenAvailableActivity();
        givenRequestCount(1L);
        givenScriptResult(-1L);

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("已售罄");
                });
    }

    @Test
    void grabShouldThrowConflictWhenStockNotPreheated() {
        givenAvailableActivity();
        givenRequestCount(1L);
        givenScriptResult(-3L);

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("活动未开始或已结束");
                });
    }

    /* ---------------- 排队消息投递 ---------------- */

    @Test
    void grabShouldNotSendQueuedMessageWhenSoldOut() {
        givenAvailableActivity();
        givenRequestCount(1L);
        givenScriptResult(-1L);

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOf(BizException.class);

        // 没抢到就不该有排队消息，否则消费者会凭空造出一单
        verifyNoInteractions(seckillOrderProducer);
    }

    @Test
    void grabShouldPropagateInternalWhenEnqueueFails() {
        givenAvailableActivity();
        givenRequestCount(1L);
        givenScriptResult(1L);
        doThrow(new BizException(ErrorCode.INTERNAL, "抢购排队失败，请稍后重试"))
                .when(seckillOrderProducer).send(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));

        // 入队失败不能返回 QUEUED：用户看到受理成功却永远等不到订单
        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(ex.getMessage()).isEqualTo("抢购排队失败，请稍后重试");
                });

        // “库存已扣、消息没发”：必须同步回滚本次占用，且仍然把原始失败抛给用户
        verify(compensationService).compensate(ACTIVITY_ID, USER_ID);
    }

    @Test
    void grabShouldStillThrowOriginalFailureWhenCompensationAlsoFails() {
        givenAvailableActivity();
        givenRequestCount(1L);
        givenScriptResult(1L);
        doThrow(new BizException(ErrorCode.INTERNAL, "抢购排队失败，请稍后重试"))
                .when(seckillOrderProducer).send(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));
        doThrow(new BizException(ErrorCode.INTERNAL, "秒杀补偿失败"))
                .when(compensationService).compensate(ACTIVITY_ID, USER_ID);

        // 补偿失败不能覆盖原始入队异常；残留差异交给对账任务告警
        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(ex.getMessage()).isEqualTo("抢购排队失败，请稍后重试");
                });
    }

    /* ---------------- 活动校验 ---------------- */

    @Test
    void grabShouldPropagateNotFoundWhenActivityMissing() {
        when(seckillService.require(ACTIVITY_ID))
                .thenThrow(new BizException(ErrorCode.NOT_FOUND, "活动不存在"));

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("活动不存在");
                });

        verifyNoInteractions(redisTemplate);
    }

    @Test
    void grabShouldRejectOfflineActivity() {
        LocalDateTime now = LocalDateTime.now();
        givenActivity(SeckillStatus.OFFLINE, now.minusMinutes(1), now.plusHours(1));

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("活动未开始或已结束");
                });

        verifyNoInteractions(redisTemplate);
    }

    @Test
    void grabShouldRejectBeforeStart() {
        LocalDateTime now = LocalDateTime.now();
        givenActivity(SeckillStatus.ONLINE, now.plusMinutes(1), now.plusHours(1));

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("活动未开始或已结束");
                });

        verifyNoInteractions(redisTemplate);
    }

    @Test
    void grabShouldRejectAfterEnd() {
        LocalDateTime now = LocalDateTime.now();
        givenActivity(SeckillStatus.ONLINE, now.minusHours(2), now.minusMinutes(1));

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("活动未开始或已结束");
                });

        verifyNoInteractions(redisTemplate);
    }

    /* ---------------- 临时入口限流 ---------------- */

    @Test
    void grabShouldRejectWhenRateLimitExceeded() {
        givenAvailableActivity();
        givenRequestCount(21L);

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS);
                    assertThat(ex.getMessage()).isEqualTo("操作过于频繁，请稍后再试");
                });

        // 超限请求不得触发扣减脚本，也不重复设置窗口
        verify(redisTemplate, never()).execute(ArgumentMatchers.<RedisScript<Long>>any(),
                anyList(), eq(String.valueOf(USER_ID)));
        verify(redisTemplate, never()).expire(anyString(), any(Duration.class));
    }

    @Test
    void grabShouldAllowTwentiethRequestInWindow() {
        givenAvailableActivity();
        givenRequestCount(20L);
        givenScriptResult(1L);

        SeckillGrabResult result = seckillGrabService.grab(ACTIVITY_ID, USER_ID);

        assertThat(result.status()).isEqualTo("QUEUED");
        // 第 20 次不是窗口首个请求，不再刷新 TTL
        verify(redisTemplate, never()).expire(anyString(), any(Duration.class));
        verify(redisTemplate).execute(ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(STOCK_KEY, USERS_KEY)), eq(String.valueOf(USER_ID)));
    }

    /* ---------------- Redis 异常 ---------------- */

    @Test
    void grabShouldWrapRedisFailureAsInternal() {
        givenAvailableActivity();
        givenRequestCount(1L);
        when(redisTemplate.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(),
                eq(String.valueOf(USER_ID))))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(ex.getMessage()).isEqualTo("系统繁忙，请稍后再试");
                });
    }

    @Test
    void grabShouldWrapUnknownScriptCodeAsInternal() {
        givenAvailableActivity();
        givenRequestCount(1L);
        givenScriptResult(99L);

        assertThatThrownBy(() -> seckillGrabService.grab(ACTIVITY_ID, USER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(ex.getMessage()).isEqualTo("系统繁忙，请稍后再试");
                });
    }

    /* ---------------- fixtures ---------------- */

    private void givenAvailableActivity() {
        LocalDateTime now = LocalDateTime.now();
        givenActivity(SeckillStatus.ONLINE, now.minusMinutes(1), now.plusHours(1));
    }

    private void givenActivity(int status, LocalDateTime startAt, LocalDateTime endAt) {
        SeckillActivity activity = new SeckillActivity();
        activity.setId(ACTIVITY_ID);
        activity.setShopId(100L);
        activity.setProductId(1000L);
        activity.setStock(10);
        activity.setStartAt(startAt);
        activity.setEndAt(endAt);
        activity.setStatus(status);
        when(seckillService.require(ACTIVITY_ID)).thenReturn(activity);
    }

    private void givenRequestCount(long count) {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.increment(REQUEST_KEY)).thenReturn(count);
    }

    private void givenScriptResult(long result) {
        when(redisTemplate.execute(ArgumentMatchers.<RedisScript<Long>>any(), anyList(),
                eq(String.valueOf(USER_ID))))
                .thenReturn(result);
    }
}
