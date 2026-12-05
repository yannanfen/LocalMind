package com.localmind.ai.kb.pipeline;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.localmind.ai.config.AiAsyncConfig;
import com.localmind.ai.kb.chunk.EstimateTokenCounter;
import com.localmind.ai.kb.chunk.TokenChunker;
import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.ai.kb.index.EmbeddingClient;
import com.localmind.ai.kb.index.KbIndexService;
import com.localmind.ai.kb.mapper.KbChunkMapper;
import com.localmind.ai.kb.mapper.KbDocumentMapper;
import com.localmind.ai.kb.parser.DocumentParser;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.annotation.Async;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AI-10：{@link DocumentPipeline} 状态机、父/子分块落库与索引写入。
 *
 * <p>解析器、切块器、计数器都用真实实现，只 mock 数据库 Mapper 与外部依赖（embedding/索引），
 * 这样「解析 → 切块 → 落库 → 向量化 → 建索引」的编排逻辑本身不会被 mock 掉。
 */
@ExtendWith(MockitoExtension.class)
class DocumentPipelineTest {

    private static final Long DOC_ID = 42L;

    private static final Long SHOP_ID = 9L;

    private static final Long OWNER_ID = 7L;

    /** 第一个写入的分块行 id；父块占用它，子块依次 +1。 */
    private static final Long FIRST_ROW_ID = 100L;

    /** 700 个汉字：1 个父块（700 token）+ 3 个子块（300/300/190）。 */
    private static final String TEXT = "中".repeat(700);

    @TempDir
    Path tempDir;

