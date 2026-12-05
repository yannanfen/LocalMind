package com.localmind.trade.product.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.product.dto.ProductRequest;
import com.localmind.trade.product.dto.ProductResponse;
import com.localmind.trade.product.service.ProductService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/merchant")
public class MerchantProductController {

    private final ProductService productService;

    public MerchantProductController(ProductService productService) {
        this.productService = productService;
    }

    @GetMapping("/shops/{shopId}/products")
    public ApiResponse<PageResult<ProductResponse>> page(
            @PathVariable Long shopId,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return ApiResponse.ok(productService.merchantPage(SecurityUtils.currentUserId(), shopId, page, size));
    }

    @PostMapping("/shops/{shopId}/products")
    public ApiResponse<ProductResponse> create(@PathVariable Long shopId,
                                               @Valid @RequestBody ProductRequest request) {
        return ApiResponse.ok(productService.create(SecurityUtils.currentUserId(), shopId, request));
    }

    @PutMapping("/products/{productId}")
    public ApiResponse<ProductResponse> update(@PathVariable Long productId,
                                               @Valid @RequestBody ProductRequest request) {
        return ApiResponse.ok(productService.update(SecurityUtils.currentUserId(), productId, request));
    }

    @PostMapping("/products/{productId}/status")
    public ApiResponse<Void> changeStatus(@PathVariable Long productId, @RequestParam boolean on) {
        productService.changeStatus(SecurityUtils.currentUserId(), productId, on);
        return ApiResponse.ok();
    }
}
