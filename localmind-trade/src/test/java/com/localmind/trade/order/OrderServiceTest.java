package com.localmind.trade.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.CouponUseResult;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.order.dto.CreateOrderRequest;
import com.localmind.trade.order.dto.CreateOrderRequest.Item;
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
import com.localmind.trade.product.entity.Product;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.shop.entity.Shop;
import com.localmind.trade.shop.service.ShopService;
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
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-20 / TR-21：下单金额计算与订单/明细/Outbox/ZSet 的写入顺序。
 */
@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    private static final Long USER_ID = 10L;
    private static final Long SHOP_ID = 100L;
    private static final Long OTHER_SHOP_ID = 200L;
    private static final Long PRODUCT_A = 1L;
    private static final Long PRODUCT_B = 2L;
    private static final Long COUPON_ID = 77L;
    private static final Long ORDER_ID = 1000L;
    private static final String ORDER_NO = "LM20261205202700123456";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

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
        // 失败用例不会走到 Redis，用 lenient 避免 strict stubbing 误报
        lenient().when(stringRedisTemplate.opsForZSet()).thenReturn(zSetOperations);
    }

    @Test
    void createWithoutCouponShouldPersistOrderItemsOutboxAndZSet() throws Exception {
        when(shopService.requireOpen(SHOP_ID)).thenReturn(openShop());
        stubTwoOnShelfProducts();
        stubSuccessfulPersist();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);

        OrderResponse response = orderService.create(USER_ID, twoItemRequest(null));

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        Order saved = orderCaptor.getValue();
        assertThat(saved.getOrderNo()).hasSize(22).startsWith("LM");
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getShopId()).isEqualTo(SHOP_ID);
        assertThat(saved.getTotalAmount()).isEqualByComparingTo("64.00");
        assertThat(saved.getDiscountAmount()).isEqualByComparingTo("0.00");
        assertThat(saved.getPayAmount()).isEqualByComparingTo("64.00");
        assertThat(saved.getCouponId()).isNull();
        assertThat(saved.getStatus()).isEqualTo(OrderStatus.CREATED);
        assertThat(saved.getVersion()).isZero();
        assertThat(saved.getExpireAt()).isAfter(LocalDateTime.now(ZONE).plusMinutes(14));
        assertThat(saved.getExpireAt()).isBefore(LocalDateTime.now(ZONE).plusMinutes(16));

        ArgumentCaptor<OrderItem> itemCaptor = ArgumentCaptor.forClass(OrderItem.class);
        verify(orderItemMapper, times(2)).insert(itemCaptor.capture());
        assertThat(itemCaptor.getAllValues()).extracting(OrderItem::getProductId)
                .containsExactlyInAnyOrder(PRODUCT_A, PRODUCT_B);
        assertThat(itemCaptor.getAllValues()).extracting(OrderItem::getAmount)
                .containsExactlyInAnyOrder(new BigDecimal("52.00"), new BigDecimal("12.00"));

        ArgumentCaptor<OutboxEvent> outboxCaptor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventMapper).insert(outboxCaptor.capture());
        OutboxEvent event = outboxCaptor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("ORDER");
        assertThat(event.getAggregateId()).isEqualTo(ORDER_NO);
        assertThat(event.getEventType()).isEqualTo("ORDER_CREATED");
        assertThat(event.getStatus()).isEqualTo("NEW");
        assertThat(event.getRetryCount()).isZero();
        assertThat(event.getNextRetryAt()).isNull();
        JsonNode payload = new ObjectMapper().readTree(event.getPayload());
        assertThat(payload.get("orderNo").asText()).isEqualTo(ORDER_NO);
        assertThat(payload.get("userId").asLong()).isEqualTo(USER_ID);
        assertThat(payload.get("payAmount").decimalValue()).isEqualByComparingTo("64.00");
        assertThat(payload.get("expireAt").asText()).isNotBlank();

        long expireScore = saved.getExpireAt().atZone(ZONE).toEpochSecond();
        verify(zSetOperations).add(
                eq(OrderService.ORDER_EXPIRE_KEY), eq(ORDER_NO), eq((double) expireScore));

        assertThat(response.orderNo()).isEqualTo(ORDER_NO);
        assertThat(response.shopId()).isEqualTo(SHOP_ID);
        assertThat(response.status()).isEqualTo(OrderStatus.CREATED);
        assertThat(response.totalAmount()).isEqualByComparingTo("64.00");
        assertThat(response.discountAmount()).isEqualByComparingTo("0.00");
        assertThat(response.payAmount()).isEqualByComparingTo("64.00");
        assertThat(response.items()).hasSize(2);
        verifyNoInteractions(couponService);
    }

    @Test
    void createWithCouponShouldApplyDiscountAndBindCouponToOrder() {
        when(shopService.requireOpen(SHOP_ID)).thenReturn(openShop());
        stubTwoOnShelfProducts();
        stubSuccessfulPersist();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        when(couponService.lockForUse(eq(USER_ID), eq(COUPON_ID), eq(SHOP_ID), any(BigDecimal.class)))
                .thenReturn(new CouponUseResult(COUPON_ID, new BigDecimal("10.00")));

        OrderResponse response = orderService.create(USER_ID, twoItemRequest(COUPON_ID));

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        Order saved = orderCaptor.getValue();
        assertThat(saved.getTotalAmount()).isEqualByComparingTo("64.00");
        assertThat(saved.getDiscountAmount()).isEqualByComparingTo("10.00");
        assertThat(saved.getPayAmount()).isEqualByComparingTo("54.00");
        assertThat(saved.getCouponId()).isEqualTo(COUPON_ID);

        verify(couponService).lockForUse(
                eq(USER_ID), eq(COUPON_ID), eq(SHOP_ID), eq(new BigDecimal("64.00")));
        // 订单插入拿到自增 ID 后回填券的 order_id，取消订单才能按订单精确回退
        verify(couponService).bindOrder(COUPON_ID, ORDER_ID);
        assertThat(response.payAmount()).isEqualByComparingTo("54.00");
    }

    @Test
    void createShouldRejectCrossShopProductWithConflict() {
        when(shopService.requireOpen(SHOP_ID)).thenReturn(openShop());
        when(productMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(product(PRODUCT_A, OTHER_SHOP_ID, "26.00", 1)));

        assertThatThrownBy(() -> orderService.create(USER_ID, singleItemRequest(PRODUCT_A, 1)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("商品不存在或已下架");
                });

        verify(orderMapper, never()).insert(any(Order.class));
        verifyNoInteractions(stockService, couponService, orderItemMapper,
                outboxEventMapper, stringRedisTemplate);
    }

    @Test
    void createShouldRejectOffShelfProductWithConflict() {
        when(shopService.requireOpen(SHOP_ID)).thenReturn(openShop());
        when(productMapper.selectBatchIds(anyCollection()))
                .thenReturn(List.of(product(PRODUCT_A, SHOP_ID, "26.00", 0)));

        assertThatThrownBy(() -> orderService.create(USER_ID, singleItemRequest(PRODUCT_A, 1)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("商品不存在或已下架");
                });

        verify(orderMapper, never()).insert(any(Order.class));
        verifyNoInteractions(stockService, couponService, orderItemMapper,
                outboxEventMapper, stringRedisTemplate);
    }

    @Test
    void createShouldRejectEmptyItemsBeforeTouchingDatabase() {
        CreateOrderRequest request = new CreateOrderRequest(SHOP_ID, List.of(), null);

        assertThatThrownBy(() -> orderService.create(USER_ID, request))
                .isInstanceOfSatisfying(BizException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(shopService, productMapper, stockService, couponService,
                orderMapper, orderItemMapper, outboxEventMapper, stringRedisTemplate);
    }

    @Test
    void createShouldPropagateStockConflictWithoutPersistingAnything() {
        when(shopService.requireOpen(SHOP_ID)).thenReturn(openShop());
        stubTwoOnShelfProducts();
        doThrow(new BizException(ErrorCode.CONFLICT, "商品库存不足"))
                .when(stockService).deduct(anyList());

        assertThatThrownBy(() -> orderService.create(USER_ID, twoItemRequest(null)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("商品库存不足");
                });

        verifyNoInteractions(orderMapper, orderItemMapper, outboxEventMapper, stringRedisTemplate);
        verify(couponService, never())
                .lockForUse(anyLong(), anyLong(), anyLong(), any(BigDecimal.class));
    }

    @Test
    void amountsShouldSatisfyTotalMinusDiscountEqualsPay() {
        when(shopService.requireOpen(SHOP_ID)).thenReturn(openShop());
        stubTwoOnShelfProducts();
        stubSuccessfulPersist();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        when(couponService.lockForUse(eq(USER_ID), eq(COUPON_ID), eq(SHOP_ID), any(BigDecimal.class)))
                .thenReturn(new CouponUseResult(COUPON_ID, new BigDecimal("10.00")));

        orderService.create(USER_ID, twoItemRequest(COUPON_ID));

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        Order saved = orderCaptor.getValue();
        assertThat(saved.getTotalAmount().subtract(saved.getDiscountAmount()))
                .isEqualByComparingTo(saved.getPayAmount());
        assertThat(saved.getPayAmount()).isGreaterThanOrEqualTo(new BigDecimal("0.01"));
    }

    @Test
    void payShouldClampToMinimumWhenDiscountCoversWholeTotal() {
        when(shopService.requireOpen(SHOP_ID)).thenReturn(openShop());
        stubTwoOnShelfProducts();
        stubSuccessfulPersist();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        // CouponService 正常会把抵扣收敛到 total-0.01；这里模拟越界结果，验证 OrderService 的兜底
        when(couponService.lockForUse(eq(USER_ID), eq(COUPON_ID), eq(SHOP_ID), any(BigDecimal.class)))
                .thenReturn(new CouponUseResult(COUPON_ID, new BigDecimal("64.00")));

        orderService.create(USER_ID, twoItemRequest(COUPON_ID));

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        Order saved = orderCaptor.getValue();
        assertThat(saved.getPayAmount()).isEqualByComparingTo("0.01");
        assertThat(saved.getDiscountAmount()).isEqualByComparingTo("64.00");
    }

    private void stubTwoOnShelfProducts() {
        when(productMapper.selectBatchIds(anyCollection())).thenReturn(List.of(
                product(PRODUCT_A, SHOP_ID, "26.00", 1),
                product(PRODUCT_B, SHOP_ID, "12.00", 1)));
    }

    private void stubSuccessfulPersist() {
        when(orderMapper.insert(any(Order.class))).thenAnswer(invocation -> {
            Order persisted = invocation.getArgument(0);
            persisted.setId(ORDER_ID);
            return 1;
        });
        when(orderItemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(outboxEventMapper.insert(any(OutboxEvent.class))).thenReturn(1);
    }

    private static CreateOrderRequest twoItemRequest(Long couponId) {
        return new CreateOrderRequest(SHOP_ID,
                List.of(new Item(PRODUCT_A, 2), new Item(PRODUCT_B, 1)), couponId);
    }

    private static CreateOrderRequest singleItemRequest(Long productId, int quantity) {
        return new CreateOrderRequest(SHOP_ID, List.of(new Item(productId, quantity)), null);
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
}
