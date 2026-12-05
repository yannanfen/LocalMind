package com.localmind.trade.coupon;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.CouponTemplateRequest;
import com.localmind.trade.coupon.dto.CouponTemplateResponse;
import com.localmind.trade.coupon.entity.CouponTemplate;
import com.localmind.trade.coupon.mapper.CouponTemplateMapper;
import com.localmind.trade.coupon.service.CouponTemplateService;
import com.localmind.trade.merchant.entity.Merchant;
import com.localmind.trade.merchant.service.MerchantService;
import com.localmind.trade.shop.entity.Shop;
import com.localmind.trade.shop.service.ShopService;
import com.localmind.trade.support.CouponType;
import com.localmind.trade.support.TradeStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CouponTemplateServiceTest {

    private static final Long MERCHANT_USER_ID = 10L;
    private static final Long SHOP_ID = 100L;
    private static final Long OTHER_SHOP_ID = 200L;
    private static final LocalDateTime VALID_FROM = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final LocalDateTime VALID_TO = LocalDateTime.of(2026, 12, 31, 23, 59, 59);

    @Mock
    private CouponTemplateMapper couponTemplateMapper;

    @Mock
    private MerchantService merchantService;

    @Mock
    private ShopService shopService;

    @InjectMocks
    private CouponTemplateService couponTemplateService;

    @Test
    void createFullReductionTemplateShouldPersistEnabledTemplateWithFullRemaining() {
        stubApprovedAndOwnedShop();
        when(couponTemplateMapper.insert(any(CouponTemplate.class))).thenAnswer(invocation -> {
            CouponTemplate template = invocation.getArgument(0);
            template.setId(9L);
            return 1;
        });

        CouponTemplateResponse response = couponTemplateService.create(
                MERCHANT_USER_ID, fullReductionRequest());

        assertThat(response.id()).isEqualTo(9L);
        assertThat(response.shopId()).isEqualTo(SHOP_ID);
        assertThat(response.type()).isEqualTo(CouponType.FULL_REDUCTION);
        assertThat(response.status()).isEqualTo(TradeStatus.COUPON_TEMPLATE_ENABLED);
        assertThat(response.total()).isEqualTo(100);
        assertThat(response.remaining()).isEqualTo(100);
        assertThat(response.thresholdAmount()).isEqualByComparingTo("50.00");
        assertThat(response.discountAmount()).isEqualByComparingTo("10.00");
        assertThat(response.discountRate()).isNull();

        ArgumentCaptor<CouponTemplate> captor = ArgumentCaptor.forClass(CouponTemplate.class);
        verify(couponTemplateMapper).insert(captor.capture());
        assertThat(captor.getValue().getType()).isEqualTo(CouponType.FULL_REDUCTION);
        assertThat(captor.getValue().getRemaining()).isEqualTo(100);
    }

    @Test
    void createDiscountTemplateShouldOnlyPersistDiscountRate() {
        stubApprovedAndOwnedShop();
        when(couponTemplateMapper.insert(any(CouponTemplate.class))).thenAnswer(invocation -> {
            CouponTemplate template = invocation.getArgument(0);
            template.setId(11L);
            return 1;
        });

        CouponTemplateResponse response = couponTemplateService.create(
                MERCHANT_USER_ID, discountRequest());

        assertThat(response.type()).isEqualTo(CouponType.DISCOUNT);
        assertThat(response.discountRate()).isEqualByComparingTo("0.85");
        assertThat(response.discountAmount()).isNull();
        assertThat(response.thresholdAmount()).isEqualByComparingTo("0");
    }

    @Test
    void createShouldRejectWhenMerchantIsNotApproved() {
        when(merchantService.requireApproved(MERCHANT_USER_ID))
                .thenThrow(new BizException(ErrorCode.FORBIDDEN, "商家资质未通过审核"));

        assertThatThrownBy(() -> couponTemplateService.create(MERCHANT_USER_ID, fullReductionRequest()))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.FORBIDDEN));

        verifyNoInteractions(shopService, couponTemplateMapper);
    }

    @Test
    void createShouldRejectWhenShopIsNotOwnedByMerchant() {
        when(merchantService.requireApproved(MERCHANT_USER_ID)).thenReturn(approvedMerchant());
        when(shopService.requireOwned(MERCHANT_USER_ID, SHOP_ID))
                .thenThrow(new BizException(ErrorCode.FORBIDDEN, "无权操作该店铺"));

        assertThatThrownBy(() -> couponTemplateService.create(MERCHANT_USER_ID, fullReductionRequest()))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.FORBIDDEN));

        verifyNoInteractions(couponTemplateMapper);
    }

    @Test
    void createShouldRejectDiscountTemplateWithoutRate() {
        stubApprovedAndOwnedShop();
        CouponTemplateRequest request = new CouponTemplateRequest(SHOP_ID, "八五折券",
                CouponType.DISCOUNT, BigDecimal.ZERO, null, null, 10,
                VALID_FROM, VALID_TO);

        assertThatThrownBy(() -> couponTemplateService.create(MERCHANT_USER_ID, request))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(couponTemplateMapper);
    }

    @Test
    void changeStatusShouldRejectWhenTemplateBelongsToAnotherShop() {
        when(merchantService.requireApproved(MERCHANT_USER_ID)).thenReturn(approvedMerchant());
        CouponTemplate template = existingTemplate(OTHER_SHOP_ID);
        when(couponTemplateMapper.selectById(5L)).thenReturn(template);
        when(shopService.requireOwned(MERCHANT_USER_ID, OTHER_SHOP_ID))
                .thenThrow(new BizException(ErrorCode.FORBIDDEN, "无权操作该店铺"));

        assertThatThrownBy(() -> couponTemplateService.changeStatus(MERCHANT_USER_ID, 5L, false))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getErrorCode())
                        .isEqualTo(ErrorCode.FORBIDDEN));

        verify(couponTemplateMapper, never()).updateById(any(CouponTemplate.class));
        assertThat(template.getStatus()).isEqualTo(TradeStatus.COUPON_TEMPLATE_ENABLED);
    }

    @Test
    void changeStatusShouldUpdateOwnedTemplate() {
        when(merchantService.requireApproved(MERCHANT_USER_ID)).thenReturn(approvedMerchant());
        CouponTemplate template = existingTemplate(SHOP_ID);
        when(couponTemplateMapper.selectById(5L)).thenReturn(template);
        when(shopService.requireOwned(MERCHANT_USER_ID, SHOP_ID)).thenReturn(new Shop());

        couponTemplateService.changeStatus(MERCHANT_USER_ID, 5L, false);

        assertThat(template.getStatus()).isEqualTo(TradeStatus.COUPON_TEMPLATE_DISABLED);
        verify(couponTemplateMapper).updateById(template);
    }

    @Test
    void pageByShopShouldReturnOwnedShopTemplates() {
        when(merchantService.requireApproved(MERCHANT_USER_ID)).thenReturn(approvedMerchant());
        when(shopService.requireOwned(MERCHANT_USER_ID, SHOP_ID)).thenReturn(new Shop());
        CouponTemplate template = existingTemplate(SHOP_ID);
        when(couponTemplateMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            Page<CouponTemplate> pager = invocation.getArgument(0);
            pager.setRecords(List.of(template));
            pager.setTotal(1);
            return pager;
        });

        PageResult<CouponTemplateResponse> result =
                couponTemplateService.pageByShop(MERCHANT_USER_ID, SHOP_ID, 1, 10);

        assertThat(result.records()).hasSize(1);
        assertThat(result.records().getFirst().id()).isEqualTo(5L);
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.size()).isEqualTo(10);
    }

    private void stubApprovedAndOwnedShop() {
        when(merchantService.requireApproved(MERCHANT_USER_ID)).thenReturn(approvedMerchant());
        when(shopService.requireOwned(MERCHANT_USER_ID, SHOP_ID)).thenReturn(new Shop());
    }

    private Merchant approvedMerchant() {
        Merchant merchant = new Merchant();
        merchant.setId(1L);
        merchant.setUserId(MERCHANT_USER_ID);
        merchant.setStatus(TradeStatus.MERCHANT_APPROVED);
        return merchant;
    }

    private CouponTemplate existingTemplate(Long shopId) {
        CouponTemplate template = new CouponTemplate();
        template.setId(5L);
        template.setShopId(shopId);
        template.setName("满50减10");
        template.setType(CouponType.FULL_REDUCTION);
        template.setStatus(TradeStatus.COUPON_TEMPLATE_ENABLED);
        return template;
    }

    private CouponTemplateRequest fullReductionRequest() {
        return new CouponTemplateRequest(SHOP_ID, "满50减10", CouponType.FULL_REDUCTION,
                new BigDecimal("50.00"), new BigDecimal("10.00"), null, 100,
                VALID_FROM, VALID_TO);
    }

    private CouponTemplateRequest discountRequest() {
        return new CouponTemplateRequest(SHOP_ID, "八五折券", CouponType.DISCOUNT,
                BigDecimal.ZERO, null, new BigDecimal("0.85"), 50,
                VALID_FROM, VALID_TO);
    }
}
