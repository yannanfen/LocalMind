package com.localmind.trade.coupon.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.coupon.dto.UserCouponResponse;
import com.localmind.trade.coupon.service.CouponService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户侧优惠券接口。
 */
@RestController
@RequestMapping("/api/v1/coupons")
public class CouponController {

    private final CouponService couponService;

    public CouponController(CouponService couponService) {
        this.couponService = couponService;
    }

    @PostMapping("/{templateId}/receive")
    public ApiResponse<UserCouponResponse> receive(@PathVariable Long templateId) {
        return ApiResponse.ok(couponService.receive(SecurityUtils.currentUserId(), templateId));
    }

    @GetMapping("/mine")
    public ApiResponse<PageResult<UserCouponResponse>> mine(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return ApiResponse.ok(couponService.mine(
                SecurityUtils.currentUserId(), status, page, size));
    }
}
