package com.localmind.trade.order.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.order.dto.CreateOrderRequest;
import com.localmind.trade.order.dto.OrderBrief;
import com.localmind.trade.order.dto.OrderResponse;
import com.localmind.trade.order.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户侧订单接口。
 *
 * <p>所有接口都通过 {@link SecurityUtils#currentUserId()} 取当前用户，路径里的订单号只是业务键；
 * 服务层会再校验归属，非本人订单统一返回“订单不存在”，接口层不做额外判断。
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

    /**
     * 订单详情（含明细）。
     *
     * <p>非本人或不存在都返回 {@code NOT_FOUND}，不区分两者。
     */
    @GetMapping("/{orderNo}")
    public ApiResponse<OrderResponse> detail(@PathVariable String orderNo) {
        return ApiResponse.ok(orderService.detail(SecurityUtils.currentUserId(), orderNo));
    }

    /**
     * 我的订单分页；{@code status} 可选，服务层把 {@code size} 收敛到 {@code [1, 100]}。
     */
    @GetMapping
    public ApiResponse<PageResult<OrderBrief>> pageMine(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(orderService.pageMine(
                SecurityUtils.currentUserId(), status, page, size));
    }

    /**
     * 取消未支付订单；重复取消幂等成功，已支付等非法状态返回 {@code CONFLICT}。
     */
    @PostMapping("/{orderNo}/cancel")
    public ApiResponse<Void> cancel(@PathVariable String orderNo) {
        orderService.cancel(SecurityUtils.currentUserId(), orderNo);
        return ApiResponse.ok();
    }
}
