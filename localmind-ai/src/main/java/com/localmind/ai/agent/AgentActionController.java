package com.localmind.ai.agent;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.security.SecurityUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 写操作确认接口（AI-29）。
 *
 * <p>模型生成的预约只存在于 Redis，用户点击确认后才会真正落库
 * {@code shop_booking}；重复确认由服务端幂等保证返回同一 bookingId。
 */
@RestController
@RequestMapping("/api/v1/ai/actions")
public class AgentActionController {

    private final PendingActionService pendingActionService;

    public AgentActionController(PendingActionService pendingActionService) {
        this.pendingActionService = pendingActionService;
    }

    /**
     * 确认一条待执行的写操作。
     *
     * @param id 确认请求 ID
     * @return {@code {bookingId, status}}
     */
    @PostMapping("/{id}/confirm")
    public ApiResponse<ConfirmResponse> confirm(@PathVariable String id) {
        Long userId = SecurityUtils.currentUserId();
        Long bookingId = pendingActionService.confirm(userId, id);
        return ApiResponse.ok(new ConfirmResponse(bookingId, "CREATED"));
    }

    /**
     * 确认结果。
     *
     * @param bookingId 预约单 ID
     * @param status    预约状态
     */
    public record ConfirmResponse(Long bookingId, String status) {
    }
}
