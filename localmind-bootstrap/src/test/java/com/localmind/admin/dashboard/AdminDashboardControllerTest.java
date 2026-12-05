package com.localmind.admin.dashboard;

import com.localmind.common.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link AdminDashboardController} 的 MVC 测试（AD-04）。
 *
 * <p>看板数值由 SQL 聚合，这里只验证 Web 层：权限、字段名与序列化结果，
 * 聚合口径的验证放到了真实数据库上（见交付说明中的待执行 SQL）。
 */
@WebMvcTest(controllers = AdminDashboardController.class)
@Import(AdminDashboardControllerTest.MethodSecurityConfig.class)
class AdminDashboardControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AdminDashboardService adminDashboardService;

    @MockitoBean
    private JwtService jwtService;

    @Test
    @WithMockUser(roles = "USER")
    void nonAdminGetsForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/admin/dashboard"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));

        verifyNoInteractions(adminDashboardService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void returnsTodayMetrics() throws Exception {
        given(adminDashboardService.today()).willReturn(new AdminDashboardResponse(
                12L, new BigDecimal("328.50"), 4L, new BigDecimal("0.6250")));

        mockMvc.perform(get("/api/v1/admin/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.todayOrders").value(12))
                .andExpect(jsonPath("$.data.todaySales").value(328.50))
                .andExpect(jsonPath("$.data.newUsers").value(4))
                .andExpect(jsonPath("$.data.seckillSuccessRate").value(0.6250));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void reportsZeroRateWhenNoSeckillAttempt() throws Exception {
        given(adminDashboardService.today()).willReturn(new AdminDashboardResponse(
                0L, BigDecimal.ZERO, 0L, BigDecimal.ZERO));

        mockMvc.perform(get("/api/v1/admin/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.todayOrders").value(0))
                .andExpect(jsonPath("$.data.seckillSuccessRate").value(0));
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurityConfig {
    }
}
