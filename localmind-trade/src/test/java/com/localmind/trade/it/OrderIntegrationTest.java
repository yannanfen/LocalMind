package com.localmind.trade.it;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.order.dto.CreateOrderRequest;
import com.localmind.trade.order.dto.OrderResponse;
import com.localmind.trade.order.service.OrderService;
import com.localmind.trade.order.support.OrderStatus;
import com.localmind.trade.support.CouponStatus;
import com.localmind.trade.support.CouponType;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T-LM-TR-27：下单与取消链路的数据库/Redis 副作用（真实 MySQL + 真实 Redis，见 {@link ItSupport}）。
 *
 * <p>覆盖：
 * <ul>
 *   <li>下单：条件扣库存、优惠券核销并绑定订单、写 outbox、把订单号放进
 *       {@code order:expire} ZSet；</li>
 *   <li>取消：库存回补、券退回 UNUSED、ZSet 移除、写 ORDER_CANCELLED，重复取消幂等；</li>
 *   <li>并发下单不超卖：10 线程抢 5 件库存只成功 5 单；</li>
 *   <li>状态机：已支付订单不能再取消；别人的订单查不到（NOT_FOUND）。</li>
 * </ul>
 *
 * <p>注意：测试直接 {@code new OrderService(...)}，没有 Spring 事务代理，因此断言的是
 * 单条条件更新/副作用的最终状态，而不是“失败后整体回滚”。这也让并发用例能观察真实竞争。
 */
class OrderIntegrationTest {

    private static final long USER_ID = 5001L;

    private static OrderService orderService;

    private static StringRedisTemplate redis;

    @BeforeAll
    static void setUp() throws Exception {
        Assumptions.assumeTrue(ItSupport.mysqlAvailable(), "MySQL 未就绪（默认 127.0.0.1:3307），跳过集成测试");
        Assumptions.assumeTrue(ItSupport.redisAvailable(), "Redis 未就绪（默认 127.0.0.1:6379），跳过集成测试");
        ItSupport.executeSchema();
        orderService = ItSupport.orderService();
        redis = ItSupport.redis();
    }

    @BeforeEach
    void cleanUp() {
        ItSupport.deleteAll();
        redis.delete(OrderService.ORDER_EXPIRE_KEY);
    }

    @Test
    @DisplayName("下单→取消：库存回补、券释放、ZSet 移除、outbox 成对写入")
    void createThenCancelRestoresStockCouponAndExpireZSet() {
        long shopId = insertShop();
        long productId = insertProduct(shopId, "26.00", 5);
        long templateId = insertCouponTemplate(shopId);
        long couponId = insertUserCoupon(USER_ID, templateId);

        OrderResponse order = orderService.create(USER_ID, new CreateOrderRequest(shopId,
                List.of(new CreateOrderRequest.Item(productId, 2)), couponId));

        assertThat(order.status()).isEqualTo(OrderStatus.CREATED);
        assertThat(order.totalAmount()).isEqualByComparingTo("52.00");
        assertThat(order.discountAmount()).isEqualByComparingTo("5.00");
        assertThat(order.payAmount()).isEqualByComparingTo("47.00");
        assertThat(ItSupport.queryInt("SELECT stock FROM product WHERE id = ?", productId)).isEqualTo(3);
        assertThat(ItSupport.queryString("SELECT status FROM user_coupon WHERE id = ?", couponId))
                .isEqualTo(CouponStatus.USED);
        assertThat(ItSupport.queryLong("SELECT order_id FROM user_coupon WHERE id = ?", couponId))
                .isEqualTo(ItSupport.queryLong("SELECT id FROM orders WHERE order_no = ?", order.orderNo()));
        assertThat(ItSupport.queryLong(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'ORDER_CREATED'")).isEqualTo(1L);
        assertThat(redis.opsForZSet().score(OrderService.ORDER_EXPIRE_KEY, order.orderNo())).isNotNull();

        orderService.cancel(USER_ID, order.orderNo());

        assertThat(ItSupport.queryString("SELECT status FROM orders WHERE order_no = ?", order.orderNo()))
                .isEqualTo(OrderStatus.CANCELLED);
        assertThat(ItSupport.queryInt("SELECT stock FROM product WHERE id = ?", productId)).isEqualTo(5);
        assertThat(ItSupport.queryString("SELECT status FROM user_coupon WHERE id = ?", couponId))
                .isEqualTo(CouponStatus.UNUSED);
        assertThat(ItSupport.queryString("SELECT order_id FROM user_coupon WHERE id = ?", couponId)).isNull();
        assertThat(redis.opsForZSet().score(OrderService.ORDER_EXPIRE_KEY, order.orderNo())).isNull();
        assertThat(ItSupport.queryLong(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'ORDER_CANCELLED'")).isEqualTo(1L);

        // 已取消订单再次取消是幂等的：不再重复回补库存、不再写第二条取消事件
        orderService.cancel(USER_ID, order.orderNo());
        assertThat(ItSupport.queryInt("SELECT stock FROM product WHERE id = ?", productId)).isEqualTo(5);
        assertThat(ItSupport.queryLong(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'ORDER_CANCELLED'")).isEqualTo(1L);
    }

    @Test
    @DisplayName("并发下单不超卖：10 线程抢 5 件库存，成功 5 单且库存归零")
    void concurrentCreateCannotOversell() throws Exception {
        long shopId = insertShop();
        long productId = insertProduct(shopId, "10.00", 5);
        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>(threads);
        try {
            for (int index = 0; index < threads; index++) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        orderService.create(USER_ID, new CreateOrderRequest(shopId,
                                List.of(new CreateOrderRequest.Item(productId, 1)), null));
                        return Boolean.TRUE;
                    } catch (BizException expected) {
                        assertThat(expected.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                        assertThat(expected.getMessage()).isEqualTo("商品库存不足");
                        return Boolean.FALSE;
                    }
                }));
            }
            start.countDown();

            int succeeded = 0;
            for (Future<Boolean> result : results) {
                if (Boolean.TRUE.equals(result.get(60, TimeUnit.SECONDS))) {
                    succeeded++;
                }
            }
            assertThat(succeeded).isEqualTo(5);
        } finally {
            pool.shutdownNow();
        }

        assertThat(ItSupport.queryInt("SELECT stock FROM product WHERE id = ?", productId)).isZero();
        assertThat(ItSupport.queryLong("SELECT COUNT(*) FROM orders")).isEqualTo(5L);
    }

    @Test
    @DisplayName("已支付订单不能再取消：抛 CONFLICT，库存保持已扣减状态")
    void cancelPaidOrderIsRejected() {
        long shopId = insertShop();
        long productId = insertProduct(shopId, "10.00", 5);
        OrderResponse order = orderService.create(USER_ID, new CreateOrderRequest(shopId,
                List.of(new CreateOrderRequest.Item(productId, 1)), null));

        orderService.markPaid(order.orderNo(), "PAY-IT-1");

        assertThat(ItSupport.queryString("SELECT status FROM orders WHERE order_no = ?", order.orderNo()))
                .isEqualTo(OrderStatus.PAID);
        assertThat(ItSupport.queryString("SELECT paid_at FROM orders WHERE order_no = ?", order.orderNo()))
                .isNotNull();

        assertThatThrownBy(() -> orderService.cancel(USER_ID, order.orderNo()))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(exception.getMessage()).isEqualTo("订单状态已变更");
                });

        assertThat(ItSupport.queryInt("SELECT stock FROM product WHERE id = ?", productId)).isEqualTo(4);
    }

