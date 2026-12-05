package com.localmind.trade.coupon.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.coupon.dto.CouponTemplateRequest;
import com.localmind.trade.coupon.dto.CouponTemplateResponse;
import com.localmind.trade.coupon.entity.CouponTemplate;
import com.localmind.trade.coupon.mapper.CouponTemplateMapper;
import com.localmind.trade.merchant.service.MerchantService;
import com.localmind.trade.shop.service.ShopService;
import com.localmind.trade.support.CouponType;
import com.localmind.trade.support.TradeStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * 商家券模板管理：分页、创建、上下架。
 *
 * <p>所有操作都要求商家已通过审核，且只能操作本店模板。
 */
@Service
public class CouponTemplateService {

    private final CouponTemplateMapper couponTemplateMapper;
    private final MerchantService merchantService;
    private final ShopService shopService;

    public CouponTemplateService(CouponTemplateMapper couponTemplateMapper,
                                 MerchantService merchantService,
                                 ShopService shopService) {
        this.couponTemplateMapper = couponTemplateMapper;
        this.merchantService = merchantService;
        this.shopService = shopService;
    }

    /** 商家：本店券模板（含已停用）。 */
    public PageResult<CouponTemplateResponse> pageByShop(Long merchantUserId, Long shopId,
                                                          long page, long size) {
        merchantService.requireApproved(merchantUserId);
        shopService.requireOwned(merchantUserId, shopId);
        Page<CouponTemplate> pager = new Page<>(page, Math.min(size, 100));
        couponTemplateMapper.selectPage(pager, new LambdaQueryWrapper<CouponTemplate>()
                .eq(CouponTemplate::getShopId, shopId)
                .orderByDesc(CouponTemplate::getId));
        return PageResult.of(pager, CouponTemplateResponse::from);
    }

    @Transactional
    public CouponTemplateResponse create(Long merchantUserId, CouponTemplateRequest request) {
        merchantService.requireApproved(merchantUserId);
        shopService.requireOwned(merchantUserId, request.shopId());
        validate(request);

        CouponTemplate template = new CouponTemplate();
        template.setShopId(request.shopId());
        template.setName(request.name());
        template.setType(request.type());
        template.setThresholdAmount(request.thresholdAmount() == null
                ? BigDecimal.ZERO : request.thresholdAmount());
        if (CouponType.FULL_REDUCTION.equals(request.type())) {
            template.setDiscountAmount(request.discountAmount());
        } else {
            template.setDiscountRate(request.discountRate());
        }
        template.setTotal(request.total());
        template.setRemaining(request.total());
        template.setValidFrom(request.validFrom());
        template.setValidTo(request.validTo());
        template.setStatus(TradeStatus.COUPON_TEMPLATE_ENABLED);
        couponTemplateMapper.insert(template);
        return CouponTemplateResponse.from(template);
    }

    @Transactional
    public void changeStatus(Long merchantUserId, Long templateId, boolean enabled) {
        merchantService.requireApproved(merchantUserId);
        CouponTemplate template = couponTemplateMapper.selectById(templateId);
        if (template == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "优惠券模板不存在");
        }
        shopService.requireOwned(merchantUserId, template.getShopId());
        template.setStatus(enabled
                ? TradeStatus.COUPON_TEMPLATE_ENABLED : TradeStatus.COUPON_TEMPLATE_DISABLED);
        couponTemplateMapper.updateById(template);
    }

    /** 校验类型与券面字段的组合关系，以及有效期区间。 */
    private void validate(CouponTemplateRequest request) {
        if (!CouponType.FULL_REDUCTION.equals(request.type())
                && !CouponType.DISCOUNT.equals(request.type())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "券类型仅支持 FULL_REDUCTION 或 DISCOUNT");
        }
        if (!request.validFrom().isBefore(request.validTo())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "生效时间必须早于失效时间");
        }
        if (CouponType.FULL_REDUCTION.equals(request.type())) {
            if (request.discountAmount() == null
                    || request.discountAmount().compareTo(BigDecimal.ZERO) <= 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "满减券必须填写大于 0 的 discountAmount");
            }
            if (request.discountRate() != null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "满减券不能填写 discountRate");
            }
        } else {
            if (request.discountRate() == null
                    || request.discountRate().compareTo(BigDecimal.ZERO) <= 0
                    || request.discountRate().compareTo(BigDecimal.ONE) > 0) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "折扣券必须填写 0 到 1 之间的 discountRate");
            }
            if (request.discountAmount() != null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "折扣券不能填写 discountAmount");
            }
        }
    }
}
