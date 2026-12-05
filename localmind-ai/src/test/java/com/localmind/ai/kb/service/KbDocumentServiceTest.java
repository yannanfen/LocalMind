package com.localmind.ai.kb.service;

import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.ai.kb.mapper.KbDocumentMapper;
import com.localmind.ai.kb.storage.KbFileStorage;
import com.localmind.ai.kb.storage.KbStorageProperties;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KbDocumentServiceTest {

    private static final Long USER_ID = 7L;

    @TempDir
    Path tempDir;

    @Mock
    private KbDocumentMapper documentMapper;

    private KbDocumentService documentService;

    @BeforeEach
    void setUp() {
        KbStorageProperties properties = new KbStorageProperties();
        properties.setStorageDir(tempDir.toString());
        documentService = new KbDocumentService(documentMapper, new KbFileStorage(properties));
    }

    @Test
    void uploadShouldStoreFileAndInsertPendingRecord() throws IOException {
        MockMultipartFile file = new MockMultipartFile(
                "file", "退款政策.txt", "text/plain", "支持七天无理由退款".getBytes(StandardCharsets.UTF_8));
        when(documentMapper.insert(any(KbDocument.class))).thenAnswer(invocation -> {
            KbDocument document = invocation.getArgument(0);
            document.setId(42L);
            return 1;
        });

        DocumentResponse response = documentService.upload(USER_ID, 5L, file, null, null);

        assertThat(response.id()).isEqualTo(42L);
        assertThat(response.shopId()).isEqualTo(5L);
        assertThat(response.title()).isEqualTo("退款政策");
        assertThat(response.docType()).isEqualTo(KbDocumentService.DEFAULT_DOC_TYPE);
        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.chunkCount()).isZero();
        assertThat(response.size()).isEqualTo(file.getSize());
        assertThat(response.contentType()).isEqualTo("text/plain");
        assertThat(response.ownerId()).isEqualTo(USER_ID);

        Path stored = Path.of(response.filePath());
        assertThat(stored).startsWith(tempDir);
        assertThat(stored.getFileName().toString()).matches("[0-9a-f]{32}\\.txt");
        assertThat(Files.readString(stored, StandardCharsets.UTF_8)).isEqualTo("支持七天无理由退款");

        ArgumentCaptor<KbDocument> captor = ArgumentCaptor.forClass(KbDocument.class);
        verify(documentMapper).insert(captor.capture());
        KbDocument inserted = captor.getValue();
        assertThat(inserted.getStatus()).isEqualTo("PENDING");
        assertThat(inserted.getChunkCount()).isZero();
        assertThat(inserted.getShopId()).isEqualTo(5L);
        assertThat(inserted.getFilePath()).isEqualTo(response.filePath());
    }

    @Test
    void uploadShouldRejectUnsupportedExtension() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "payload.exe", "application/octet-stream", new byte[]{1, 2, 3});

        assertThatThrownBy(() -> documentService.upload(USER_ID, file))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("仅支持 pdf/docx/md/txt");

        verifyNoInteractions(documentMapper);
    }

    @Test
    void uploadShouldRejectFileLargerThan20Mb() {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getOriginalFilename()).thenReturn("big.pdf");
        when(file.getSize()).thenReturn(KbDocumentService.MAX_FILE_SIZE + 1);

        assertThatThrownBy(() -> documentService.upload(USER_ID, file))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("20MB");

        verifyNoInteractions(documentMapper);
        assertThat(storedFileCount()).isZero();
    }

    @Test
    void uploadShouldRejectMissingLoginUserBeforeTouchingFile() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "a.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> documentService.upload(null, file))
                .isInstanceOfSatisfying(BizException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));

        // 未登录时不应产生任何落盘或数据库副作用。
        assertThat(storedFileCount()).isZero();
        verifyNoInteractions(documentMapper);
    }

    @Test
    void uploadShouldUseUnboundShopWhenShopIdMissingAndCustomDocTypeWhenGiven() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "policy.md", "text/markdown", "# 政策".getBytes(StandardCharsets.UTF_8));
        when(documentMapper.insert(any(KbDocument.class))).thenReturn(1);

        DocumentResponse response = documentService.upload(USER_ID, null, file, "店铺政策", "policy");

        assertThat(response.shopId()).isEqualTo(KbDocumentService.UNBOUND_SHOP_ID);
        assertThat(response.docType()).isEqualTo("POLICY");
        assertThat(response.title()).isEqualTo("店铺政策");
    }

    @Test
    void uploadShouldFallbackContentTypeWhenMultipartProvidesNone() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "readme.md", null, "# hi".getBytes(StandardCharsets.UTF_8));
        when(documentMapper.insert(any(KbDocument.class))).thenReturn(1);

        DocumentResponse response = documentService.upload(USER_ID, file);

        assertThat(response.contentType()).isEqualTo("text/markdown");
    }

    @Test
    void uploadShouldDeleteStoredFileWhenInsertFails() throws IOException {
        MockMultipartFile file = new MockMultipartFile(
                "file", "faq.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        when(documentMapper.insert(any(KbDocument.class))).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> documentService.upload(USER_ID, file))
                .isInstanceOfSatisfying(BizException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INTERNAL);
                    assertThat(exception.getMessage()).contains("文档记录保存失败");
                });

        assertThat(storedFileCount()).isZero();
    }

    @Test
    void uploadShouldTruncateOverlongTitleTo200Characters() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "faq.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8));
        when(documentMapper.insert(any(KbDocument.class))).thenReturn(1);
        String longTitle = "标".repeat(260);

        DocumentResponse response = documentService.upload(USER_ID, null, file, longTitle, null);

        assertThat(response.title()).hasSize(200);
    }

    @Test
    void uploadShouldRejectEmptyFile() {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(true);

        assertThatThrownBy(() -> documentService.upload(USER_ID, file))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("请上传文件");

        verify(documentMapper, never()).insert(any(KbDocument.class));
        assertThat(storedFileCount()).isZero();
    }

    private long storedFileCount() {
        if (!Files.isDirectory(tempDir)) {
            return 0;
        }
        try (Stream<Path> paths = Files.list(tempDir)) {
            List<Path> files = paths.toList();
            return files.size();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
