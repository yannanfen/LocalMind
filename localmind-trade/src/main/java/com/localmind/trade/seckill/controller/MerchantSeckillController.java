package com.localmind.trade.seckill.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.seckill.dto.SeckillActivityRequest;
import com.localmind.trade.seckill.dto.SeckillActivityResponse;
import com.localmind.trade.seckill.service.SeckillService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商家侧秒杀活动接口：只能为本店创建活动。
 */
@RestController
@RequestMapping("/api/v1/merchant/shops/{shopId}/seckill-activities")
public class MerchantSeckillController {

    private final SeckillService seckillService;

    public MerchantSeckillController(SeckillService seckillService) {
        this.seckillService = seckillService;
    }

    @PostMapping
    public ApiResponse<SeckillActivityResponse> create(
            @PathVariable Long shopId,
            @Valid @RequestBody SeckillActivityRequest request) {
        return ApiResponse.ok(seckillService.create(
                SecurityUtils.currentUserId(), shopId, request));
    }
}
