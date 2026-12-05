package com.localmind.trade.product.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.trade.product.dto.ProductResponse;
import com.localmind.trade.product.service.ProductService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ProductController {

    private final ProductService productService;

    public ProductController(ProductService productService) {
        this.productService = productService;
    }

    @GetMapping("/shops/{shopId}/products")
    public ApiResponse<PageResult<ProductResponse>> pageByShop(
            @PathVariable Long shopId,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return ApiResponse.ok(productService.pageByShop(shopId, page, size));
    }

    @GetMapping("/products/{productId}")
    public ApiResponse<ProductResponse> detail(@PathVariable Long productId) {
        return ApiResponse.ok(productService.detail(productId));
    }
}
