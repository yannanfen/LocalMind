package com.localmind.trade.order;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.order.dto.CreateOrderRequest;
import com.localmind.trade.order.dto.CreateOrderRequest.Item;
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
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.shop.entity.Shop;
import com.localmind.trade.shop.service.ShopService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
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
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TC-ORDER 系列的缺口补充：只覆盖 {@link OrderServiceTest}、{@code OrderServiceCancelTest}、
 * {@code OrderServiceTimeoutTest} 尚未覆盖的分支，不重复已有用例。
 *
 * <p>已由既有测试覆盖、因此这里不再重复：跨店商品、下架商品、库存不足、空 items、
 * 正常下单金额/Outbox/ZSet、用券下单与 bindOrder、取消已支付订单、重复取消幂等、
 * 条件更新被并发抢先、超时关单静默、订单号唯一性（{@code OrderNoGeneratorTest}）。
 *
 * <p>本类聚焦：入参数量为 0/负数的短路、商品批量回查缺行、店铺歇业的短路、
 * 券校验失败的传播、COMPLETED 状态取消、条件更新 0 行后重查为 PAID/不存在、
 * 已取消订单的超时关单短路、空订单号的超时关单、支付回调连续重放。
 */
@ExtendWith(MockitoExtension.class)
class OrderServiceExtraTest {

