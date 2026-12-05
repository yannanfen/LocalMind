package com.localmind.trade.seckill.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.seckill.dto.SeckillActivityResponse;
import com.localmind.trade.seckill.dto.SeckillGrabResult;
import com.localmind.trade.seckill.service.SeckillGrabService;
import com.localmind.trade.seckill.service.SeckillService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户侧秒杀活动接口：活动列表与详情公开，抢购需登录。
 */
@RestController
@RequestMapping("/api/v1/seckill/activities")
public class SeckillController {

    private final SeckillService seckillService;
    private final SeckillGrabService seckillGrabService;

    public SeckillController(SeckillService seckillService,
                             SeckillGrabService seckillGrabService) {
        this.seckillService = seckillService;
        this.seckillGrabService = seckillGrabService;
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

    /**
     * 抢购：登录用户发起一次抢购，成功返回 QUEUED 表示已受理并等待异步落单。
     */
    @PostMapping("/{activityId}/orders")
    public ApiResponse<SeckillGrabResult> grab(@PathVariable Long activityId) {
        return ApiResponse.ok(seckillGrabService.grab(
                activityId, SecurityUtils.currentUserId()));
    }
}
