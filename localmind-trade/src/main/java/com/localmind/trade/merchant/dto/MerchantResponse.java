package com.localmind.trade.merchant.dto;

import com.localmind.trade.merchant.entity.Merchant;

import java.time.LocalDateTime;

public record MerchantResponse(
        Long id,
        Long userId,
        String name,
        String licenseNo,
        Integer status,
        String rejectReason,
        LocalDateTime createdAt) {

    public static MerchantResponse from(Merchant merchant) {
        return new MerchantResponse(merchant.getId(), merchant.getUserId(), merchant.getName(),
                merchant.getLicenseNo(), merchant.getStatus(), merchant.getRejectReason(),
                merchant.getCreatedAt());
    }
}
