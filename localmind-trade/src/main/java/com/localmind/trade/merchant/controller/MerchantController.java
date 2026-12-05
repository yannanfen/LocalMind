package com.localmind.trade.merchant.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.merchant.dto.MerchantApplyRequest;
import com.localmind.trade.merchant.dto.MerchantResponse;
import com.localmind.trade.merchant.service.MerchantService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/merchant")
public class MerchantController {

    private final MerchantService merchantService;

    public MerchantController(MerchantService merchantService) {
        this.merchantService = merchantService;
    }

    @PostMapping("/apply")
    public ApiResponse<MerchantResponse> apply(@Valid @RequestBody MerchantApplyRequest request) {
        return ApiResponse.ok(merchantService.apply(SecurityUtils.currentUserId(), request));
    }

    @GetMapping("/profile")
    public ApiResponse<MerchantResponse> profile() {
        return ApiResponse.ok(merchantService.profile(SecurityUtils.currentUserId()));
    }
}
