package com.localmind.trade.merchant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record MerchantRejectRequest(
        @NotBlank(message = "驳回原因不能为空")
        @Size(max = 200, message = "驳回原因最长 200 个字符")
        String reason) {
}
