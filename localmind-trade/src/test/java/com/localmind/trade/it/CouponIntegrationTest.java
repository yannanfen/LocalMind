package com.localmind.trade.it;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.UserCouponResponse;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.support.CouponStatus;
import com.localmind.trade.support.CouponType;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
 * T-LM-TR-16：优惠券领取的数据库级语义（真实 MySQL，见 {@link ItSupport}）。
 *
 * <p>覆盖三件事：
 * <ul>
 *   <li>{@code uk_user_template} 唯一索引拦住同一用户的重复领取（Service 捕获
 *       {@code DuplicateKeyException} 后抛 {@code CONFLICT}）；</li>
 *   <li>{@code remaining = remaining - 1 ... AND remaining > 0} 的条件更新保证并发下不超发；</li>
 *   <li>{@code releaseUsed} 把已核销的券退回 {@code UNUSED}，且重复调用幂等。</li>
 * </ul>
 *
 * <p>注意：测试直接 {@code new CouponService(...)}，没有 Spring 事务代理，因此断言的是
 * Service 依赖的 SQL 约束/条件更新语义，而不是 {@code @Transactional} 回滚。并发失败方会
 * 留下已提交的 {@code user_coupon} 行，所以这里不断言该表的行数。
 */
class CouponIntegrationTest {

    private static final long SHOP_ID = 9001L;

    private static final long USER_ID = 1L;

    private static CouponService couponService;

    @BeforeAll
    static void setUp() throws Exception {
        Assumptions.assumeTrue(ItSupport.mysqlAvailable(), "MySQL 未就绪（默认 127.0.0.1:3307），跳过集成测试");
        ItSupport.executeSchema();
        couponService = ItSupport.couponService();
    }

    @BeforeEach
    void cleanUp() {
        ItSupport.deleteAll();
    }

    @Test
    @DisplayName("重复领取：第二次领取命中 uk_user_template，抛 CONFLICT 且不重复发券")
    void duplicateReceiveRejectedByUniqueIndex() {
        long templateId = insertTemplate(10);

        UserCouponResponse coupon = couponService.receive(USER_ID, templateId);
        assertThat(coupon.templateId()).isEqualTo(templateId);
        assertThat(coupon.status()).isEqualTo(CouponStatus.UNUSED);

        assertThatThrownBy(() -> couponService.receive(USER_ID, templateId))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(exception.getMessage()).isEqualTo("您已领取过该券");
                });

        assertThat(ItSupport.queryLong(
                "SELECT COUNT(*) FROM user_coupon WHERE user_id = ? AND template_id = ?", USER_ID, templateId))
                .isEqualTo(1L);
        assertThat(ItSupport.queryInt("SELECT remaining FROM coupon_template WHERE id = ?", templateId))
                .isEqualTo(9);
    }

    @Test
    @DisplayName("并发领券不超发：20 个用户抢 10 张券，恰好 10 次成功且 remaining 归零")
    void concurrentReceiveOnlyIssuesAvailableStock() throws Exception {
        long templateId = insertTemplate(10);
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>(threads);
        try {
            for (int index = 0; index < threads; index++) {
                long userId = 1000L + index;
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        couponService.receive(userId, templateId);
                        return Boolean.TRUE;
                    } catch (BizException expected) {
                        // 抢不到的线程只会撞上“已领完”，不应出现别的业务错误
                        assertThat(expected.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                        assertThat(expected.getMessage()).isEqualTo("优惠券已领完");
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
            assertThat(succeeded).isEqualTo(10);
        } finally {
            pool.shutdownNow();
        }

        assertThat(ItSupport.queryInt("SELECT remaining FROM coupon_template WHERE id = ?", templateId)).isZero();
    }

    @Test
    @DisplayName("领完即止：库存 1 时第二个用户被拒，remaining 不会变成负数")
    void receiveStopsWhenTemplateExhausted() {
        long templateId = insertTemplate(1);

        couponService.receive(USER_ID, templateId);

        assertThatThrownBy(() -> couponService.receive(USER_ID + 1, templateId))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(exception.getMessage()).isEqualTo("优惠券已领完");
                });

        assertThat(ItSupport.queryInt("SELECT remaining FROM coupon_template WHERE id = ?", templateId)).isZero();
    }

    @Test
    @DisplayName("release：USED 券退回 UNUSED 并清空 order_id/used_at，重复调用幂等")
    void releaseRestoresCouponAndIsIdempotent() {
        long templateId = insertTemplate(10);
        long orderId = 4321L;
        long couponId = ItSupport.insert("""
                INSERT INTO user_coupon (user_id, template_id, status, order_id, received_at, used_at, expire_at)
                VALUES (?, ?, 'USED', ?, NOW(), NOW(), ?)
                """, USER_ID, templateId, orderId, LocalDateTime.now().plusDays(1));

        couponService.release(couponId, orderId);

        assertThat(ItSupport.queryString("SELECT status FROM user_coupon WHERE id = ?", couponId))
                .isEqualTo(CouponStatus.UNUSED);
        assertThat(ItSupport.queryString("SELECT order_id FROM user_coupon WHERE id = ?", couponId)).isNull();
        assertThat(ItSupport.queryString("SELECT used_at FROM user_coupon WHERE id = ?", couponId)).isNull();

        couponService.release(couponId, orderId);

        assertThat(ItSupport.queryString("SELECT status FROM user_coupon WHERE id = ?", couponId))
                .isEqualTo(CouponStatus.UNUSED);
    }

    /** 插入一张满减券模板：满 0 元减 5 元，有效期覆盖当前时刻。 */
    private static long insertTemplate(int remaining) {
        LocalDateTime now = LocalDateTime.now();
        return ItSupport.insert("""
                INSERT INTO coupon_template
                    (shop_id, name, type, threshold_amount, discount_amount, discount_rate,
                     total, remaining, valid_from, valid_to, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                """,
                SHOP_ID, "集成测试券", CouponType.FULL_REDUCTION, new BigDecimal("0.00"),
                new BigDecimal("5.00"), null, remaining, remaining, now.minusDays(1), now.plusDays(1));
    }
}
