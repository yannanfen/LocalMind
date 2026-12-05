package com.localmind.admin.audit;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审计日志查询（AD-05）。
 *
 * <p>{@code GET /api/v1/admin/audit-logs?page&size}，仅 ADMIN 可访问。
 * size 在入口处截断到 100，避免后台表格被放大成全表扫描。
 */
@PreAuthorize("hasRole('ADMIN')")
@RestController
@RequestMapping("/api/v1/admin/audit-logs")
public class AuditLogController {

    /** 单页上限：后台表格一次最多 100 条。 */
    private static final long MAX_PAGE_SIZE = 100L;

    /** size 非法时的兜底页大小。 */
    private static final long DEFAULT_PAGE_SIZE = 20L;

    private final AuditLogService auditLogService;

    public AuditLogController(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    /**
     * @param page 页码，从 1 开始；小于 1 时按 1 处理
     * @param size 每页条数，默认 20；大于 100 时按 100 处理
     */
    @GetMapping
    public ApiResponse<PageResult<AuditLogResponse>> page(
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        long safePage = page < 1L ? 1L : page;
        long safeSize = size < 1L ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        return ApiResponse.ok(auditLogService.page(safePage, safeSize));
    }
}
