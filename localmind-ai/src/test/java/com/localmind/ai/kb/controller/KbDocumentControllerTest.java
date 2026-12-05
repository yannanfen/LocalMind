package com.localmind.ai.kb.controller;

import com.localmind.ai.kb.service.DocumentResponse;
import com.localmind.ai.kb.service.KbDocumentService;
import com.localmind.common.api.ApiResponse;
import com.localmind.common.security.SecurityUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KbDocumentControllerTest {

    private static final Long USER_ID = 7L;

    @Mock
    private KbDocumentService documentService;

    private KbDocumentController controller;

    @BeforeEach
    void setUp() {
        controller = new KbDocumentController(documentService);
    }

    @Test
    void uploadShouldPassCurrentUserIdAndReturnWrappedResponse() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "faq.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        DocumentResponse response = response(42L, "faq");
        when(documentService.uploadAndProcess(USER_ID, null, file, null, null)).thenReturn(response);

        try (MockedStatic<SecurityUtils> mocked = mockStatic(SecurityUtils.class)) {
            mocked.when(SecurityUtils::currentUserId).thenReturn(USER_ID);

            ApiResponse<DocumentResponse> result = controller.upload(file, null, null, null);

            assertThat(result.getCode()).isZero();
            assertThat(result.getData()).isEqualTo(response);
        }
        verify(documentService).uploadAndProcess(USER_ID, null, file, null, null);
    }

    @Test
    void uploadShouldForwardOptionalTitleShopAndDocType() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "policy.pdf", "application/pdf", new byte[]{1, 2, 3});
        DocumentResponse response = response(43L, "POLICY");
        when(documentService.uploadAndProcess(USER_ID, 9L, file, "店铺政策", "policy")).thenReturn(response);

        try (MockedStatic<SecurityUtils> mocked = mockStatic(SecurityUtils.class)) {
            mocked.when(SecurityUtils::currentUserId).thenReturn(USER_ID);

            ApiResponse<DocumentResponse> result = controller.upload(file, "店铺政策", 9L, "policy");

            assertThat(result.getData()).isEqualTo(response);
        }
        verify(documentService).uploadAndProcess(USER_ID, 9L, file, "店铺政策", "policy");
    }

    private static DocumentResponse response(Long id, String title) {
        return new DocumentResponse(id, 0L, "FAQ", title, "data/kb/a.txt", "PENDING",
                null, 0, 3L, "text/plain", USER_ID);
    }
}