    @Test
    @DisplayName("别人的订单不可见：非下单人取消按 NOT_FOUND 处理，订单状态不变")
    void cancelByAnotherUserIsNotFound() {
        long shopId = insertShop();
        long productId = insertProduct(shopId, "10.00", 3);
        OrderResponse order = orderService.create(USER_ID, new CreateOrderRequest(shopId,
                List.of(new CreateOrderRequest.Item(productId, 2)), null));

        assertThatThrownBy(() -> orderService.cancel(USER_ID + 1, order.orderNo()))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
                    assertThat(exception.getMessage()).isEqualTo("订单不存在");
                });

        assertThat(ItSupport.queryString("SELECT status FROM orders WHERE order_no = ?", order.orderNo()))
                .isEqualTo(OrderStatus.CREATED);
        assertThat(ItSupport.queryInt("SELECT stock FROM product WHERE id = ?", productId)).isEqualTo(1);
    }

    private static long insertShop() {
        return ItSupport.insert("""
                INSERT INTO shop (merchant_id, name, category, address, lat, lng, status)
                VALUES (?, ?, ?, ?, ?, ?, 1)
                """, 1L, "集成测试店铺", "FOOD", "测试路 1 号", new BigDecimal("31.230000"),
                new BigDecimal("121.470000"));
    }

    private static long insertProduct(long shopId, String price, int stock) {
        return ItSupport.insert("""
                INSERT INTO product (shop_id, name, description, price, stock, status, version)
                VALUES (?, ?, ?, ?, ?, 1, 0)
                """, shopId, "集成测试商品", "集成测试用商品", new BigDecimal(price), stock);
    }

    /** 满 20 减 5 的满减券模板，有效期覆盖当前时刻。 */
    private static long insertCouponTemplate(long shopId) {
        LocalDateTime now = LocalDateTime.now();
        return ItSupport.insert("""
                INSERT INTO coupon_template
                    (shop_id, name, type, threshold_amount, discount_amount, discount_rate,
                     total, remaining, valid_from, valid_to, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                """, shopId, "满 20 减 5", CouponType.FULL_REDUCTION, new BigDecimal("20.00"),
                new BigDecimal("5.00"), null, 10, 10, now.minusDays(1), now.plusDays(1));
    }

    private static long insertUserCoupon(long userId, long templateId) {
        return ItSupport.insert("""
                INSERT INTO user_coupon (user_id, template_id, status, received_at, expire_at)
                VALUES (?, ?, 'UNUSED', NOW(), ?)
                """, userId, templateId, LocalDateTime.now().plusDays(1));
    }
}
