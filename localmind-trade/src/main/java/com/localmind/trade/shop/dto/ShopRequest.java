package com.localmind.trade.shop.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record ShopRequest(
        @NotBlank(message = "店铺名称不能为空")
        @Size(max = 50, message = "店铺名称最长 50 个字符")
        String name,

        @NotBlank(message = "店铺分类不能为空")
        @Size(max = 30, message = "店铺分类最长 30 个字符")
        String category,

        @NotBlank(message = "店铺地址不能为空")
        @Size(max = 200, message = "店铺地址最长 200 个字符")
        String address,

        @DecimalMin(value = "-90.0", message = "纬度不合法")
        @DecimalMax(value = "90.0", message = "纬度不合法")
        BigDecimal lat,

        @DecimalMin(value = "-180.0", message = "经度不合法")
        @DecimalMax(value = "180.0", message = "经度不合法")
        BigDecimal lng) {
}
