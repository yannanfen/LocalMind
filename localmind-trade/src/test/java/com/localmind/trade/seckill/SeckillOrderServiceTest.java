package com.localmind.trade.seckill;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.order.dto.StockLine;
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
import com.localmind.trade.seckill.entity.SeckillActivity;
import com.localmind.trade.seckill.entity.SeckillOrder;
import com.localmind.trade.seckill.mapper.SeckillOrderMapper;
import com.localmind.trade.seckill.mq.SeckillOrderMessage;
import com.localmind.trade.seckill.service.SeckillOrderService;
import com.localmind.trade.seckill.service.SeckillService;
import com.localmind.trade.seckill.support.SeckillOrderStatus;
import com.localmind.trade.seckill.support.SeckillStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-35：秒杀排队消息落单——幂等、库存、金额、超时 ZSet 与 Outbox。
 *
 * <p>单元测试没有真实事务，{@code @Transactional} 的回滚无法验证；涉及“先写唯一键再扣库存”的
 * 用例只断言异常传播与“后续写入未发生”，回滚语义由方法上的注解保证。
 */
@ExtendWith(MockitoExtension.class)
class SeckillOrderServiceTest {

    private static final Long ACTIVITY_ID = 5000L;
    private static final Long USER_ID = 2L;
    private static final Long SHOP_ID = 100L;
    private static final Long PRODUCT_ID = 1000L;
    private static final Long ORDER_ID = 900L;
    private static final String ORDER_NO = "LM20261205213000123456";
    private static final String PRODUCT_NAME = "招牌牛肉面";

    /** 秒杀价：9.90，比商品原价 19.90 低，用于区分“取快照价”与“取原价”。 */
    private static final BigDecimal SECKILL_PRICE = new BigDecimal("9.90");

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Mock
    private SeckillService seckillService;

    @Mock
    private SeckillOrderMapper seckillOrderMapper;

    @Mock
    private ProductMapper productMapper;

    @Mock
    private StockService stockService;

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
    private SeckillOrderService seckillOrderService;

    @BeforeEach
    void setUp() {
        // 成功用例才会用到 ZSet，失败用例不写 Redis，因此放宽为 lenient
        lenient().when(stringRedisTemplate.opsForZSet()).thenReturn(zSetOperations);
    }

    /* ---------------- 成功路径 ---------------- */

    @Test
    void shouldWriteOrderSideEffectsExactlyOnce() {
        givenAvailableActivity();
        givenProduct();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        stubOrderInsertBackfillsId();

        seckillOrderService.createFromMessage(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));

