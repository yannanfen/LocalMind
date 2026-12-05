package com.localmind.trade.order;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.order.entity.Order;
import com.localmind.trade.order.entity.OrderItem;
import com.localmind.trade.order.entity.OutboxEvent;
import com.localmind.trade.order.mapper.OrderItemMapper;
import com.localmind.trade.order.mapper.OrderMapper;
import com.localmind.trade.order.mapper.OutboxEventMapper;
import com.localmind.trade.order.service.OrderNoGenerator;
import com.localmind.trade.order.service.OrderService;
import com.localmind.trade.order.service.StockService;
import com.localmind.trade.order.support.OrderStatus;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.shop.service.ShopService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-24 / TR-25：超时关单 {@code cancelInternal} 与支付回调状态流转 {@code markPaid}。
 *
 * <p>覆盖：CREATED 订单超时关单产生全部副作用（回补库存/释放券/移除 ZSet/Outbox= TIMEOUT）、
 * 非 CREATED 与不存在时静默、条件更新 0 行的幂等；{@code markPaid} 成功置 PAID + Outbox、
 * 重复回调幂等不重复写 Outbox、已取消订单 CONFLICT、订单不存在 NOT_FOUND。
 */
@ExtendWith(MockitoExtension.class)
class OrderServiceTimeoutTest {

