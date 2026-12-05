package com.localmind.admin.merchant;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.trade.merchant.dto.MerchantRejectRequest;
import com.localmind.trade.merchant.dto.MerchantResponse;
import com.localmind.trade.merchant.service.MerchantService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@PreAuthorize("hasRole('ADMIN')")
@RestController
@RequestMapping("/api/v1/admin/merchants")
public class AdminMerchantController {

    private final MerchantService merchantService;

    public AdminMerchantController(MerchantService merchantService) {
        this.merchantService = merchantService;
    }

    @GetMapping
    public ApiResponse<PageResult<MerchantResponse>> page(
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return ApiResponse.ok(merchantService.page(status, page, size));
    }

    @PostMapping("/{merchantId}/approve")
    public ApiResponse<Void> approve(@PathVariable Long merchantId) {
        merchantService.approve(merchantId);
        return ApiResponse.ok();
    }

    @PostMapping("/{merchantId}/reject")
    public ApiResponse<Void> reject(@PathVariable Long merchantId,
                                    @Valid @RequestBody MerchantRejectRequest request) {
        merchantService.reject(merchantId, request.reason());
        return ApiResponse.ok();
    }
}
