package com.localmind.trade.shop.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.trade.shop.dto.ShopResponse;
import com.localmind.trade.shop.service.ShopService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/shops")
public class ShopController {

    private final ShopService shopService;

    public ShopController(ShopService shopService) {
        this.shopService = shopService;
    }

    @GetMapping
    public ApiResponse<PageResult<ShopResponse>> page(
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return ApiResponse.ok(shopService.page(category, page, size));
    }

    @GetMapping("/{shopId}")
    public ApiResponse<ShopResponse> detail(@PathVariable Long shopId) {
        return ApiResponse.ok(shopService.detail(shopId));
    }
}
