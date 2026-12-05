package com.localmind.ai.kb.controller;

import com.localmind.ai.kb.service.DocumentResponse;
import com.localmind.ai.kb.service.KbDocumentManageService;
import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.common.security.SecurityUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AI-11：{@link KbDocumentManageController} 透传当前用户与参数、202 语义。
 *
 * <p>未登录由全局安全链拦截，这里不重复测试；登录态用 {@code mockStatic(SecurityUtils)} 注入。
 */
@ExtendWith(MockitoExtension.class)
class KbDocumentManageControllerTest {

    private static final Long USER_ID = 7L;

    private static final Long DOC_ID = 42L;

    @Mock
    private KbDocumentManageService manageService;

    private KbDocumentManageController controller;

    @BeforeEach
    void setUp() {
        controller = new KbDocumentManageController(manageService);
    }

    @Test
    void listShouldPassCurrentUserAndQueryParams() {
        DocumentResponse response = new DocumentResponse(
                DOC_ID, 9L, "FAQ", "faq", "data/kb/a.txt", "READY", null, 4, 3L, "text/plain", USER_ID);
        PageResult<DocumentResponse> page = new PageResult<>(List.of(response), 1, 2, 10);
        when(manageService.listDocuments(USER_ID, 2, 10, "READY")).thenReturn(page);

        try (MockedStatic<SecurityUtils> mocked = mockStatic(SecurityUtils.class)) {
            mocked.when(SecurityUtils::currentUserId).thenReturn(USER_ID);

            ApiResponse<PageResult<DocumentResponse>> result = controller.list(2, 10, "READY");

            assertThat(result.getCode()).isZero();
            assertThat(result.getData()).isEqualTo(page);
            assertThat(result.getData().records()).extracting(DocumentResponse::id).containsExactly(DOC_ID);
        }
        verify(manageService).listDocuments(USER_ID, 2, 10, "READY");
    }

    @Test
    void deleteShouldPassCurrentUserAndDocumentId() {
        try (MockedStatic<SecurityUtils> mocked = mockStatic(SecurityUtils.class)) {
            mocked.when(SecurityUtils::currentUserId).thenReturn(USER_ID);

            ApiResponse<Void> result = controller.delete(DOC_ID);

            assertThat(result.getCode()).isZero();
            assertThat(result.getData()).isNull();
        }
        verify(manageService).deleteDocument(DOC_ID, USER_ID);
    }

    @Test
    void reindexShouldAnswerAcceptedAndPassCurrentUser() throws Exception {
        try (MockedStatic<SecurityUtils> mocked = mockStatic(SecurityUtils.class)) {
            mocked.when(SecurityUtils::currentUserId).thenReturn(USER_ID);

            ApiResponse<Void> result = controller.reindex(DOC_ID);

            assertThat(result.getCode()).isZero();
            assertThat(result.getData()).isNull();
        }
        verify(manageService).reindex(DOC_ID, USER_ID);

        // 202 由 @ResponseStatus 表达（重量级 MockMvc 只能起 Spring 上下文，这里直接读注解）
        ResponseStatus responseStatus = KbDocumentManageController.class
                .getMethod("reindex", Long.class)
                .getAnnotation(ResponseStatus.class);
        assertThat(responseStatus).isNotNull();
        assertThat(responseStatus.value()).isEqualTo(HttpStatus.ACCEPTED);
    }
}
