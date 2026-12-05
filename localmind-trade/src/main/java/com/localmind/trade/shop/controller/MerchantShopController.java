package com.localmind.trade.shop.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.shop.dto.ShopRequest;
import com.localmind.trade.shop.dto.ShopResponse;
import com.localmind.trade.shop.service.ShopService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/merchant/shops")
public class MerchantShopController {

    private final ShopService shopService;

    public MerchantShopController(ShopService shopService) {
        this.shopService = shopService;
    }

    @GetMapping
    public ApiResponse<List<ShopResponse>> mine() {
        return ApiResponse.ok(shopService.mine(SecurityUtils.currentUserId()));
    }

    @PostMapping
    public ApiResponse<ShopResponse> create(@Valid @RequestBody ShopRequest request) {
        return ApiResponse.ok(shopService.create(SecurityUtils.currentUserId(), request));
    }

    @PutMapping("/{shopId}")
    public ApiResponse<ShopResponse> update(@PathVariable Long shopId,
                                            @Valid @RequestBody ShopRequest request) {
        return ApiResponse.ok(shopService.update(SecurityUtils.currentUserId(), shopId, request));
    }

    @PostMapping("/{shopId}/status")
    public ApiResponse<Void> changeStatus(@PathVariable Long shopId, @RequestParam boolean open) {
        shopService.changeStatus(SecurityUtils.currentUserId(), shopId, open);
        return ApiResponse.ok();
    }
}
