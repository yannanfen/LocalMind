package com.localmind.admin.audit;

import com.localmind.common.api.PageResult;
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

import java.util.List;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link AuditLogController} 的 MVC 测试（AD-04）。
 *
 * <p>重点覆盖入口参数归一化：page/size 缺省值、size 超过 100 被截断、非法值兜底。
 * 截断放在 Controller，Service 只接收已校验的分页参数。
 */
@WebMvcTest(controllers = AuditLogController.class)
@Import(AuditLogControllerTest.MethodSecurityConfig.class)
class AuditLogControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuditLogService auditLogService;

    @MockitoBean
    private JwtService jwtService;

    @Test
    @WithMockUser(roles = "USER")
    void nonAdminGetsForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/admin/audit-logs"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));

        verifyNoInteractions(auditLogService);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void defaultsToFirstPageOfTwenty() throws Exception {
        given(auditLogService.page(1L, 20L)).willReturn(new PageResult<>(List.of(), 0L, 1L, 20L));

        mockMvc.perform(get("/api/v1/admin/audit-logs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(20));

        verify(auditLogService).page(1L, 20L);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void truncatesOversizedPageToHundred() throws Exception {
        given(auditLogService.page(2L, 100L)).willReturn(new PageResult<>(List.of(), 0L, 2L, 100L));

        mockMvc.perform(get("/api/v1/admin/audit-logs")
                        .param("page", "2")
                        .param("size", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(100));

        verify(auditLogService).page(2L, 100L);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void normalizesInvalidPaging() throws Exception {
        given(auditLogService.page(1L, 20L)).willReturn(new PageResult<>(List.of(), 0L, 1L, 20L));

        mockMvc.perform(get("/api/v1/admin/audit-logs")
                        .param("page", "0")
                        .param("size", "0"))
                .andExpect(status().isOk());

        verify(auditLogService).page(1L, 20L);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurityConfig {
    }
}
