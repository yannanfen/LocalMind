package com.localmind.trade.payment.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * Mock 支付回调请求。
 *
 * <p>{@code sign} 是服务端与调用方共享密钥的 HMAC-SHA256 小写十六进制串，签名内容为
 * {@code orderNo + amount.toPlainString() + payNo + status}；金额必须与下单时一致，
 * 因此调用方需按原样（含小数位）参与签名。
 */
public record MockPayCallbackRequest(
        @NotBlank(message = "订单号不能为空")
        String orderNo,

        @NotBlank(message = "支付流水号不能为空")
        String payNo,

        @NotNull(message = "支付金额不能为空")
        @DecimalMin(value = "0.01", message = "支付金额必须大于 0")
        BigDecimal amount,

        @NotBlank(message = "支付状态不能为空")
        String status,

        @NotBlank(message = "签名不能为空")
        String sign) {
}
