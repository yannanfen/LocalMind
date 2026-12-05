package com.localmind.trade.order;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.order.dto.OrderBrief;
import com.localmind.trade.order.dto.OrderResponse;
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
import java.util.Map;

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
 * TR-22 / TR-23：订单详情、我的订单、用户取消的状态机与副作用。
 *
 * <p>覆盖 TC-ORDER-06（取消后状态/库存/券）、07（重复取消幂等且不重复回补）、
 * 09（查他人订单 404）、10（已支付订单取消 409）。
 */
@ExtendWith(MockitoExtension.class)
class OrderServiceCancelTest {

    private static final Long USER_ID = 10L;
    private static final Long OTHER_USER_ID = 11L;
    private static final Long SHOP_ID = 100L;
    private static final Long ORDER_ID = 1000L;
    private static final String ORDER_NO = "LM20261205203000123456";
    private static final Long COUPON_ID = 77L;
    private static final Long PRODUCT_A = 1L;
    private static final Long PRODUCT_B = 2L;
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 5, 20, 30);

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        // LambdaQueryWrapper/LambdaUpdateWrapper 渲染 SQL 段需要 MyBatis-Plus 的列缓存；
        // 纯 Mockito 单测不会启动 MyBatis，这里按 CouponServiceTest 的方式手动初始化。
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
        // 失败路径不会触碰 Redis；lenient 避免 strict stubbing 误报
        lenient().when(stringRedisTemplate.opsForZSet()).thenReturn(zSetOperations);
    }

    /* ---------------- detail ---------------- */

    @Test
    void detailShouldReturnOwnOrderWithItems() {
        when(orderMapper.selectOne(any())).thenReturn(createdOrder(COUPON_ID));
        when(orderItemMapper.selectList(any())).thenReturn(List.of(
                item(PRODUCT_A, 2, "26.00"),
                item(PRODUCT_B, 1, "12.00")));

        OrderResponse response = orderService.detail(USER_ID, ORDER_NO);

        assertThat(response.orderNo()).isEqualTo(ORDER_NO);
        assertThat(response.shopId()).isEqualTo(SHOP_ID);
        assertThat(response.status()).isEqualTo(OrderStatus.CREATED);
        assertThat(response.totalAmount()).isEqualByComparingTo("64.00");
        assertThat(response.payAmount()).isEqualByComparingTo("64.00");
        assertThat(response.items()).hasSize(2);
        assertThat(response.items()).extracting(OrderResponse.ItemView::productId)
                .containsExactly(PRODUCT_A, PRODUCT_B);
        assertThat(response.items().getFirst().quantity()).isEqualTo(2);
        assertThat(response.items().getFirst().amount()).isEqualByComparingTo("52.00");

        verify(orderMapper).selectOne(any());
        verify(orderItemMapper).selectList(any());
    }

    @Test
    void detailShouldReturnNotFoundForOtherUsersOrderWithoutLoadingItems() {
        Order otherOrder = createdOrder(null);
        otherOrder.setUserId(OTHER_USER_ID);
        when(orderMapper.selectOne(any())).thenReturn(otherOrder);

        assertThatThrownBy(() -> orderService.detail(USER_ID, ORDER_NO))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("订单不存在");
                });

        // 归属校验失败时不得读取明细，避免泄露他人订单的商品信息
        verifyNoInteractions(orderItemMapper);
    }

    @Test
    void detailShouldReturnNotFoundWhenOrderMissing() {
        when(orderMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> orderService.detail(USER_ID, ORDER_NO))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("订单不存在");
                });

        verifyNoInteractions(orderItemMapper);
    }

    /* ---------------- pageMine ---------------- */

    @Test
    @SuppressWarnings("unchecked")
    void pageMineShouldFilterByStatusAndClampSize() {
        when(orderMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            Page<Order> pager = invocation.getArgument(0);
            pager.setRecords(List.of(createdOrder(null), createdOrder(null)));
            pager.setTotal(2);
            return pager;
        });

        PageResult<OrderBrief> result = orderService.pageMine(USER_ID, "PAID", 2, 500);

        // size 上限 100：请求 500 实际只查 100 条
        assertThat(result.size()).isEqualTo(100);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.total()).isEqualTo(2);
        assertThat(result.records()).hasSize(2);
        assertThat(result.records().getFirst().orderNo()).isEqualTo(ORDER_NO);
        assertThat(result.records().getFirst().createdAt()).isEqualTo(CREATED_AT);

        ArgumentCaptor<Page<Order>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        ArgumentCaptor<LambdaQueryWrapper<Order>> queryCaptor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(orderMapper).selectPage(pageCaptor.capture(), queryCaptor.capture());
        assertThat(pageCaptor.getValue().getCurrent()).isEqualTo(2);
        assertThat(pageCaptor.getValue().getSize()).isEqualTo(100);

        String sql = queryCaptor.getValue().getSqlSegment().toLowerCase();
        assertThat(sql).contains("user_id", "status", "order by id desc");
        Map<String, Object> params = queryCaptor.getValue().getParamNameValuePairs();
        assertThat(params.values()).contains(USER_ID, "PAID");
    }

    /* ---------------- cancel ---------------- */

    @Test
    @SuppressWarnings("unchecked")
    void cancelShouldRestoreStockReleaseCouponRemoveZsetAndInsertOutbox() throws Exception {
        when(orderMapper.selectOne(any())).thenReturn(createdOrder(COUPON_ID));
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(orderItemMapper.selectList(any())).thenReturn(List.of(
                item(PRODUCT_A, 2, "26.00"),
                item(PRODUCT_B, 1, "12.00")));

        orderService.cancel(USER_ID, ORDER_NO);

        // 条件更新必须带上 id + status=CREATED 的守卫，并写入取消时间
        ArgumentCaptor<LambdaUpdateWrapper<Order>> updateCaptor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(orderMapper).update(isNull(), updateCaptor.capture());
        LambdaUpdateWrapper<Order> updateWrapper = updateCaptor.getValue();
        assertThat(updateWrapper.getSqlSet().toLowerCase()).contains("status", "cancelled_at");
        assertThat(updateWrapper.getSqlSegment().toLowerCase()).contains("id", "status");
        assertThat(updateWrapper.getParamNameValuePairs().values())
                .contains(OrderStatus.CREATED, OrderStatus.CANCELLED);

        // 两条明细逐条回补：数量取自 order_item 快照
        verify(productMapper).restoreStock(PRODUCT_A, 2);
        verify(productMapper).restoreStock(PRODUCT_B, 1);
        verify(productMapper, times(2)).restoreStock(anyLong(), anyInt());

        // 券按 (couponId, orderId) 精确回退
        verify(couponService).release(COUPON_ID, ORDER_ID);

        // 超时 ZSet 成员移除，避免超时任务再次关单
        verify(zSetOperations).remove(OrderService.ORDER_EXPIRE_KEY, ORDER_NO);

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
        assertThat(payload.get("reason").asText()).isEqualTo("USER_CANCEL");
        assertThat(payload.get("userId").asLong()).isEqualTo(USER_ID);
    }

    @Test
    void cancelShouldBeIdempotentWhenConcurrentUpdateLosesRace() {
        when(orderMapper.selectOne(any())).thenReturn(createdOrder(COUPON_ID));
        // 预读仍是 CREATED，但条件更新被并发的超时关单/重复请求抢先
        when(orderMapper.update(isNull(), any())).thenReturn(0);
        Order latest = createdOrder(COUPON_ID);
        latest.setStatus(OrderStatus.CANCELLED);
        latest.setCancelledAt(CREATED_AT.plusMinutes(1));
        when(orderMapper.selectById(ORDER_ID)).thenReturn(latest);

        assertThatCode(() -> orderService.cancel(USER_ID, ORDER_NO)).doesNotThrowAnyException();

        // 幂等：不重复回补库存、不重复释放券、不再写 Outbox/移除 ZSet
        verifyNoInteractions(productMapper, couponService, outboxEventMapper);
        verifyNoInteractions(zSetOperations);
    }

    @Test
    void cancelShouldSilentlyReturnWhenOrderAlreadyCancelled() {
        Order cancelled = createdOrder(COUPON_ID);
        cancelled.setStatus(OrderStatus.CANCELLED);
        cancelled.setCancelledAt(CREATED_AT.plusMinutes(1));
        when(orderMapper.selectOne(any())).thenReturn(cancelled);

        assertThatCode(() -> orderService.cancel(USER_ID, ORDER_NO)).doesNotThrowAnyException();

        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(productMapper, couponService, outboxEventMapper, zSetOperations);
    }

    @Test
    void cancelShouldRejectPaidOrderWithConflict() {
        Order paid = createdOrder(COUPON_ID);
        paid.setStatus(OrderStatus.PAID);
        paid.setPaidAt(CREATED_AT.plusMinutes(2));
        when(orderMapper.selectOne(any())).thenReturn(paid);

        assertThatThrownBy(() -> orderService.cancel(USER_ID, ORDER_NO))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("订单状态已变更");
                });

        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(productMapper, couponService, outboxEventMapper, zSetOperations);
    }

    @Test
    void cancelShouldNotReleaseCouponWhenOrderHasNoCoupon() {
        when(orderMapper.selectOne(any())).thenReturn(createdOrder(null));
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(orderItemMapper.selectList(any())).thenReturn(List.of(item(PRODUCT_A, 1, "26.00")));

        orderService.cancel(USER_ID, ORDER_NO);

        verify(productMapper).restoreStock(PRODUCT_A, 1);
        verify(couponService, never()).release(anyLong(), anyLong());
        verify(outboxEventMapper).insert(any(OutboxEvent.class));
    }

    @Test
    void cancelShouldReturnNotFoundForOtherUsersOrder() {
        Order otherOrder = createdOrder(null);
        otherOrder.setUserId(OTHER_USER_ID);
        when(orderMapper.selectOne(any())).thenReturn(otherOrder);

        assertThatThrownBy(() -> orderService.cancel(USER_ID, ORDER_NO))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("订单不存在");
                });

        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(productMapper, couponService, outboxEventMapper, zSetOperations);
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
