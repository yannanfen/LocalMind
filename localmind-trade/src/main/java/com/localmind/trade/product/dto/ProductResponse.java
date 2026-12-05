package com.localmind.trade.product.dto;

import com.localmind.trade.product.entity.Product;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record ProductResponse(
        Long id,
        Long shopId,
        String name,
        String description,
        BigDecimal price,
        Integer stock,
        Integer status,
        LocalDateTime createdAt) {

    public static ProductResponse from(Product product) {
        return new ProductResponse(product.getId(), product.getShopId(), product.getName(),
                product.getDescription(), product.getPrice(), product.getStock(),
                product.getStatus(), product.getCreatedAt());
    }
}
