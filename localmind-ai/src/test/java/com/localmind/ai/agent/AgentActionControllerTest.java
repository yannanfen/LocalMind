package com.localmind.ai.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.common.security.SecurityUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * {@link AgentActionController} 单元测试（AI-31）。
 *
 * <p>登录态用 {@code mockStatic(SecurityUtils)} 注入，不启动 Spring Security。
 */
@ExtendWith(MockitoExtension.class)
class AgentActionControllerTest {

    private static final Long USER_ID = 7L;

    @Mock
    private PendingActionService pendingActionService;

    private AgentActionController controller;

    @BeforeEach
    void setUp() {
        controller = new AgentActionController(pendingActionService);
    }

    @Test
    void confirmReturnsBookingIdAndStatus() {
        try (MockedStatic<SecurityUtils> mocked = mockStatic(SecurityUtils.class)) {
            mocked.when(SecurityUtils::currentUserId).thenReturn(USER_ID);
            when(pendingActionService.confirm(USER_ID, "pa_1")).thenReturn(500L);

            ApiResponse<AgentActionController.ConfirmResponse> response = controller.confirm("pa_1");

            assertThat(response.getCode()).isZero();
            assertThat(response.getData().bookingId()).isEqualTo(500L);
            assertThat(response.getData().status()).isEqualTo("CREATED");
        }
    }

    @Test
    void confirmPropagatesExpiredAction() {
        try (MockedStatic<SecurityUtils> mocked = mockStatic(SecurityUtils.class)) {
            mocked.when(SecurityUtils::currentUserId).thenReturn(USER_ID);
            when(pendingActionService.confirm(USER_ID, "pa_x"))
                    .thenThrow(new BizException(ErrorCode.NOT_FOUND, "确认请求不存在或已过期"));

            assertThatThrownBy(() -> controller.confirm("pa_x"))
                    .isInstanceOf(BizException.class)
                    .hasMessage("确认请求不存在或已过期");
        }
    }
}
