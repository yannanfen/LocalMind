package com.localmind.ai.kb.service;

import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.ai.kb.mapper.KbDocumentMapper;
import com.localmind.ai.kb.pipeline.DocumentPipeline;
import com.localmind.ai.kb.storage.KbFileStorage;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AI-10 接入点：{@link KbDocumentService#uploadAndProcess} 在上传成功后投递异步流水线，
 * 而不改动 {@link KbDocumentService#upload} 的既有行为。
 */
@ExtendWith(MockitoExtension.class)
class KbDocumentServiceUploadAndProcessTest {

    private static final Long USER_ID = 7L;

    private static final Long DOC_ID = 42L;

    private static final String STORED_PATH = "/data/kb/abc.txt";

    @Mock
    private KbDocumentMapper documentMapper;

    @Mock
    private KbFileStorage fileStorage;

    @Mock
    private DocumentPipeline documentPipeline;

    private KbDocumentService documentService;

    @BeforeEach
    void setUp() {
        documentService = new KbDocumentService(documentMapper, fileStorage);
    }

    @Test
    void uploadAndProcessShouldDispatchAsyncPipelineAfterUpload() {
        documentService.setDocumentPipeline(documentPipeline);
        stubUploadSuccess();

        DocumentResponse response = documentService.uploadAndProcess(USER_ID, textFile());

        assertThat(response.id()).isEqualTo(DOC_ID);
        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.ownerId()).isEqualTo(USER_ID);
        assertThat(response.filePath()).isEqualTo(STORED_PATH);

        // 先落库拿到 ID，再投递异步任务
        InOrder inOrder = inOrder(documentMapper, documentPipeline);
        inOrder.verify(documentMapper).insert(any(KbDocument.class));
        inOrder.verify(documentPipeline).processAsync(DOC_ID);
    }

    @Test
    void uploadAndProcessShouldStillReturnWhenPipelineNotInjected() {
        // 纯单测/非 Spring 环境下没有流水线：只上传，不抛异常
        stubUploadSuccess();

        DocumentResponse response = documentService.uploadAndProcess(USER_ID, textFile());

        assertThat(response.id()).isEqualTo(DOC_ID);
        verify(documentMapper).insert(any(KbDocument.class));
    }

    @Test
    void uploadAndProcessShouldNotDispatchWhenUploadFails() {
        documentService.setDocumentPipeline(documentPipeline);
        MultipartFile empty = new MockMultipartFile("file", "faq.txt", "text/plain", new byte[0]);

        Throwable thrown = catchThrowable(() -> documentService.uploadAndProcess(USER_ID, empty));

        assertThat(thrown).isInstanceOf(BizException.class).hasMessage("请上传文件");
        assertThat(((BizException) thrown).getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID);
        verifyNoInteractions(fileStorage, documentMapper, documentPipeline);
    }

    @Test
    void uploadShouldKeepNotDispatchingPipeline() {
        documentService.setDocumentPipeline(documentPipeline);
        stubUploadSuccess();

        DocumentResponse response = documentService.upload(USER_ID, textFile());

        assertThat(response.id()).isEqualTo(DOC_ID);
        // 既有上传接口行为不变：只写 PENDING 行，不触发解析
        verify(documentPipeline, never()).processAsync(any());
    }

    private void stubUploadSuccess() {
        when(fileStorage.store(any(MultipartFile.class), eq("txt")))
                .thenReturn(new KbFileStorage.StoredFile(STORED_PATH, 2L));
        when(documentMapper.insert(any(KbDocument.class))).thenAnswer(invocation -> {
            KbDocument document = invocation.getArgument(0);
            document.setId(DOC_ID);
            return 1;
        });
    }

    private static MultipartFile textFile() {
        return new MockMultipartFile("file", "faq.txt", "text/plain", "hi".getBytes(StandardCharsets.UTF_8));
    }
}
