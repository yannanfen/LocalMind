package com.localmind.trade.seckill.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.trade.seckill.dto.SeckillActivityResponse;
import com.localmind.trade.seckill.service.SeckillService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户侧秒杀活动接口（公开，无需登录）。
 */
@RestController
@RequestMapping("/api/v1/seckill/activities")
public class SeckillController {

    private final SeckillService seckillService;

    public SeckillController(SeckillService seckillService) {
        this.seckillService = seckillService;
    }

    @GetMapping
    public ApiResponse<PageResult<SeckillActivityResponse>> page(
            @RequestParam(required = false) Long shopId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(seckillService.pageByShop(shopId, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<SeckillActivityResponse> detail(@PathVariable Long id) {
        return ApiResponse.ok(seckillService.detail(id));
    }
}
