package com.localmind.admin.dashboard;

import com.localmind.common.api.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 运营看板（AD-03）。
 *
 * <p>只读接口，仅 ADMIN 可访问；查询逻辑全部在 {@link AdminDashboardService}，
 * Controller 不直接依赖 Mapper（由架构测试约束）。
 */
@PreAuthorize("hasRole('ADMIN')")
@RestController
@RequestMapping("/api/v1/admin")
public class AdminDashboardController {

    private final AdminDashboardService adminDashboardService;

    public AdminDashboardController(AdminDashboardService adminDashboardService) {
        this.adminDashboardService = adminDashboardService;
    }

    /** 今日订单数、今日销售额、新增用户数、秒杀成功率。 */
    @GetMapping("/dashboard")
    public ApiResponse<AdminDashboardResponse> dashboard() {
        return ApiResponse.ok(adminDashboardService.today());
    }
}
