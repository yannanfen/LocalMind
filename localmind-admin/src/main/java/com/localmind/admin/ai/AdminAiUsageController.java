package com.localmind.admin.ai;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * AI 用量查询（AD-02）。
 *
 * <p>{@code GET /api/v1/admin/ai/usage?from&to&userId}，整体仅限 ADMIN。
 * from/to 为 ISO 日期（{@code yyyy-MM-dd}，含首尾两天），都不传时默认最近 7 天；
 * userId 可空，口径由 {@link AdminAiUsageService} 说明。
 */
@PreAuthorize("hasRole('ADMIN')")
@RestController
@RequestMapping("/api/v1/admin/ai")
public class AdminAiUsageController {

    /** 未指定时间范围时默认统计最近 7 天（含今天）。 */
    private static final int DEFAULT_WINDOW_DAYS = 7;

    private final AdminAiUsageService adminAiUsageService;

    public AdminAiUsageController(AdminAiUsageService adminAiUsageService) {
        this.adminAiUsageService = adminAiUsageService;
    }

    /**
     * @param from   起始日期（ISO，含），缺省为 to 往前 6 天
     * @param to     结束日期（ISO，含），缺省为今天
     * @param userId 用户 ID，可为空
     */
    @GetMapping("/usage")
    public ApiResponse<AdminAiUsageResponse> usage(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long userId) {
        LocalDate end = to == null ? LocalDate.now() : to;
        LocalDate start = from == null ? end.minusDays(DEFAULT_WINDOW_DAYS - 1L) : from;
        if (start.isAfter(end)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "from 不能晚于 to");
        }
        return ApiResponse.ok(adminAiUsageService.usage(userId, start, end));
    }
}