    @org.junit.jupiter.api.BeforeAll
    static void initMybatisPlusTableInfo() {
        // LambdaQueryWrapper/条件构造器渲染 SQL 依赖列缓存，纯 Mockito 单测手动初始化
        org.apache.ibatis.builder.MapperBuilderAssistant assistant =
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                assistant, com.localmind.ai.kb.entity.KbDocument.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                assistant, com.localmind.ai.kb.entity.KbChunk.class);
    }

    @Mock
    private KbDocumentMapper documentMapper;

    @Mock
    private KbChunkMapper chunkMapper;

    @Mock
    private EmbeddingClient embeddingClient;

    @Mock
    private KbIndexService indexService;

    private DocumentPipeline pipeline;

    @BeforeEach
    void setUp() {
        pipeline = new DocumentPipeline(documentMapper, chunkMapper, new DocumentParser(),
                new TokenChunker(String::length), new EstimateTokenCounter(), embeddingClient, indexService);
    }

    @Test
    void processShouldRunFullPipelineAndMarkReady() throws IOException {
        KbDocument document = givenDocument(writeText("faq.txt", TEXT), DocumentPipeline.STATUS_PENDING);
        List<String> statuses = recordStatusUpdates();
        stubChunkInsert();
        stubEmbedding();

        pipeline.process(DOC_ID);

        // 状态机完整走一遍，最终 READY 且清空 error_msg、chunkCount 为子块数
        assertThat(statuses).containsExactly(
                DocumentPipeline.STATUS_PARSING, DocumentPipeline.STATUS_INDEXING, DocumentPipeline.STATUS_READY);
        assertThat(document.getStatus()).isEqualTo(DocumentPipeline.STATUS_READY);
        assertThat(document.getErrorMsg()).isNull();
        assertThat(document.getChunkCount()).isEqualTo(3);

        // 旧分块与旧索引先清理（新文档也执行一次，保证 reindex 幂等）
        verify(chunkMapper).delete(any());
        verify(indexService).deleteByDocumentId(DOC_ID);

        // 只向量化子块：3 个子块、3 个向量、一次 index 调用
        verify(embeddingClient).embed(anyList());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<KbChunk>> indexedCaptor = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<float[]>> vectorCaptor = ArgumentCaptor.forClass(List.class);
        verify(indexService).index(eq(document), indexedCaptor.capture(), vectorCaptor.capture());
        assertThat(indexedCaptor.getValue()).hasSize(3);
        assertThat(vectorCaptor.getValue()).hasSize(3);
    }

    @Test
    void processShouldPersistParentRowsAndChildrenLinkingToThem() throws IOException {
        givenDocument(writeText("faq.txt", TEXT), DocumentPipeline.STATUS_PENDING);
        recordStatusUpdates();
        stubChunkInsert();
        stubEmbedding();

        pipeline.process(DOC_ID);

        ArgumentCaptor<KbChunk> inserted = ArgumentCaptor.forClass(KbChunk.class);
        verify(chunkMapper, times(4)).insert(inserted.capture());
        List<KbChunk> rows = inserted.getAllValues();

        KbChunk parent = rows.get(0);
        assertThat(parent.getDocumentId()).isEqualTo(DOC_ID);
        assertThat(parent.getShopId()).isEqualTo(SHOP_ID);
        assertThat(parent.getParentId()).isNull();
        assertThat(parent.getChunkIndex()).isZero();
        assertThat(parent.getContent()).isEqualTo(TEXT);
        assertThat(parent.getTokenCount()).isEqualTo(700);
        assertThat(parent.getVisibility()).isEqualTo(DocumentPipeline.VISIBILITY_PUBLIC);

        List<KbChunk> children = rows.subList(1, 4);
        assertThat(children).extracting(KbChunk::getChunkIndex).containsExactly(1, 2, 3);
        assertThat(children).allSatisfy(child -> {
            // 子块的 parent_id 指向父块行 id，chunk_index 全局递增
            assertThat(child.getParentId()).isEqualTo(FIRST_ROW_ID);
            assertThat(child.getVisibility()).isEqualTo(DocumentPipeline.VISIBILITY_PUBLIC);
            assertThat(child.getTokenCount()).isBetween(1, TokenChunker.CHILD_TOKENS);
            assertThat(child.getContent()).isNotEqualTo(TEXT);
        });
        assertThat(children).extracting(child -> child.getContent().length())
                .containsExactly(300, 300, 190);

        // 交给索引的分块用父块正文，与库里的子块正文互不污染
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<KbChunk>> indexedCaptor = ArgumentCaptor.forClass(List.class);
        verify(indexService).index(any(KbDocument.class), indexedCaptor.capture(), anyList());
        assertThat(indexedCaptor.getValue()).extracting(KbChunk::getContent)
                .allSatisfy(content -> assertThat(content).isEqualTo(TEXT));
        assertThat(indexedCaptor.getValue()).extracting(KbChunk::getChunkIndex).containsExactly(1, 2, 3);
    }

    @Test
    void processShouldMarkFailedAndRecordErrorWhenParserRejectsExtension() throws IOException {
        KbDocument document = givenDocument(writeText("faq.csv", "a,b"), DocumentPipeline.STATUS_PENDING);
        recordStatusUpdates();

        pipeline.process(DOC_ID);

        assertThat(document.getStatus()).isEqualTo(DocumentPipeline.STATUS_FAILED);
        assertThat(document.getErrorMsg()).contains("不支持的文件类型").contains("csv");
        // 解析失败不写分块、不向量化、不动索引
        verify(chunkMapper, never()).insert(any(KbChunk.class));
        verifyNoInteractions(embeddingClient, indexService);
    }

    @Test
    void processShouldMarkFailedWhenStoredFileIsGone() {
        Path missing = tempDir.resolve("missing.txt");
        KbDocument document = givenDocument(missing, DocumentPipeline.STATUS_PENDING);
        recordStatusUpdates();

        pipeline.process(DOC_ID);

        assertThat(document.getStatus()).isEqualTo(DocumentPipeline.STATUS_FAILED);
        assertThat(document.getErrorMsg()).startsWith("读取文档文件失败");
        verifyNoInteractions(chunkMapper, embeddingClient, indexService);
    }

    @Test
    void processShouldThrowNotFoundWhenDocumentRowMissing() {
        when(documentMapper.selectById(DOC_ID)).thenReturn(null);

        Throwable thrown = catchThrowable(() -> pipeline.process(DOC_ID));

        assertThat(thrown).isInstanceOf(BizException.class).hasMessage("文档不存在");
        assertThat(((BizException) thrown).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        verify(documentMapper, never()).updateById(any(KbDocument.class));
        verifyNoInteractions(chunkMapper, embeddingClient, indexService);
    }

    @Test
    void processShouldDeleteOldChunksAndIndexBeforeRebuilding() throws IOException {
        KbDocument document = givenDocument(writeText("faq.txt", TEXT), DocumentPipeline.STATUS_READY);
        document.setChunkCount(4);
        recordStatusUpdates();
        stubChunkInsert();
        stubEmbedding();

        pipeline.process(DOC_ID);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Wrapper<KbChunk>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        InOrder inOrder = inOrder(chunkMapper, indexService, embeddingClient);
        inOrder.verify(chunkMapper).delete(wrapperCaptor.capture());
        inOrder.verify(indexService).deleteByDocumentId(DOC_ID);
        inOrder.verify(embeddingClient).embed(anyList());

        // 清理按 documentId 精确定位，不会误删其它文档的分块
        assertThat(wrapperCaptor.getValue().getSqlSegment().toLowerCase()).contains("document_id");
        @SuppressWarnings("unchecked")
        com.baomidou.mybatisplus.core.conditions.AbstractWrapper<KbChunk, ?, ?> abstractWrapper =
                (com.baomidou.mybatisplus.core.conditions.AbstractWrapper<KbChunk, ?, ?>) wrapperCaptor.getValue();
        assertThat(abstractWrapper.getParamNameValuePairs().values()).contains(DOC_ID);
        assertThat(document.getChunkCount()).isEqualTo(3);
    }

    @Test
    void processShouldTruncateLongErrorMessageToColumnWidth() throws IOException {
        Path file = writeText("faq.txt", TEXT);
        DocumentParser failingParser = mock(DocumentParser.class);
        String longMessage = "文档解析失败：".concat("x".repeat(600));
        when(failingParser.parse(any(InputStream.class), anyString()))
                .thenThrow(new BizException(ErrorCode.INTERNAL, longMessage));
        DocumentPipeline failingPipeline = new DocumentPipeline(documentMapper, chunkMapper, failingParser,
                new TokenChunker(String::length), new EstimateTokenCounter(), embeddingClient, indexService);
        KbDocument document = givenDocument(file, DocumentPipeline.STATUS_PENDING);
        recordStatusUpdates();

        failingPipeline.process(DOC_ID);

        assertThat(document.getStatus()).isEqualTo(DocumentPipeline.STATUS_FAILED);
        assertThat(document.getErrorMsg()).hasSize(DocumentPipeline.MAX_ERROR_MESSAGE_LENGTH);
        assertThat(document.getErrorMsg()).startsWith("文档解析失败：");
    }

    @Test
    void processAsyncShouldBeAnnotatedWithKbExecutorAndDelegateToProcess() throws Exception {
        Async async = DocumentPipeline.class.getMethod("processAsync", Long.class).getAnnotation(Async.class);

        assertThat(async).isNotNull();
        assertThat(async.value()).contains(AiAsyncConfig.KB_EXECUTOR);

        // 没有 Spring 代理时 processAsync 直接同步执行（上传/重建接口就是靠代理变成异步的）
        KbDocument document = givenDocument(writeText("faq.txt", TEXT), DocumentPipeline.STATUS_PENDING);
        recordStatusUpdates();
        stubChunkInsert();
        stubEmbedding();

        pipeline.processAsync(DOC_ID);

        assertThat(document.getStatus()).isEqualTo(DocumentPipeline.STATUS_READY);
        assertThat(document.getChunkCount()).isEqualTo(3);
    }

    /* ---------------- helpers ---------------- */

    private KbDocument givenDocument(Path file, String status) {
        KbDocument document = document(file == null ? null : file.toString(), status);
        when(documentMapper.selectById(DOC_ID)).thenReturn(document);
        return document;
    }

    private static KbDocument document(String filePath, String status) {
        KbDocument document = new KbDocument();
        document.setId(DOC_ID);
        document.setShopId(SHOP_ID);
        document.setDocType("FAQ");
        document.setTitle("faq");
        document.setFilePath(filePath);
        document.setSize(1L);
        document.setContentType("text/plain");
        document.setOwnerId(OWNER_ID);
        document.setStatus(status);
        document.setChunkCount(0);
        return document;
    }

    /** 回调式记录每次 updateById 时的状态，避免捕获同一个可变实体导致断言失真。 */
    private List<String> recordStatusUpdates() {
        List<String> statuses = new ArrayList<>();
        when(documentMapper.updateById(any(KbDocument.class))).thenAnswer(invocation -> {
            statuses.add(invocation.<KbDocument>getArgument(0).getStatus());
            return 1;
        });
        return statuses;
    }

    private void stubChunkInsert() {
        AtomicLong sequence = new AtomicLong(FIRST_ROW_ID);
        when(chunkMapper.insert(any(KbChunk.class))).thenAnswer(invocation -> {
            KbChunk chunk = invocation.getArgument(0);
            chunk.setId(sequence.getAndIncrement());
            return 1;
        });
    }

    private void stubEmbedding() {
        when(embeddingClient.embed(anyList())).thenAnswer(invocation -> {
            List<String> texts = invocation.getArgument(0);
            return texts.stream().map(text -> new float[]{text.length()}).toList();
        });
    }

    private Path writeText(String filename, String content) throws IOException {
        Path file = tempDir.resolve(filename);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }
}
