package com.localmind.admin.ai;

import com.localmind.common.security.JwtService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link AdminAiUsageController} 的 MVC 测试（AD-04）。
 *
 * <p>只加载 Web 层：Service 用 {@code @MockitoBean} 替身，
 * 方法级安全用真实的 {@code @EnableMethodSecurity}，这样 403 走的是生产同一条链路
 * （{@code @PreAuthorize} → {@code AccessDeniedException} → {@code GlobalExceptionHandler}）。
 */
@WebMvcTest(controllers = AdminAiUsageController.class)
@Import(AdminAiUsageControllerTest.MethodSecurityConfig.class)
class AdminAiUsageControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AdminAiUsageService adminAiUsageService;

    /** 切片会装配真实的安全过滤器，需要这个替身才能建上下文。 */
    @MockitoBean
    private JwtService jwtService;

    @Test
    @WithMockUser(roles = "USER")
    void nonAdminGetsForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/admin/ai/usage"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));

        verifyNoInteractions(adminAiUsageService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void defaultsToLastSevenDays() throws Exception {
        given(adminAiUsageService.usage(any(), any(), any()))
                .willReturn(new AdminAiUsageResponse(1200L, 3L, 42L, new BigDecimal("0.1234")));

        mockMvc.perform(get("/api/v1/admin/ai/usage"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.tokens").value(1200))
                .andExpect(jsonPath("$.data.conversations").value(3))
                .andExpect(jsonPath("$.data.messages").value(42))
                .andExpect(jsonPath("$.data.cost").value(0.1234));

        ArgumentCaptor<LocalDate> from = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<LocalDate> to = ArgumentCaptor.forClass(LocalDate.class);
        verify(adminAiUsageService).usage(isNull(), from.capture(), to.capture());
        assertEquals(LocalDate.now(), to.getValue(), "to 缺省应为今天");
        assertEquals(6L, ChronoUnit.DAYS.between(from.getValue(), to.getValue()),
                "from 缺省应为 to 往前 6 天，共覆盖 7 个自然日");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void forwardsExplicitRangeAndUserId() throws Exception {
        given(adminAiUsageService.usage(7L, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)))
                .willReturn(new AdminAiUsageResponse(0L, 0L, 0L, BigDecimal.ZERO));

        mockMvc.perform(get("/api/v1/admin/ai/usage")
                        .param("from", "2026-01-01")
                        .param("to", "2026-01-31")
                        .param("userId", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tokens").value(0));

        verify(adminAiUsageService).usage(7L, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void rejectsInvertedRange() throws Exception {
        mockMvc.perform(get("/api/v1/admin/ai/usage")
                        .param("from", "2026-02-01")
                        .param("to", "2026-01-01"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
    }

    /** 切片里显式开启方法级安全，否则 {@code @PreAuthorize} 不会生效。 */
    @TestConfiguration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurityConfig {
    }
}
