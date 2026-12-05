package com.localmind.trade.coupon;

import com.localmind.trade.coupon.job.CouponExpireJob;
import com.localmind.trade.coupon.service.CouponService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 过期任务的循环控制：分批直到空、单次轮数上限、无待过期券时不空转。
 */
@ExtendWith(MockitoExtension.class)
class CouponExpireJobTest {

    @Mock
    private CouponService couponService;

    @Test
    void shouldDrainBatchesUntilExpireBatchReturnsZero() {
        when(couponService.expireBatch(200)).thenReturn(200, 150, 0);

        new CouponExpireJob(couponService).expireCoupons();

        verify(couponService, times(3)).expireBatch(200);
    }

    @Test
    void shouldStopAfterFiftyRoundsWhenBacklogRemains() {
        // 每轮都满 200 条，模拟存量超过单次上限
        when(couponService.expireBatch(200)).thenReturn(200);

        new CouponExpireJob(couponService).expireCoupons();

        verify(couponService, times(50)).expireBatch(200);
    }

    @Test
    void shouldQueryOnlyOnceWhenNothingToExpire() {
        when(couponService.expireBatch(200)).thenReturn(0);

        new CouponExpireJob(couponService).expireCoupons();

        verify(couponService).expireBatch(200);
    }
}
