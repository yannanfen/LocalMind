package com.localmind.trade.coupon;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.CouponUseResult;
import com.localmind.trade.coupon.dto.UserCouponResponse;
import com.localmind.trade.coupon.entity.CouponTemplate;
import com.localmind.trade.coupon.entity.UserCoupon;
import com.localmind.trade.coupon.mapper.CouponTemplateMapper;
import com.localmind.trade.coupon.mapper.UserCouponMapper;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.support.CouponStatus;
import com.localmind.trade.support.CouponType;
import com.localmind.trade.support.TradeStatus;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CouponServiceTest {

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, UserCoupon.class);
        TableInfoHelper.initTableInfo(assistant, CouponTemplate.class);
    }

    private static final Long USER_ID = 10L;
    private static final Long OTHER_USER_ID = 11L;
    private static final Long TEMPLATE_ID = 5L;
    private static final Long COUPON_ID = 200L;
    private static final Long SHOP_ID = 100L;
    private static final Long OTHER_SHOP_ID = 200L;
    private static final Long ORDER_ID = 900L;
    private static final Long OTHER_ORDER_ID = 901L;

    @Mock
    private UserCouponMapper userCouponMapper;

    @Mock
    private CouponTemplateMapper couponTemplateMapper;

    @InjectMocks
    private CouponService couponService;

    /* ---------------- receive ---------------- */

    @Test
    void receiveShouldPersistUnusedCouponAndDecrementRemaining() {
        CouponTemplate template = fullReductionTemplate();
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(template);
        when(userCouponMapper.insert(any(UserCoupon.class))).thenAnswer(invocation -> {
            UserCoupon saved = invocation.getArgument(0);
            saved.setId(COUPON_ID);
            return 1;
        });
        when(couponTemplateMapper.update(isNull(), any())).thenReturn(1);

        UserCouponResponse response = couponService.receive(USER_ID, TEMPLATE_ID);

        assertThat(response.id()).isEqualTo(COUPON_ID);
        assertThat(response.templateId()).isEqualTo(TEMPLATE_ID);
        assertThat(response.name()).isEqualTo("满50减10");
        assertThat(response.type()).isEqualTo(CouponType.FULL_REDUCTION);
        assertThat(response.thresholdAmount()).isEqualByComparingTo("50.00");
        assertThat(response.discountAmount()).isEqualByComparingTo("10.00");
        assertThat(response.status()).isEqualTo(CouponStatus.UNUSED);
        assertThat(response.expireAt()).isEqualTo(template.getValidTo());
        assertThat(response.receivedAt()).isNotNull();

        ArgumentCaptor<UserCoupon> captor = ArgumentCaptor.forClass(UserCoupon.class);
        verify(userCouponMapper).insert(captor.capture());
        UserCoupon inserted = captor.getValue();
        assertThat(inserted.getUserId()).isEqualTo(USER_ID);
        assertThat(inserted.getTemplateId()).isEqualTo(TEMPLATE_ID);
        assertThat(inserted.getStatus()).isEqualTo(CouponStatus.UNUSED);
        assertThat(inserted.getReceivedAt()).isNotNull();
        assertThat(inserted.getExpireAt()).isEqualTo(template.getValidTo());
        assertThat(inserted.getOrderId()).isNull();

        verify(couponTemplateMapper).update(isNull(), any());
    }

    @Test
    void receiveShouldRejectDuplicateReceive() {
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(fullReductionTemplate());
        when(userCouponMapper.insert(any(UserCoupon.class)))
                .thenThrow(new DuplicateKeyException("uk_user_template"));

        assertThatThrownBy(() -> couponService.receive(USER_ID, TEMPLATE_ID))
                .isInstanceOf(BizException.class)
                .hasMessage("您已领取过该券")
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.CONFLICT));

        verify(couponTemplateMapper, never()).update(isNull(), any());
    }

    @Test
    void receiveShouldRejectWhenTemplateSoldOut() {
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(fullReductionTemplate());
        when(userCouponMapper.insert(any(UserCoupon.class))).thenAnswer(invocation -> {
            UserCoupon saved = invocation.getArgument(0);
            saved.setId(COUPON_ID);
            return 1;
        });
        when(couponTemplateMapper.update(isNull(), any())).thenReturn(0);

        assertThatThrownBy(() -> couponService.receive(USER_ID, TEMPLATE_ID))
                .isInstanceOf(BizException.class)
                .hasMessage("优惠券已领完")
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.CONFLICT));

        // 已插入的用户券由事务回滚，这里断言确实走到 insert + 条件扣减
        verify(userCouponMapper).insert(any(UserCoupon.class));
        verify(couponTemplateMapper).update(isNull(), any());
    }

    @Test
    void receiveShouldRejectExpiredTemplate() {
        CouponTemplate template = fullReductionTemplate();
        template.setValidFrom(LocalDateTime.now().minusDays(30));
        template.setValidTo(LocalDateTime.now().minusDays(1));
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(template);

        assertThatThrownBy(() -> couponService.receive(USER_ID, TEMPLATE_ID))
                .isInstanceOf(BizException.class)
                .hasMessage("优惠券不存在或已失效")
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.NOT_FOUND));

        verifyNoInteractions(userCouponMapper);
    }

    @Test
    void receiveShouldRejectNotYetValidTemplate() {
        CouponTemplate template = fullReductionTemplate();
        template.setValidFrom(LocalDateTime.now().plusDays(1));
        template.setValidTo(LocalDateTime.now().plusDays(10));
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(template);

        assertThatThrownBy(() -> couponService.receive(USER_ID, TEMPLATE_ID))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.NOT_FOUND));

        verifyNoInteractions(userCouponMapper);
    }

    @Test
    void receiveShouldRejectDisabledTemplate() {
        CouponTemplate template = fullReductionTemplate();
        template.setStatus(TradeStatus.COUPON_TEMPLATE_DISABLED);
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(template);

        assertThatThrownBy(() -> couponService.receive(USER_ID, TEMPLATE_ID))
                .isInstanceOf(BizException.class)
                .hasMessage("优惠券不存在或已失效")
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.NOT_FOUND));

        verifyNoInteractions(userCouponMapper);
    }

    @Test
    void receiveShouldRejectMissingTemplate() {
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(null);

        assertThatThrownBy(() -> couponService.receive(USER_ID, TEMPLATE_ID))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.NOT_FOUND));

        verifyNoInteractions(userCouponMapper);
    }

    /* ---------------- mine ---------------- */

    @Test
    void mineShouldPageOwnCouponsAndBatchLoadTemplates() {
        UserCoupon first = unusedCoupon();
        UserCoupon second = unusedCoupon();
        second.setId(201L);
        second.setStatus(CouponStatus.USED);
        second.setUsedAt(LocalDateTime.now().minusHours(1));
        second.setOrderId(900L);
        when(userCouponMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            Page<UserCoupon> pager = invocation.getArgument(0);
            pager.setRecords(List.of(first, second));
            pager.setTotal(2);
            return pager;
        });
        when(couponTemplateMapper.selectList(any())).thenReturn(List.of(fullReductionTemplate()));

        PageResult<UserCouponResponse> result = couponService.mine(USER_ID, null, 1, 500);

        assertThat(result.total()).isEqualTo(2);
        assertThat(result.page()).isEqualTo(1);
        // size 上限 100
        assertThat(result.size()).isEqualTo(100);
        assertThat(result.records()).hasSize(2);
        assertThat(result.records().getFirst().name()).isEqualTo("满50减10");
        assertThat(result.records().getFirst().status()).isEqualTo(CouponStatus.UNUSED);
        assertThat(result.records().get(1).status()).isEqualTo(CouponStatus.USED);
        assertThat(result.records().get(1).orderId()).isEqualTo(900L);

        // 两条券共用同一模板，只应批量查一次模板（无 N+1）
        verify(couponTemplateMapper).selectList(any());
    }

    @Test
    void mineShouldReturnEmptyPageWithoutQueryingTemplates() {
        when(userCouponMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            Page<UserCoupon> pager = invocation.getArgument(0);
            pager.setRecords(List.of());
            pager.setTotal(0);
            return pager;
        });

        PageResult<UserCouponResponse> result = couponService.mine(USER_ID, CouponStatus.UNUSED, 1, 10);

        assertThat(result.records()).isEmpty();
        assertThat(result.total()).isZero();
        verifyNoInteractions(couponTemplateMapper);
    }

    /* ---------------- lockForUse ---------------- */

    @Test
    void lockForUseShouldApplyFullReduction() {
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(unusedCoupon());
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(fullReductionTemplate());
        when(userCouponMapper.update(isNull(), any())).thenReturn(1);

        CouponUseResult result = couponService.lockForUse(
                USER_ID, COUPON_ID, SHOP_ID, new BigDecimal("60.00"));

        assertThat(result.couponId()).isEqualTo(COUPON_ID);
        assertThat(result.discountAmount()).isEqualByComparingTo("10.00");
        verify(userCouponMapper).update(isNull(), any());
    }

    @Test
    void lockForUseShouldCapFullReductionDiscountAtAmount() {
        CouponTemplate template = fullReductionTemplate();
        template.setThresholdAmount(BigDecimal.ZERO);
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(unusedCoupon());
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(template);
        when(userCouponMapper.update(isNull(), any())).thenReturn(1);

        CouponUseResult result = couponService.lockForUse(
                USER_ID, COUPON_ID, SHOP_ID, new BigDecimal("8.00"));

        // 券面额 10 元，但最多只能抵扣到实付 0.01
        assertThat(result.discountAmount()).isEqualByComparingTo("7.99");
    }

    @Test
    void lockForUseShouldComputeDiscountRateWithTwoScaleHalfUp() {
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(unusedCoupon());
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(discountTemplate("0.85"));
        when(userCouponMapper.update(isNull(), any())).thenReturn(1);

        CouponUseResult result = couponService.lockForUse(
                USER_ID, COUPON_ID, SHOP_ID, new BigDecimal("100.00"));

        // 100 * 0.85 = 85.00，抵扣 15.00
        assertThat(result.discountAmount()).isEqualByComparingTo("15.00");
    }

    @Test
    void lockForUseShouldRoundDiscountRateHalfUp() {
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(unusedCoupon());
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(discountTemplate("0.90"));
        when(userCouponMapper.update(isNull(), any())).thenReturn(1);

        CouponUseResult result = couponService.lockForUse(
                USER_ID, COUPON_ID, SHOP_ID, new BigDecimal("33.33"));

        // 33.33 * 0.90 = 29.997 -> 实付 30.00，抵扣 3.33
        assertThat(result.discountAmount()).isEqualByComparingTo("3.33");
    }

    @Test
    void lockForUseShouldRejectCouponOfAnotherUser() {
        UserCoupon coupon = unusedCoupon();
        coupon.setUserId(OTHER_USER_ID);
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(coupon);

        assertThatThrownBy(() -> couponService.lockForUse(
                USER_ID, COUPON_ID, SHOP_ID, new BigDecimal("60.00")))
                .isInstanceOf(BizException.class)
                .hasMessage("优惠券不存在")
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.NOT_FOUND));

        verifyNoInteractions(couponTemplateMapper);
        verify(userCouponMapper, never()).update(isNull(), any());
    }

    @Test
    void lockForUseShouldRejectMissingCoupon() {
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(null);

        assertThatThrownBy(() -> couponService.lockForUse(
                USER_ID, COUPON_ID, SHOP_ID, new BigDecimal("60.00")))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.NOT_FOUND));

        verify(userCouponMapper, never()).update(isNull(), any());
    }

    @Test
    void lockForUseShouldRejectUsedCoupon() {
        UserCoupon coupon = unusedCoupon();
        coupon.setStatus(CouponStatus.USED);
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(coupon);

        assertThatThrownBy(() -> couponService.lockForUse(
                USER_ID, COUPON_ID, SHOP_ID, new BigDecimal("60.00")))
                .isInstanceOf(BizException.class)
                .hasMessage("优惠券不可用")
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.CONFLICT));

        verify(userCouponMapper, never()).update(isNull(), any());
    }

    @Test
    void lockForUseShouldRejectExpiredCoupon() {
        UserCoupon coupon = unusedCoupon();
        coupon.setExpireAt(LocalDateTime.now().minusMinutes(1));
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(coupon);

        assertThatThrownBy(() -> couponService.lockForUse(
                USER_ID, COUPON_ID, SHOP_ID, new BigDecimal("60.00")))
                .isInstanceOf(BizException.class)
                .hasMessage("优惠券已过期")
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.CONFLICT));

        verifyNoInteractions(couponTemplateMapper);
        verify(userCouponMapper, never()).update(isNull(), any());
    }

    @Test
    void lockForUseShouldRejectCouponOfAnotherShop() {
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(unusedCoupon());
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(fullReductionTemplate());

        assertThatThrownBy(() -> couponService.lockForUse(
                USER_ID, COUPON_ID, OTHER_SHOP_ID, new BigDecimal("60.00")))
                .isInstanceOf(BizException.class)
                .hasMessage("该券不可用于当前店铺")
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.CONFLICT));

        verify(userCouponMapper, never()).update(isNull(), any());
    }

    @Test
    void lockForUseShouldRejectAmountBelowThreshold() {
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(unusedCoupon());
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(fullReductionTemplate());

        assertThatThrownBy(() -> couponService.lockForUse(
                USER_ID, COUPON_ID, SHOP_ID, new BigDecimal("40.00")))
                .isInstanceOf(BizException.class)
                .hasMessage("订单金额未达到优惠券使用门槛")
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.CONFLICT));

        verify(userCouponMapper, never()).update(isNull(), any());
    }

    @Test
    void lockForUseShouldRejectWhenStatusChangedConcurrently() {
        when(userCouponMapper.selectById(COUPON_ID)).thenReturn(unusedCoupon());
        when(couponTemplateMapper.selectById(TEMPLATE_ID)).thenReturn(fullReductionTemplate());
        when(userCouponMapper.update(isNull(), any())).thenReturn(0);

        assertThatThrownBy(() -> couponService.lockForUse(
                USER_ID, COUPON_ID, SHOP_ID, new BigDecimal("60.00")))
                .isInstanceOf(BizException.class)
                .hasMessage("优惠券状态已变更")
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.CONFLICT));
    }

    /* ---------------- bindOrder ---------------- */

    @Test
    void bindOrderShouldFillOrderIdForUsedCoupon() {
        when(userCouponMapper.update(isNull(), any())).thenReturn(1);

        couponService.bindOrder(COUPON_ID, 900L);

        verify(userCouponMapper).update(isNull(), any());
    }

    @Test
    void bindOrderShouldSkipWhenParametersMissing() {
        couponService.bindOrder(null, 900L);
        couponService.bindOrder(COUPON_ID, null);

        verifyNoInteractions(userCouponMapper);
    }

    /* ---------------- release ---------------- */

    @Test
    void releaseShouldResetCouponWhenOrderMatches() {
        when(userCouponMapper.releaseUsed(COUPON_ID, ORDER_ID)).thenReturn(1);

        couponService.release(COUPON_ID, ORDER_ID);

        // 条件全部内联在 UPDATE 中，单语句完成回退，不做先查后改
        verify(userCouponMapper).releaseUsed(COUPON_ID, ORDER_ID);
        verify(userCouponMapper, never()).update(isNull(), any());
    }

    @Test
    void releaseShouldNotUpdateWhenOrderIdMismatch() {
        when(userCouponMapper.releaseUsed(COUPON_ID, OTHER_ORDER_ID)).thenReturn(0);

        couponService.release(COUPON_ID, OTHER_ORDER_ID);

        // order_id 参与 WHERE：不匹配时影响 0 行，方法静默返回且 orderId 原样下传
        verify(userCouponMapper).releaseUsed(COUPON_ID, OTHER_ORDER_ID);
        verify(userCouponMapper, never()).update(isNull(), any());
    }

    @Test
    void releaseShouldBeIdempotentOnRepeatedCalls() {
        // 第一次命中 1 行，第二次券已是 UNUSED，命中 0 行
        when(userCouponMapper.releaseUsed(COUPON_ID, ORDER_ID)).thenReturn(1, 0);

        couponService.release(COUPON_ID, ORDER_ID);
        couponService.release(COUPON_ID, ORDER_ID);

        verify(userCouponMapper, times(2)).releaseUsed(COUPON_ID, ORDER_ID);
        verify(userCouponMapper, never()).update(isNull(), any());
    }

    /* ---------------- expireBatch ---------------- */

    @Test
    void expireBatchShouldReturnAffectedRows() {
        when(userCouponMapper.expireBatch(200)).thenReturn(7);

        assertThat(couponService.expireBatch(200)).isEqualTo(7);

        verify(userCouponMapper).expireBatch(200);
    }

    @Test
    void expireBatchShouldClampLimitIntoOneToTwoHundred() {
        when(userCouponMapper.expireBatch(200)).thenReturn(3);
        when(userCouponMapper.expireBatch(1)).thenReturn(0);

        // 上界收敛到 200
        assertThat(couponService.expireBatch(1000)).isEqualTo(3);
        // 下界收敛到 1，避免 limit<=0 空转
        assertThat(couponService.expireBatch(-5)).isZero();

        verify(userCouponMapper).expireBatch(200);
        verify(userCouponMapper).expireBatch(1);
    }

    @Test
    void expireBatchShouldReturnZeroWhenNothingToExpire() {
        when(userCouponMapper.expireBatch(50)).thenReturn(0);

        assertThat(couponService.expireBatch(50)).isZero();

        verify(userCouponMapper).expireBatch(50);
    }

    /* ---------------- fixtures ---------------- */

    private CouponTemplate fullReductionTemplate() {
        CouponTemplate template = new CouponTemplate();
        template.setId(TEMPLATE_ID);
        template.setShopId(SHOP_ID);
        template.setName("满50减10");
        template.setType(CouponType.FULL_REDUCTION);
        template.setThresholdAmount(new BigDecimal("50.00"));
        template.setDiscountAmount(new BigDecimal("10.00"));
        template.setTotal(100);
        template.setRemaining(10);
        template.setValidFrom(LocalDateTime.now().minusDays(1));
        template.setValidTo(LocalDateTime.now().plusDays(30));
        template.setStatus(TradeStatus.COUPON_TEMPLATE_ENABLED);
        return template;
    }

    private CouponTemplate discountTemplate(String rate) {
        CouponTemplate template = fullReductionTemplate();
        template.setName("折扣券");
        template.setType(CouponType.DISCOUNT);
        template.setThresholdAmount(BigDecimal.ZERO);
        template.setDiscountAmount(null);
        template.setDiscountRate(new BigDecimal(rate));
        return template;
    }

    private UserCoupon unusedCoupon() {
        UserCoupon coupon = new UserCoupon();
        coupon.setId(COUPON_ID);
        coupon.setUserId(USER_ID);
        coupon.setTemplateId(TEMPLATE_ID);
        coupon.setStatus(CouponStatus.UNUSED);
        coupon.setReceivedAt(LocalDateTime.now().minusHours(2));
        coupon.setExpireAt(LocalDateTime.now().plusDays(7));
        return coupon;
    }
}