    private static final Long USER_ID = 10L;
    private static final Long SHOP_ID = 100L;
    private static final Long PRODUCT_A = 1L;
    private static final Long PRODUCT_B = 2L;
    private static final Long COUPON_ID = 77L;
    private static final Long ORDER_ID = 1000L;
    private static final String ORDER_NO = "LM20261205203000123456";
    private static final String PAY_NO = "PAY-2026120500001";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 5, 20, 30);

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        // cancel/cancelInternal/markPaid 用 LambdaUpdateWrapper/LambdaQueryWrapper 渲染 SQL 段，
        // 需要 MyBatis-Plus 的列缓存；纯 Mockito 单测不启动 MyBatis，这里手动初始化。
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

    /* ---------------- create：参数与商品校验的短路分支 ---------------- */

    @ParameterizedTest(name = "quantity={0}")
    @ValueSource(ints = {0, -1})
    void createShouldRejectNonPositiveQuantityBeforeTouchingDatabase(int quantity) {
        CreateOrderRequest request = new CreateOrderRequest(
                SHOP_ID, List.of(new Item(PRODUCT_A, quantity)), null);

        assertThatThrownBy(() -> orderService.create(USER_ID, request))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).isEqualTo("购买数量必须大于 0");
                });

        // 参数非法必须在任何查库/扣库存之前短路
        verifyNoInteractions(shopService, productMapper, stockService, couponService,
                orderMapper, orderItemMapper, outboxEventMapper, stringRedisTemplate);
    }

    @Test
    void createShouldRejectMissingProductWithConflict() {
        when(shopService.requireOpen(SHOP_ID)).thenReturn(openShop());
        // 请求 A+B，批量回查只返回 B：products.size() < ids.size() 的缺行分支
        when(productMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(product(PRODUCT_B, SHOP_ID, "12.00", 1)));

        assertThatThrownBy(() -> orderService.create(USER_ID, twoItemRequest(null)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    // 缺行、下架、跨店共用同一文案，避免探测其他店铺商品
                    assertThat(ex.getMessage()).isEqualTo("商品不存在或已下架");
                });

        verifyNoInteractions(stockService, couponService, orderMapper, orderItemMapper,
                outboxEventMapper, stringRedisTemplate);
    }

    @Test
    void createShouldRejectClosedShopBeforeLoadingProducts() {
        when(shopService.requireOpen(SHOP_ID))
                .thenThrow(new BizException(ErrorCode.NOT_FOUND, "店铺不存在或已歇业"));

        assertThatThrownBy(() -> orderService.create(USER_ID, twoItemRequest(null)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("店铺不存在或已歇业");
                });

        verifyNoInteractions(productMapper, stockService, couponService, orderMapper,
                orderItemMapper, outboxEventMapper, stringRedisTemplate);
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("couponRejections")
    void createShouldAbortWhenCouponRejected(ErrorCode expectedCode, String expectedMessage) {
        when(shopService.requireOpen(SHOP_ID)).thenReturn(openShop());
        stubTwoOnShelfProducts();
        when(couponService.lockForUse(anyLong(), anyLong(), anyLong(), any(BigDecimal.class)))
                .thenThrow(new BizException(expectedCode, expectedMessage));

        assertThatThrownBy(() -> orderService.create(USER_ID, twoItemRequest(COUPON_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    // 券服务的业务语义原样向上传播，订单服务不吞异常也不改写错误码
                    assertThat(ex.getErrorCode()).isEqualTo(expectedCode);
                    assertThat(ex.getMessage()).isEqualTo(expectedMessage);
                });

        // 券校验在扣库存之后（见 OrderService 注释的顺序），此处库存已扣；生产环境由
        // @Transactional 整体回滚。能断言的是：订单/明细/Outbox/ZSet 一律没有产生。
        verify(stockService).deduct(anyList());
        verifyNoInteractions(orderMapper, orderItemMapper, outboxEventMapper,
                orderNoGenerator, zSetOperations);
        // 订单尚未落库，不能把券绑到任何订单号上
        verify(couponService, never()).bindOrder(anyLong(), anyLong());
    }

    /* ---------------- cancel：未被覆盖的状态与竞态分支 ---------------- */

    @Test
    void cancelShouldRejectCompletedOrderWithConflict() {
        Order completed = createdOrder(COUPON_ID);
        completed.setStatus(OrderStatus.COMPLETED);
        when(orderMapper.selectOne(any())).thenReturn(completed);

        assertThatThrownBy(() -> orderService.cancel(USER_ID, ORDER_NO))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("订单状态已变更");
                });

        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(productMapper, orderItemMapper, couponService,
                outboxEventMapper, zSetOperations);
    }

    @Test
    void cancelShouldRejectWhenConditionalUpdateLosesToPaidCallback() {
        when(orderMapper.selectOne(any())).thenReturn(createdOrder(COUPON_ID));
        // 预读仍是 CREATED，但条件更新时支付回调已经抢先置为 PAID
        when(orderMapper.update(isNull(), any())).thenReturn(0);
        Order paid = createdOrder(COUPON_ID);
        paid.setStatus(OrderStatus.PAID);
        paid.setPaidAt(CREATED_AT.plusMinutes(1));
        when(orderMapper.selectById(ORDER_ID)).thenReturn(paid);

        assertThatThrownBy(() -> orderService.cancel(USER_ID, ORDER_NO))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("订单状态已变更");
                });

        // 抢占失败：不得回补库存/释放券/写事件
        verify(orderMapper).selectById(ORDER_ID);
        verifyNoInteractions(productMapper, orderItemMapper, couponService,
                outboxEventMapper, zSetOperations);
    }

    @Test
    void cancelShouldRejectWhenConditionalUpdateFindsNoOrder() {
        when(orderMapper.selectOne(any())).thenReturn(createdOrder(COUPON_ID));
        when(orderMapper.update(isNull(), any())).thenReturn(0);
        // 预读后被物理删除（或主从延迟读到旧值）：重查为 null 也按状态冲突处理
        when(orderMapper.selectById(ORDER_ID)).thenReturn(null);

        assertThatThrownBy(() -> orderService.cancel(USER_ID, ORDER_NO))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("订单状态已变更");
                });

        verifyNoInteractions(productMapper, orderItemMapper, couponService,
                outboxEventMapper, zSetOperations);
    }

    /* ---------------- cancelInternal / markPaid：幂等与空值 ---------------- */

    @Test
    void cancelInternalShouldSilentlySkipAlreadyCancelledOrder() {
        Order cancelled = createdOrder(COUPON_ID);
        cancelled.setStatus(OrderStatus.CANCELLED);
        cancelled.setCancelledAt(CREATED_AT.plusMinutes(1));
        when(orderMapper.selectOne(any())).thenReturn(cancelled);

        assertThatCode(() -> orderService.cancelInternal(ORDER_NO, OrderService.CANCEL_REASON_TIMEOUT))
                .doesNotThrowAnyException();

        // 预读发现已取消：不重复条件更新，也不重复回补库存/释放券/写事件
        verify(orderMapper, never()).update(any(), any());
        verifyNoInteractions(productMapper, orderItemMapper, couponService,
                outboxEventMapper, zSetOperations);
    }

    @Test
    void cancelInternalShouldIgnoreBlankOrderNo() {
        assertThatCode(() -> {
            orderService.cancelInternal(null, OrderService.CANCEL_REASON_TIMEOUT);
            orderService.cancelInternal("   ", OrderService.CANCEL_REASON_TIMEOUT);
        }).doesNotThrowAnyException();

        // 空订单号不做任何查库与副作用（超时任务扫描不到订单时的兜底）
        verifyNoInteractions(orderMapper, productMapper, orderItemMapper, couponService,
                outboxEventMapper, zSetOperations);
    }

    @Test
    void markPaidShouldBeIdempotentOnSequentialDuplicateCallback() throws Exception {
        // 第一次条件更新成功；第二次返回 0 行，重查发现已是 PAID 视为重复回调
        when(orderMapper.update(isNull(), any())).thenReturn(1, 0);
        Order paid = createdOrder(null);
        paid.setStatus(OrderStatus.PAID);
        paid.setPaidAt(CREATED_AT.plusMinutes(2));
        when(orderMapper.selectOne(any())).thenReturn(paid);

        assertThatCode(() -> {
            orderService.markPaid(ORDER_NO, PAY_NO);
            orderService.markPaid(ORDER_NO, PAY_NO);
        }).doesNotThrowAnyException();

        verify(orderMapper, times(2)).update(isNull(), any());
        // 幂等的关键：重复回调不能重复发 ORDER_PAID
        ArgumentCaptor<OutboxEvent> outboxCaptor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventMapper, times(1)).insert(outboxCaptor.capture());
        OutboxEvent event = outboxCaptor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("ORDER");
        assertThat(event.getAggregateId()).isEqualTo(ORDER_NO);
        assertThat(event.getEventType()).isEqualTo("ORDER_PAID");
        assertThat(event.getStatus()).isEqualTo("NEW");
        assertThat(event.getRetryCount()).isEqualTo(0);
        JsonNode payload = objectMapper.readTree(event.getPayload());
        assertThat(payload.get("orderNo").asText()).isEqualTo(ORDER_NO);
        assertThat(payload.get("payNo").asText()).isEqualTo(PAY_NO);
        assertThat(payload.get("paidAt").asText()).isNotBlank();
    }

    /* ---------------- fixtures ---------------- */

    private static Stream<Arguments> couponRejections() {
        // 券层已由 CouponServiceTest 覆盖；这里只验证 OrderService 的传播与“不落单”
        return Stream.of(
                Arguments.of(ErrorCode.CONFLICT, "订单金额未达到优惠券使用门槛"),
                Arguments.of(ErrorCode.NOT_FOUND, "优惠券不存在"));
    }

    private void stubTwoOnShelfProducts() {
        when(productMapper.selectBatchIds(anyCollection())).thenReturn(List.of(
                product(PRODUCT_A, SHOP_ID, "26.00", 1),
                product(PRODUCT_B, SHOP_ID, "12.00", 1)));
    }

    private static CreateOrderRequest twoItemRequest(Long couponId) {
        return new CreateOrderRequest(SHOP_ID,
                List.of(new Item(PRODUCT_A, 2), new Item(PRODUCT_B, 1)), couponId);
    }

    private static Shop openShop() {
        Shop shop = new Shop();
        shop.setId(SHOP_ID);
        shop.setStatus(1);
        return shop;
    }

    private static Product product(Long id, Long shopId, String price, int status) {
        Product product = new Product();
        product.setId(id);
        product.setShopId(shopId);
        product.setName("商品" + id);
        product.setPrice(new BigDecimal(price));
        product.setStock(100);
        product.setStatus(status);
        return product;
    }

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
}