        verify(stockService).deduct(List.of(new StockLine(PRODUCT_ID, 1)));
        verify(orderMapper).insert(any(Order.class));
        verify(orderItemMapper).insert(any(OrderItem.class));
        verify(outboxEventMapper).insert(any(OutboxEvent.class));
        verify(zSetOperations).add(eq(OrderService.ORDER_EXPIRE_KEY), eq(ORDER_NO), anyDouble());
        verify(seckillOrderMapper).insert(any(SeckillOrder.class));
        // 每条写入恰好一次：重复写会被唯一键或重复订单暴露
        verifyEachWriteExactlyOnce();
    }

    @Test
    void shouldPersistSeckillOrderAnchorWithCreatedStatus() {
        givenAvailableActivity();
        givenProduct();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        stubOrderInsertBackfillsId();

        seckillOrderService.createFromMessage(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));

        ArgumentCaptor<SeckillOrder> captor = ArgumentCaptor.forClass(SeckillOrder.class);
        verify(seckillOrderMapper).insert(captor.capture());
        SeckillOrder saved = captor.getValue();
        assertThat(saved.getActivityId()).isEqualTo(ACTIVITY_ID);
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getOrderNo()).isEqualTo(ORDER_NO);
        assertThat(saved.getStatus()).isEqualTo(SeckillOrderStatus.CREATED);
    }

    @Test
    void shouldUseSeckillPriceAsTotalAndPayAmount() {
        givenAvailableActivity();
        givenProduct();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        stubOrderInsertBackfillsId();

        seckillOrderService.createFromMessage(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        Order order = orderCaptor.getValue();
        assertThat(order.getOrderNo()).isEqualTo(ORDER_NO);
        assertThat(order.getUserId()).isEqualTo(USER_ID);
        assertThat(order.getShopId()).isEqualTo(SHOP_ID);
        // 秒杀价 9.90，而不是商品原价 19.90；秒杀不叠加券
        assertThat(order.getTotalAmount()).isEqualByComparingTo(SECKILL_PRICE);
        assertThat(order.getPayAmount()).isEqualByComparingTo(SECKILL_PRICE);
        assertThat(order.getDiscountAmount()).isEqualByComparingTo("0.00");
        assertThat(order.getCouponId()).isNull();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CREATED);
        assertThat(order.getVersion()).isZero();

        ArgumentCaptor<OrderItem> itemCaptor = ArgumentCaptor.forClass(OrderItem.class);
        verify(orderItemMapper).insert(itemCaptor.capture());
        OrderItem item = itemCaptor.getValue();
        assertThat(item.getOrderId()).isEqualTo(ORDER_ID);
        assertThat(item.getProductId()).isEqualTo(PRODUCT_ID);
        assertThat(item.getProductName()).isEqualTo(PRODUCT_NAME);
        assertThat(item.getPrice()).isEqualByComparingTo(SECKILL_PRICE);
        assertThat(item.getQuantity()).isEqualTo(1);
        assertThat(item.getAmount()).isEqualByComparingTo(SECKILL_PRICE);
    }

    @Test
    void shouldSetExpireAtFifteenMinutesFromNowAndScoreZSetWithEpochSecond() {
        givenAvailableActivity();
        givenProduct();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        stubOrderInsertBackfillsId();

        LocalDateTime earliest = LocalDateTime.now(ZONE).plusMinutes(15).minusSeconds(2);
        seckillOrderService.createFromMessage(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));
        LocalDateTime latest = LocalDateTime.now(ZONE).plusMinutes(15).plusSeconds(2);

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(orderCaptor.capture());
        LocalDateTime expireAt = orderCaptor.getValue().getExpireAt();
        assertThat(expireAt).isBetween(earliest, latest);

        long expireScore = expireAt.atZone(ZONE).toEpochSecond();
        verify(zSetOperations).add(OrderService.ORDER_EXPIRE_KEY, ORDER_NO, (double) expireScore);
    }

    @Test
    void shouldWriteOrderCreatedOutboxEventForSeckillOrder() throws Exception {
        givenAvailableActivity();
        givenProduct();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        stubOrderInsertBackfillsId();

        seckillOrderService.createFromMessage(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));

        ArgumentCaptor<OutboxEvent> captor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventMapper).insert(captor.capture());
        OutboxEvent event = captor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("ORDER");
        assertThat(event.getAggregateId()).isEqualTo(ORDER_NO);
        assertThat(event.getEventType()).isEqualTo("ORDER_CREATED");
        assertThat(event.getStatus()).isEqualTo("NEW");
        assertThat(event.getRetryCount()).isZero();

        JsonNode payload = new ObjectMapper().readTree(event.getPayload());
        assertThat(payload.get("orderNo").asText()).isEqualTo(ORDER_NO);
        assertThat(payload.get("userId").asLong()).isEqualTo(USER_ID);
        assertThat(payload.get("shopId").asLong()).isEqualTo(SHOP_ID);
        assertThat(payload.get("payAmount").decimalValue()).isEqualByComparingTo(SECKILL_PRICE);
    }

    /* ---------------- 幂等 ---------------- */

    @Test
    void shouldReturnWithoutAnyWriteWhenSeckillOrderAlreadyExists() {
        givenAvailableActivity();
        when(seckillOrderMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(existingSeckillOrder());

        seckillOrderService.createFromMessage(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));

        // 重复消息不落单：不扣库存、不建单、不写 Outbox、不加 ZSet、不生成订单号
        verifyNoInteractions(productMapper, stockService, orderNoGenerator,
                orderMapper, orderItemMapper, outboxEventMapper);
        verify(seckillOrderMapper, never()).insert(any(SeckillOrder.class));
        verify(zSetOperations, never()).add(anyString(), anyString(), anyDouble());
    }

    @Test
    void shouldSwallowDuplicateKeyExceptionFromConcurrentMessage() {
        givenAvailableActivity();
        when(seckillOrderMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(null, existingSeckillOrder());
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        when(seckillOrderMapper.insert(any(SeckillOrder.class)))
                .thenThrow(new DuplicateKeyException("uk_activity_user"));

        // 并发重复消息：唯一键冲突方静默返回，不抛异常、不重复扣减
        seckillOrderService.createFromMessage(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));

        verify(seckillOrderMapper, times(2)).selectOne(any(LambdaQueryWrapper.class));
        verifyNoInteractions(productMapper, stockService,
                orderMapper, orderItemMapper, outboxEventMapper);
    }

    @Test
    void shouldSwallowDuplicateKeyExceptionEvenWhenConflictingRowIsNotVisible() {
        givenAvailableActivity();
        when(seckillOrderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        when(seckillOrderMapper.insert(any(SeckillOrder.class)))
                .thenThrow(new DuplicateKeyException("uk_activity_user"));

        // REPEATABLE READ 下冲突方未提交时查不到记录，但 uk_activity_user 只有一个语义：仍静默返回
        seckillOrderService.createFromMessage(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));

        verifyNoInteractions(stockService, orderMapper, orderItemMapper,
                outboxEventMapper);
    }

    /* ---------------- 失败路径 ---------------- */

    @Test
    void shouldPropagateConflictWhenDbStockInsufficient() {
        givenAvailableActivity();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        doThrow(new BizException(ErrorCode.CONFLICT, "商品库存不足"))
                .when(stockService).deduct(anyList());

        assertThatThrownBy(() -> seckillOrderService.createFromMessage(
                new SeckillOrderMessage(ACTIVITY_ID, USER_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("商品库存不足");
                });

        // 唯一键锚点已插入，但异常会让 @Transactional 整体回滚；订单与 Outbox 绝不落库
        verify(seckillOrderMapper).insert(any(SeckillOrder.class));
        verify(orderMapper, never()).insert(any(Order.class));
        verify(orderItemMapper, never()).insert(any(OrderItem.class));
        verify(outboxEventMapper, never()).insert(any(OutboxEvent.class));
        verify(zSetOperations, never()).add(anyString(), anyString(), anyDouble());
    }

    @Test
    void shouldPropagateNotFoundWhenActivityMissing() {
        when(seckillService.require(ACTIVITY_ID))
                .thenThrow(new BizException(ErrorCode.NOT_FOUND, "活动不存在"));

        assertThatThrownBy(() -> seckillOrderService.createFromMessage(
                new SeckillOrderMessage(ACTIVITY_ID, USER_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("活动不存在");
                });

        verifyNoInteractions(seckillOrderMapper, productMapper, stockService, orderNoGenerator,
                orderMapper, orderItemMapper, outboxEventMapper);
    }

    @Test
    void shouldRejectMessageArrivingLongAfterEndAt() {
        LocalDateTime now = LocalDateTime.now(ZONE);
        // 超过 endAt 11 分钟：超出 10 分钟宽限窗口
        givenActivity(SeckillStatus.ONLINE, now.minusHours(1), now.minusMinutes(11));

        assertThatThrownBy(() -> seckillOrderService.createFromMessage(
                new SeckillOrderMessage(ACTIVITY_ID, USER_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("活动已结束");
                });

        verify(seckillOrderMapper, never()).insert(any(SeckillOrder.class));
        verifyNoInteractions(productMapper, stockService, orderNoGenerator,
                orderMapper, orderItemMapper, outboxEventMapper);
    }

    @Test
    void shouldRejectOfflineActivity() {
        LocalDateTime now = LocalDateTime.now(ZONE);
        givenActivity(SeckillStatus.OFFLINE, now.minusHours(1), now.plusHours(1));

        assertThatThrownBy(() -> seckillOrderService.createFromMessage(
                new SeckillOrderMessage(ACTIVITY_ID, USER_ID)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("活动已结束");
                });

        verify(seckillOrderMapper, never()).insert(any(SeckillOrder.class));
        verifyNoInteractions(productMapper, stockService, orderMapper, orderItemMapper,
                outboxEventMapper);
    }

    @Test
    void shouldRejectIncompleteMessage() {
        assertThatThrownBy(() -> seckillOrderService.createFromMessage(
                new SeckillOrderMessage(ACTIVITY_ID, null)))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
                    assertThat(ex.getMessage()).isEqualTo("秒杀订单消息不完整");
                });

        verifyNoInteractions(seckillService, seckillOrderMapper, productMapper, stockService,
                orderMapper, orderItemMapper, outboxEventMapper);
    }

    /* ---------------- 宽限窗口 ---------------- */

    @Test
    void shouldStillPersistWhenActivityEndedButWithinGraceWindow() {
        LocalDateTime now = LocalDateTime.now(ZONE);
        // 活动已被置为 ENDED 且 endAt 过去 5 分钟：仍在 10 分钟宽限内，必须落单
        givenActivity(SeckillStatus.ENDED, now.minusHours(2), now.minusMinutes(5));
        givenProduct();
        when(orderNoGenerator.next()).thenReturn(ORDER_NO);
        stubOrderInsertBackfillsId();

        seckillOrderService.createFromMessage(new SeckillOrderMessage(ACTIVITY_ID, USER_ID));

        verify(orderMapper).insert(any(Order.class));
        verify(zSetOperations).add(eq(OrderService.ORDER_EXPIRE_KEY), eq(ORDER_NO), anyDouble());
    }

    /* ---------------- fixtures ---------------- */

    private void givenAvailableActivity() {
        LocalDateTime now = LocalDateTime.now(ZONE);
        givenActivity(SeckillStatus.ONLINE, now.minusHours(1), now.plusHours(1));
    }

    private void givenActivity(int status, LocalDateTime startAt, LocalDateTime endAt) {
        SeckillActivity activity = new SeckillActivity();
        activity.setId(ACTIVITY_ID);
        activity.setShopId(SHOP_ID);
        activity.setProductId(PRODUCT_ID);
        activity.setSeckillPrice(SECKILL_PRICE);
        activity.setStock(10);
        activity.setStartAt(startAt);
        activity.setEndAt(endAt);
        activity.setStatus(status);
        when(seckillService.require(ACTIVITY_ID)).thenReturn(activity);
    }

    private void givenProduct() {
        Product product = new Product();
        product.setId(PRODUCT_ID);
        product.setShopId(SHOP_ID);
        product.setName(PRODUCT_NAME);
        product.setPrice(new BigDecimal("19.90"));
        product.setStock(100);
        product.setStatus(1);
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product);
    }

    private SeckillOrder existingSeckillOrder() {
        SeckillOrder seckillOrder = new SeckillOrder();
        seckillOrder.setActivityId(ACTIVITY_ID);
        seckillOrder.setUserId(USER_ID);
        seckillOrder.setOrderNo(ORDER_NO);
        seckillOrder.setStatus(SeckillOrderStatus.CREATED);
        return seckillOrder;
    }

    /** MyBatis-Plus 插入后回填自增主键，明细依赖 order.getId()。 */
    private void stubOrderInsertBackfillsId() {
        when(orderMapper.insert(any(Order.class))).thenAnswer(invocation -> {
            Order order = invocation.getArgument(0);
            order.setId(ORDER_ID);
            return 1;
        });
    }

    /** 成功路径上每条写入恰好一次，避免“重复落单”被吞。 */
    private void verifyEachWriteExactlyOnce() {
        verify(seckillOrderMapper, times(1)).insert(any(SeckillOrder.class));
        verify(orderMapper, times(1)).insert(any(Order.class));
        verify(orderItemMapper, times(1)).insert(any(OrderItem.class));
        verify(outboxEventMapper, times(1)).insert(any(OutboxEvent.class));
        verify(zSetOperations, times(1)).add(anyString(), anyString(), anyDouble());
    }
}