    private static final Long USER_ID = 10L;
    private static final Long SHOP_ID = 100L;
    private static final Long ORDER_ID = 1000L;
    private static final String ORDER_NO = "LM20261205203000123456";
    private static final String PAY_NO = "PAY20261205203500987654";
    private static final Long COUPON_ID = 77L;
    private static final Long PRODUCT_A = 1L;
    private static final Long PRODUCT_B = 2L;
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 5, 20, 30);

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        // LambdaQueryWrapper/LambdaUpdateWrapper 渲染 SQL 段需要 MyBatis-Plus 的列缓存，
        // 纯 Mockito 单测不启动 MyBatis，按 OrderServiceCancelTest 的方式手动初始化。
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Order.class);
        TableInfoHelper.initTableInfo(assistant, OrderItem.class);
    }

    @Mock
    private ShopService shopService;

    @Mock
    private ProductMapper productMapper;

    @Mock
    private StockService stockService;

    @Mock
    private CouponService couponService;

    @Mock
    private OrderNoGenerator orderNoGenerator;

    @Mock
    private OrderMapper orderMapper;

    @Mock
    private OrderItemMapper orderItemMapper;

    @Mock
    private OutboxEventMapper outboxEventMapper;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ZSetOperations<String, String> zSetOperations;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private OrderService orderService;

    @BeforeEach
    void setUpRedis() {
        // 静默路径不会触碰 Redis；lenient 避免 strict stubbing 误报
        lenient().when(stringRedisTemplate.opsForZSet()).thenReturn(zSetOperations);
    }

    /* ---------------- cancelInternal ---------------- */

    @Test
    @SuppressWarnings("unchecked")
    void cancelInternalShouldCancelCreatedOrderWithTimeoutSideEffects() throws Exception {
        when(orderMapper.selectOne(any())).thenReturn(createdOrder(COUPON_ID));
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(orderItemMapper.selectList(any())).thenReturn(List.of(
                item(PRODUCT_A, 2, "26.00"),
                item(PRODUCT_B, 1, "12.00")));

        orderService.cancelInternal(ORDER_NO, OrderService.CANCEL_REASON_TIMEOUT);

        // 条件更新仍是 CAS：id + status=CREATED，并写入 cancelled_at
        ArgumentCaptor<LambdaUpdateWrapper<Order>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(orderMapper).update(isNull(), updateCaptor.capture());
        LambdaUpdateWrapper<Order> updateWrapper = updateCaptor.getValue();
        assertThat(updateWrapper.getSqlSet().toLowerCase()).contains("status", "cancelled_at");
        assertThat(updateWrapper.getSqlSegment().toLowerCase()).contains("id", "status");
        assertThat(updateWrapper.getParamNameValuePairs().values())
                .contains(OrderStatus.CREATED, OrderStatus.CANCELLED);

        // 副作用与用户取消完全一致：逐条回补库存、按 (couponId, orderId) 释放券
        verify(productMapper).restoreStock(PRODUCT_A, 2);
        verify(productMapper).restoreStock(PRODUCT_B, 1);
        verify(productMapper, times(2)).restoreStock(anyLong(), anyInt());
        verify(couponService).release(COUPON_ID, ORDER_ID);
        verify(zSetOperations).remove(OrderService.ORDER_EXPIRE_KEY, ORDER_NO);

        // reason 原样进 payload：超时关单必须是 TIMEOUT，而不是 USER_CANCEL
        ArgumentCaptor<OutboxEvent> outboxCaptor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventMapper).insert(outboxCaptor.capture());
        OutboxEvent event = outboxCaptor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("ORDER");
        assertThat(event.getAggregateId()).isEqualTo(ORDER_NO);
        assertThat(event.getEventType()).isEqualTo("ORDER_CANCELLED");
        assertThat(event.getStatus()).isEqualTo("NEW");
        assertThat(event.getRetryCount()).isZero();
        JsonNode payload = objectMapper.readTree(event.getPayload());
        assertThat(payload.get("orderNo").asText()).isEqualTo(ORDER_NO);
        assertThat(payload.get("reason").asText()).isEqualTo("TIMEOUT");
        assertThat(payload.get("userId").asLong()).isEqualTo(USER_ID);

        // 抢占成功就不再回查，避免多余的一次 DB 读
        verify(orderMapper, never()).selectById(anyLong());
    }

    @Test
    void cancelInternalShouldSilentlySkipPaidOrderWithoutSideEffects() {
        Order paid = createdOrder(COUPON_ID);
        paid.setStatus(OrderStatus.PAID);
        paid.setPaidAt(CREATED_AT.plusMinutes(2));
        when(orderMapper.selectOne(any())).thenReturn(paid);

        assertThatCode(() -> orderService.cancelInternal(ORDER_NO, OrderService.CANCEL_REASON_TIMEOUT))
                .doesNotThrowAnyException();

        // 已支付：不抢取消权、不回补、不释放券、不写 Outbox、不动 ZSet（成员由任务侧清理）
        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(productMapper, couponService, outboxEventMapper, zSetOperations);
    }

    @Test
    void cancelInternalShouldSilentlySkipMissingOrder() {
        when(orderMapper.selectOne(any())).thenReturn(null);

        assertThatCode(() -> orderService.cancelInternal(ORDER_NO, OrderService.CANCEL_REASON_TIMEOUT))
                .doesNotThrowAnyException();

        // 订单不存在不抛异常（任务侧据此继续下一单），也不产生任何副作用
        verify(orderMapper, never()).update(any(), any());
        verify(orderMapper, never()).selectById(anyLong());
        verifyNoInteractions(productMapper, couponService, outboxEventMapper, zSetOperations);
    }

    @Test
    void cancelInternalShouldBeIdempotentWhenConcurrentCancelWinsTheRace() {
        when(orderMapper.selectOne(any())).thenReturn(createdOrder(COUPON_ID));
        // 预读仍是 CREATED，条件更新被用户取消抢先
        when(orderMapper.update(isNull(), any())).thenReturn(0);
        Order cancelled = createdOrder(COUPON_ID);
        cancelled.setStatus(OrderStatus.CANCELLED);
        cancelled.setCancelledAt(CREATED_AT.plusMinutes(1));
        when(orderMapper.selectById(ORDER_ID)).thenReturn(cancelled);

        assertThatCode(() -> orderService.cancelInternal(ORDER_NO, OrderService.CANCEL_REASON_TIMEOUT))
                .doesNotThrowAnyException();

        // 幂等：不再执行回补/释放/Outbox/ZSet 移除，避免重复副作用
        verifyNoInteractions(productMapper, couponService, outboxEventMapper, zSetOperations);
    }

    @Test
    void cancelInternalShouldSilentlySkipWhenOrderPaidBeforeConditionalUpdate() {
        when(orderMapper.selectOne(any())).thenReturn(createdOrder(COUPON_ID));
        when(orderMapper.update(isNull(), any())).thenReturn(0);
        Order paid = createdOrder(COUPON_ID);
        paid.setStatus(OrderStatus.PAID);
        paid.setPaidAt(CREATED_AT.plusMinutes(1));
        when(orderMapper.selectById(ORDER_ID)).thenReturn(paid);

        assertThatCode(() -> orderService.cancelInternal(ORDER_NO, OrderService.CANCEL_REASON_TIMEOUT))
                .doesNotThrowAnyException();

        // 支付回调赢了：不能把已支付订单关掉，也不能产生取消副作用
        verifyNoInteractions(productMapper, couponService, outboxEventMapper, zSetOperations);
    }

    /* ---------------- markPaid ---------------- */

    @Test
    @SuppressWarnings("unchecked")
    void markPaidShouldTransitionCreatedOrderToPaidAndWriteOutbox() throws Exception {
        when(orderMapper.update(isNull(), any())).thenReturn(1);

        orderService.markPaid(ORDER_NO, PAY_NO);

        // CAS 必须锁定 order_no + status=CREATED，并同时写 status/paid_at
        ArgumentCaptor<LambdaUpdateWrapper<Order>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(orderMapper).update(isNull(), updateCaptor.capture());
        LambdaUpdateWrapper<Order> updateWrapper = updateCaptor.getValue();
        assertThat(updateWrapper.getSqlSet().toLowerCase()).contains("status", "paid_at");
        assertThat(updateWrapper.getSqlSegment().toLowerCase()).contains("order_no", "status");
        assertThat(updateWrapper.getParamNameValuePairs().values())
                .contains(ORDER_NO, OrderStatus.CREATED, OrderStatus.PAID);

        verify(orderMapper, never()).selectOne(any());

        ArgumentCaptor<OutboxEvent> outboxCaptor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventMapper).insert(outboxCaptor.capture());
        OutboxEvent event = outboxCaptor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("ORDER");
        assertThat(event.getAggregateId()).isEqualTo(ORDER_NO);
        assertThat(event.getEventType()).isEqualTo("ORDER_PAID");
        assertThat(event.getStatus()).isEqualTo("NEW");
        assertThat(event.getRetryCount()).isZero();
        JsonNode payload = objectMapper.readTree(event.getPayload());
        assertThat(payload.get("orderNo").asText()).isEqualTo(ORDER_NO);
        assertThat(payload.get("payNo").asText()).isEqualTo(PAY_NO);
        assertThat(payload.get("paidAt").asText())
                .matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");
    }

    @Test
    void markPaidShouldBeIdempotentWhenOrderAlreadyPaid() {
        when(orderMapper.update(isNull(), any())).thenReturn(0);
        Order paid = createdOrder(null);
        paid.setStatus(OrderStatus.PAID);
        paid.setPaidAt(CREATED_AT.plusMinutes(2));
        when(orderMapper.selectOne(any())).thenReturn(paid);

        assertThatCode(() -> orderService.markPaid(ORDER_NO, PAY_NO)).doesNotThrowAnyException();

        // 重复回调：不再写 ORDER_PAID，避免下游重复发货/记账
        verify(outboxEventMapper, never()).insert(any(OutboxEvent.class));
    }

    @Test
    void markPaidShouldRejectCancelledOrderWithConflict() {
        when(orderMapper.update(isNull(), any())).thenReturn(0);
        Order cancelled = createdOrder(null);
        cancelled.setStatus(OrderStatus.CANCELLED);
        cancelled.setCancelledAt(CREATED_AT.plusMinutes(1));
        when(orderMapper.selectOne(any())).thenReturn(cancelled);

        assertThatThrownBy(() -> orderService.markPaid(ORDER_NO, PAY_NO))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("订单状态已变更");
                });

        verify(outboxEventMapper, never()).insert(any(OutboxEvent.class));
    }

    @Test
    void markPaidShouldRejectMissingOrderWithNotFound() {
        when(orderMapper.update(isNull(), any())).thenReturn(0);
        when(orderMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> orderService.markPaid(ORDER_NO, PAY_NO))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("订单不存在");
                });

        verify(outboxEventMapper, never()).insert(any(OutboxEvent.class));
    }

    /* ---------------- fixtures ---------------- */

    private static Order createdOrder(Long couponId) {
        Order order = new Order();
        order.setId(ORDER_ID);
        order.setOrderNo(ORDER_NO);
        order.setUserId(USER_ID);
        order.setShopId(SHOP_ID);
        order.setTotalAmount(new BigDecimal("64.00"));
        order.setDiscountAmount(new BigDecimal("0.00"));
        order.setPayAmount(new BigDecimal("64.00"));
        order.setCouponId(couponId);
        order.setStatus(OrderStatus.CREATED);
        order.setExpireAt(CREATED_AT.plusMinutes(15));
        order.setCreatedAt(CREATED_AT);
        order.setVersion(0);
        return order;
    }

    private static OrderItem item(Long productId, int quantity, String price) {
        OrderItem item = new OrderItem();
        item.setOrderId(ORDER_ID);
        item.setProductId(productId);
        item.setProductName("商品" + productId);
        item.setPrice(new BigDecimal(price));
        item.setQuantity(quantity);
        item.setAmount(new BigDecimal(price).multiply(BigDecimal.valueOf(quantity)));
        return item;
    }
}
