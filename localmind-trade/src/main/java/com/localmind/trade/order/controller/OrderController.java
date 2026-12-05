package com.localmind.trade.order.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.order.dto.CreateOrderRequest;
import com.localmind.trade.order.dto.OrderResponse;
import com.localmind.trade.order.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户侧订单接口。
 */
@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    public ApiResponse<OrderResponse> create(@Valid @RequestBody CreateOrderRequest request) {
        return ApiResponse.ok(orderService.create(SecurityUtils.currentUserId(), request));
    }
}
