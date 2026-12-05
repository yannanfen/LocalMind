package com.localmind.trade.coupon.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.coupon.dto.CouponTemplateRequest;
import com.localmind.trade.coupon.dto.CouponTemplateResponse;
import com.localmind.trade.coupon.service.CouponTemplateService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/merchant/coupons")
public class MerchantCouponController {

    private final CouponTemplateService couponTemplateService;

    public MerchantCouponController(CouponTemplateService couponTemplateService) {
        this.couponTemplateService = couponTemplateService;
    }

    @GetMapping
    public ApiResponse<PageResult<CouponTemplateResponse>> page(
            @RequestParam Long shopId,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return ApiResponse.ok(couponTemplateService.pageByShop(
                SecurityUtils.currentUserId(), shopId, page, size));
    }

    @PostMapping
    public ApiResponse<CouponTemplateResponse> create(
            @Valid @RequestBody CouponTemplateRequest request) {
        return ApiResponse.ok(couponTemplateService.create(
                SecurityUtils.currentUserId(), request));
    }

    @PostMapping("/{id}/status")
    public ApiResponse<Void> changeStatus(@PathVariable Long id, @RequestParam boolean enabled) {
        couponTemplateService.changeStatus(SecurityUtils.currentUserId(), id, enabled);
        return ApiResponse.ok();
    }
}
