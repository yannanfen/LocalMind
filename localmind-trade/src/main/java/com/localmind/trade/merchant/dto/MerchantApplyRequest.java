package com.localmind.trade.merchant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record MerchantApplyRequest(
        @NotBlank(message = "商家名称不能为空")
        @Size(max = 50, message = "商家名称最长 50 个字符")
        String name,

        @NotBlank(message = "营业执照号不能为空")
        @Size(max = 50, message = "营业执照号最长 50 个字符")
        String licenseNo) {
}
