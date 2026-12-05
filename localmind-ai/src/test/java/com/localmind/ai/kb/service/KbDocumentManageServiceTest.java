package com.localmind.ai.kb.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.ai.kb.index.KbIndexService;
import com.localmind.ai.kb.mapper.KbChunkMapper;
import com.localmind.ai.kb.mapper.KbDocumentMapper;
import com.localmind.ai.kb.pipeline.DocumentPipeline;
import com.localmind.ai.kb.storage.KbFileStorage;
import com.localmind.common.api.PageResult;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AI-11：{@link KbDocumentManageService} 的列表过滤、归属校验、删除顺序与重建索引。
 *
 * <p>{@code DocumentPipeline} 与 {@code KbDocumentService} 均被 mock：本类只验证编排与校验规则，
 * 流水线自身的逻辑由 {@code DocumentPipelineTest} 覆盖。
 */
@ExtendWith(MockitoExtension.class)
class KbDocumentManageServiceTest {

    private static final Long USER_ID = 7L;

    private static final Long OTHER_USER_ID = 8L;

    private static final Long DOC_ID = 42L;

    private static final String FILE_PATH = "/data/kb/faq.txt";

    @BeforeAll
    static void initMybatisPlusTableInfo() {
        // LambdaQueryWrapper 渲染 SQL 段依赖 MyBatis-Plus 列缓存，纯 Mockito 单测手动初始化
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, KbDocument.class);
        TableInfoHelper.initTableInfo(assistant, KbChunk.class);
    }

    @TempDir
    Path tempDir;

    @Mock
    private KbDocumentService documentService;

    @Mock
    private KbDocumentMapper documentMapper;

    @Mock
    private KbChunkMapper chunkMapper;

    @Mock
    private KbFileStorage fileStorage;

    @Mock
    private KbIndexService indexService;

    @Mock
    private DocumentPipeline documentPipeline;

    @InjectMocks
    private KbDocumentManageService manageService;

    /* ---------------- 列表 ---------------- */

    @Test
    void listShouldFilterByOwnerAndOrderByIdDesc() {
        stubSelectPage(document(2L, USER_ID, DocumentPipeline.STATUS_READY, 4),
                document(1L, USER_ID, DocumentPipeline.STATUS_PENDING, 0));

        PageResult<DocumentResponse> result = manageService.listDocuments(USER_ID, 1, 10, null);

        assertThat(result.total()).isEqualTo(2);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.size()).isEqualTo(10);
        assertThat(result.records()).extracting(DocumentResponse::id).containsExactly(2L, 1L);
        assertThat(result.records()).extracting(DocumentResponse::ownerId).containsOnly(USER_ID);
        assertThat(result.records()).extracting(DocumentResponse::chunkCount).containsExactly(4, 0);

        LambdaQueryWrapper<KbDocument> query = captureQuery();
        String sql = query.getSqlSegment().toLowerCase();
        assertThat(sql).contains("owner_id", "order by id desc");
        assertThat(sql).doesNotContain("status =");
        assertThat(query.getParamNameValuePairs().values()).contains(USER_ID);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listShouldClampPageSizeToMaximumAndNormalizeStatus() {
        stubSelectPage(document(2L, USER_ID, DocumentPipeline.STATUS_READY, 4));

        manageService.listDocuments(USER_ID, 0, 1000, " ready ");

        ArgumentCaptor<Page<KbDocument>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(documentMapper).selectPage(pageCaptor.capture(), any());
        assertThat(pageCaptor.getValue().getCurrent()).isEqualTo(1);
        assertThat(pageCaptor.getValue().getSize()).isEqualTo(KbDocumentManageService.MAX_PAGE_SIZE);

        LambdaQueryWrapper<KbDocument> query = captureQuery();
        assertThat(query.getSqlSegment().toLowerCase()).contains("status =");
        Map<String, Object> params = query.getParamNameValuePairs();
        assertThat(params.values()).contains(USER_ID, DocumentPipeline.STATUS_READY);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listShouldFallBackToDefaultSizeWhenNonPositive() {
        stubSelectPage();

        manageService.listDocuments(USER_ID, 1, 0, null);

        ArgumentCaptor<Page<KbDocument>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        verify(documentMapper).selectPage(pageCaptor.capture(), any());
        assertThat(pageCaptor.getValue().getSize()).isEqualTo(20);
    }

    @Test
    void listShouldIgnoreBlankStatusFilter() {
        stubSelectPage();

        manageService.listDocuments(USER_ID, 1, 10, "   ");

        LambdaQueryWrapper<KbDocument> query = captureQuery();
        assertThat(query.getSqlSegment().toLowerCase()).doesNotContain("status =");
        assertThat(query.getParamNameValuePairs().values()).containsExactly(USER_ID);
    }

    /* ---------------- 删除 ---------------- */

    @Test
    void deleteShouldCleanupChunksIndexFileAndRowInOrder() {
        when(documentMapper.selectById(DOC_ID)).thenReturn(document(DOC_ID, USER_ID, DocumentPipeline.STATUS_READY, 4));

        manageService.deleteDocument(DOC_ID, USER_ID);

        // 先删依赖、最后删主记录：中途失败重试仍能按 documentId 清理干净
        InOrder inOrder = inOrder(chunkMapper, indexService, fileStorage, documentMapper);
        inOrder.verify(chunkMapper).delete(any());
        inOrder.verify(indexService).deleteByDocumentId(DOC_ID);
        inOrder.verify(fileStorage).deleteQuietly(FILE_PATH);
        inOrder.verify(documentMapper).deleteById(DOC_ID);
        verify(documentPipeline, never()).processAsync(any());
    }

    @Test
    void deleteShouldRejectOtherOwner() {
        when(documentMapper.selectById(DOC_ID)).thenReturn(document(DOC_ID, OTHER_USER_ID, DocumentPipeline.STATUS_READY, 4));

        Throwable thrown = catchThrowable(() -> manageService.deleteDocument(DOC_ID, USER_ID));

        assertThat(thrown).isInstanceOf(BizException.class).hasMessage("无权操作该文档");
        assertThat(((BizException) thrown).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
        // 非本人文档不碰任何依赖
        verifyNoInteractions(chunkMapper, indexService, fileStorage, documentPipeline);
        verify(documentMapper, never()).deleteById(DOC_ID);
    }

    @Test
    void deleteShouldThrowNotFoundWhenDocumentMissing() {
        when(documentMapper.selectById(DOC_ID)).thenReturn(null);

        Throwable thrown = catchThrowable(() -> manageService.deleteDocument(DOC_ID, USER_ID));

        assertThat(thrown).isInstanceOf(BizException.class).hasMessage("文档不存在");
        assertThat(((BizException) thrown).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        verifyNoInteractions(chunkMapper, indexService, fileStorage, documentPipeline);
    }

    /* ---------------- 重建索引 ---------------- */

    @Test
    void reindexShouldResetStatusAndDispatchAsyncPipeline() throws IOException {
        Path file = Files.writeString(tempDir.resolve("faq.txt"), "hello", StandardCharsets.UTF_8);
        KbDocument document = document(DOC_ID, USER_ID, DocumentPipeline.STATUS_READY, 4);
        document.setFilePath(file.toString());
        document.setErrorMsg("上次失败");
        when(documentMapper.selectById(DOC_ID)).thenReturn(document);

        manageService.reindex(DOC_ID, USER_ID);

        // 同步置 PENDING 并清空旧错误，真正的解析交给异步流水线
        assertThat(document.getStatus()).isEqualTo(DocumentPipeline.STATUS_PENDING);
        assertThat(document.getErrorMsg()).isNull();
        verify(documentMapper).updateById(document);
        verify(documentPipeline).processAsync(DOC_ID);
        verifyNoInteractions(chunkMapper, indexService, fileStorage);
    }

    @Test
    void reindexShouldRejectMissingFile() {
        KbDocument document = document(DOC_ID, USER_ID, DocumentPipeline.STATUS_FAILED, 0);
        document.setFilePath(tempDir.resolve("gone.txt").toString());
        when(documentMapper.selectById(DOC_ID)).thenReturn(document);

        Throwable thrown = catchThrowable(() -> manageService.reindex(DOC_ID, USER_ID));

        assertThat(thrown).isInstanceOf(BizException.class).hasMessage("文档文件不存在，无法重建索引");
        assertThat(((BizException) thrown).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        verify(documentMapper, never()).updateById(any(KbDocument.class));
        verifyNoInteractions(documentPipeline);
    }

    @Test
    void reindexShouldRejectOtherOwner() throws IOException {
        Path file = Files.writeString(tempDir.resolve("faq.txt"), "hello", StandardCharsets.UTF_8);
        KbDocument document = document(DOC_ID, OTHER_USER_ID, DocumentPipeline.STATUS_READY, 4);
        document.setFilePath(file.toString());
        when(documentMapper.selectById(DOC_ID)).thenReturn(document);

        Throwable thrown = catchThrowable(() -> manageService.reindex(DOC_ID, USER_ID));

        assertThat(thrown).isInstanceOf(BizException.class).hasMessage("无权操作该文档");
        assertThat(((BizException) thrown).getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);
        verify(documentMapper, never()).updateById(any(KbDocument.class));
        verifyNoInteractions(documentPipeline);
    }

    /* ---------------- 上传后处理 ---------------- */

    @Test
    void uploadAndProcessShouldDelegateToDocumentService() {
        MultipartFile file = new MockMultipartFile(
                "file", "faq.txt", "text/plain", "hi".getBytes(StandardCharsets.UTF_8));
        DocumentResponse response = new DocumentResponse(
                DOC_ID, 0L, "FAQ", "faq", FILE_PATH, "PENDING", null, 0, 2L, "text/plain", USER_ID);
        when(documentService.uploadAndProcess(USER_ID, file)).thenReturn(response);

        DocumentResponse result = manageService.uploadAndProcess(USER_ID, file);

        assertThat(result).isSameAs(response);
        // 触发异步的职责在 KbDocumentService.uploadAndProcess 内，本类只转发
        verify(documentPipeline, never()).processAsync(any());
    }

    /* ---------------- helpers ---------------- */

    private void stubSelectPage(KbDocument... records) {
        when(documentMapper.selectPage(any(Page.class), any())).thenAnswer(invocation -> {
            Page<KbDocument> pager = invocation.getArgument(0);
            pager.setRecords(List.of(records));
            pager.setTotal(records.length);
            return pager;
        });
    }

    @SuppressWarnings("unchecked")
    private LambdaQueryWrapper<KbDocument> captureQuery() {
        ArgumentCaptor<LambdaQueryWrapper<KbDocument>> queryCaptor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(documentMapper).selectPage(any(Page.class), queryCaptor.capture());
        return queryCaptor.getValue();
    }

    private static KbDocument document(Long id, Long ownerId, String status, int chunkCount) {
        KbDocument document = new KbDocument();
        document.setId(id);
        document.setShopId(9L);
        document.setDocType("FAQ");
        document.setTitle("faq");
        document.setFilePath(FILE_PATH);
        document.setSize(5L);
        document.setContentType("text/plain");
        document.setOwnerId(ownerId);
        document.setStatus(status);
        document.setChunkCount(chunkCount);
        return document;
    }
}
