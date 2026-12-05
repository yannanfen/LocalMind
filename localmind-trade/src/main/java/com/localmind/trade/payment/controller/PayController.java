package com.localmind.trade.payment.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.trade.payment.dto.MockPayCallbackRequest;
import com.localmind.trade.payment.dto.PaymentResult;
import com.localmind.trade.payment.service.PaymentService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 支付回调接口（Mock）。
 *
 * <p>按设计不加入 {@code SecurityConfig} 白名单：当前阶段仍要求登录态，
 * 由 JWT 过滤器统一鉴权；真实渠道接入后再改为“验签代替登录态”的独立安全链。
 */
@RestController
@RequestMapping("/api/v1/pay")
public class PayController {

    private final PaymentService paymentService;

    public PayController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping("/mock-callback")
    public ApiResponse<PaymentResult> mockCallback(
            @Valid @RequestBody MockPayCallbackRequest request) {
        return ApiResponse.ok(paymentService.mockCallback(request));
    }
}
