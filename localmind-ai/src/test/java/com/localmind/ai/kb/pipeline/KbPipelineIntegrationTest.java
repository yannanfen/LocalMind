package com.localmind.ai.kb.pipeline;

import com.localmind.ai.chat.PromptBuilder;
import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.chunk.EstimateTokenCounter;
import com.localmind.ai.kb.chunk.TokenChunker;
import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.ai.kb.index.HashEmbeddingClient;
import com.localmind.ai.kb.index.MemoryKbIndexService;
import com.localmind.ai.kb.mapper.KbChunkMapper;
import com.localmind.ai.kb.mapper.KbDocumentMapper;
import com.localmind.ai.kb.parser.DocumentParser;
import com.localmind.ai.kb.retrieval.MemoryBm25Searcher;
import com.localmind.ai.kb.retrieval.MemoryKnnSearcher;
import com.localmind.ai.kb.retrieval.RrfFuser;
import com.localmind.ai.kb.retrieval.ScoredChunk;
import com.localmind.ai.rag.AnswerGuard;
import com.localmind.ai.rag.Citation;
import com.localmind.ai.rag.CitationService;
import com.localmind.ai.rag.RetrievalResult;
import com.localmind.ai.rag.RetrieverService;
import com.localmind.ai.rag.WebSearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * VR-06/VR-07/VR-08 端到端集成测试（纯内存，不连 MySQL、不连 ES、不调用任何外部 API）。
 *
 * <p>被测链路：上传文本落盘 → {@link DocumentPipeline} 解析/切块/落库（Mapper 用 Mockito）→
 * {@link HashEmbeddingClient} 生成确定性向量 → {@link MemoryKbIndexService} 建索引 →
 * {@link MemoryBm25Searcher} + {@link MemoryKnnSearcher} 两路召回 → {@link RrfFuser} 融合 →
 * {@link CitationService} 生成引用 → {@link PromptBuilder} 编号注入。
 */
@ExtendWith(MockitoExtension.class)
class KbPipelineIntegrationTest {

    private static final Long DOC_ID = 42L;

    private static final Long SHOP_ID = 9L;

    private static final Long OWNER_ID = 7L;

    private static final Long FIRST_ROW_ID = 100L;

    /** 含关键词「退款」的 700 字左右正文，会被切成多个子块。 */
    private static final String TEXT = "退款规定：支持七天无理由退款，退款将在 3 个工作日内原路退回。" + "中".repeat(660);

    /** 与正文没有任何共同二元组的查询：两路都该落空。 */
    private static final String UNRELATED_QUERY = "停车位怎么收费";

    @TempDir
    Path tempDir;

    @org.junit.jupiter.api.BeforeAll
    static void initMybatisPlusTableInfo() {
        // LambdaQueryWrapper 渲染 SQL 依赖列缓存，纯 Mockito 测试需手动初始化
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
    private WebSearchService webSearchService;

    private MemoryKbIndexService indexService;

    private MemoryBm25Searcher bm25Searcher;

    private MemoryKnnSearcher knnSearcher;

    private DocumentPipeline pipeline;

    private KbDocument document;

    @BeforeEach
    void setUp() {
        indexService = new MemoryKbIndexService();
        HashEmbeddingClient embeddingClient = new HashEmbeddingClient(HashEmbeddingClient.DEFAULT_DIMENSION);
        pipeline = new DocumentPipeline(documentMapper, chunkMapper, new DocumentParser(),
                new TokenChunker(String::length), new EstimateTokenCounter(), embeddingClient, indexService);
        bm25Searcher = new MemoryBm25Searcher(indexService);
        knnSearcher = new MemoryKnnSearcher(indexService, embeddingClient);
    }

    @Test
    void shouldUploadSplitIndexAndRetrieveKeywordChunkWithAlignedCitations() throws IOException {
        AiProperties properties = new AiProperties();
        uploadAndIndex();

        assertThat(document.getStatus()).isEqualTo(DocumentPipeline.STATUS_READY);
        assertThat(document.getChunkCount()).isPositive();

        RetrievalResult result = retriever(properties).retrieve(SHOP_ID, "退款规定");

        // 命中：memory 模式下 BM25 关键词路把含「退款」的 chunk 召回，不再恒拒答
        assertThat(result.refused()).isFalse();
        assertThat(result.refusalReason()).isNull();
        assertThat(result.chunks()).isNotEmpty();
        assertThat(result.chunks()).allSatisfy(chunk -> {
            assertThat(chunk.content()).contains("退款");
            assertThat(chunk.source()).isEqualTo(ScoredChunk.SOURCE_RRF);
            assertThat(chunk.shopId()).isEqualTo(SHOP_ID);
        });

        // 引用：按分数降序、编号从 1 开始，snippet 截断到 120 字以内
        List<Citation> citations = result.citations();
        assertThat(citations).isNotEmpty();
        assertThat(citations).allSatisfy(citation -> {
            assertThat(citation.snippet()).contains("退款");
            assertThat(citation.snippet().length()).isLessThanOrEqualTo(121);
            assertThat(citation.title()).isEqualTo("文档 " + citation.docId());
            assertThat(citation.source()).isEqualTo(ScoredChunk.SOURCE_RRF);
            assertThat(citation.score()).isPositive();
        });

        // VR-07：引用第 n 条就是提示词里的 [n]
        String prompt = new PromptBuilder(properties).userPrompt("退款规定", result.chunks());
        for (int i = 0; i < citations.size(); i++) {
            assertThat(prompt)
                    .as("引用第 %d 条应与提示词 [%d] 对齐", i + 1, i + 1)
                    .contains("[" + (i + 1) + "] <doc id=\"" + citations.get(i).chunkId() + "\"");
        }
        verifyNoInteractions(webSearchService);
    }

    @Test
    void shouldExposeKnnHitsOnceThresholdIsRelaxed() throws IOException {
        AiProperties properties = new AiProperties();
        // hash 向量没有语义，默认 0.65 阈值下 KNN 一定被过滤；放宽后应能走通 KNN 路
        properties.getRetrieval().setMinScore(0.0);
        uploadAndIndex();

        List<ScoredChunk> knnHits = knnSearcher.search(SHOP_ID, "退款规定", 5);
        assertThat(knnHits).isNotEmpty();
        assertThat(knnHits).allSatisfy(hit -> assertThat(hit.source()).isEqualTo(ScoredChunk.SOURCE_KNN));

        RetrievalResult result = retriever(properties).retrieve(SHOP_ID, "退款规定");

        assertThat(result.refused()).isFalse();
        assertThat(result.chunks()).isNotEmpty().hasSizeLessThanOrEqualTo(properties.getRetrieval().getTopK());
        // 两路都参与融合：RRF 分数比单路的 1/(60+1) 更高
        assertThat(result.chunks().get(0).score()).isGreaterThan(1.0 / (RrfFuser.DEFAULT_K + 1));
    }

    @Test
    void shouldRefuseWithLowConfidenceWhenOnlySubThresholdVectorsExist() throws IOException {
        AiProperties properties = new AiProperties();
        uploadAndIndex();

        RetrievalResult result = retriever(properties).retrieve(SHOP_ID, UNRELATED_QUERY);

        // KNN 有候选但全部低于 min-score，BM25 也没命中 → 低置信拒答
        assertThat(result.refused()).isTrue();
        assertThat(result.refusalReason()).isEqualTo(AnswerGuard.REASON_LOW_CONFIDENCE);
        assertThat(result.chunks()).isEmpty();
        assertThat(result.citations()).isEmpty();
        verifyNoInteractions(webSearchService);
    }

    @Test
    void shouldRefuseWithNoEvidenceWhenShopHasNoIndexedChunks() throws IOException {
        AiProperties properties = new AiProperties();
        uploadAndIndex();

        RetrievalResult result = retriever(properties).retrieve(999L, "退款规定");

        assertThat(result.refused()).isTrue();
        assertThat(result.refusalReason()).isEqualTo(AnswerGuard.REASON_NO_EVIDENCE);
        assertThat(result.chunks()).isEmpty();
    }

    /* ---------------- helpers ---------------- */

    private RetrieverService retriever(AiProperties properties) {
        return new RetrieverService(bm25Searcher, knnSearcher, new RrfFuser(), new CitationService(),
                new AnswerGuard(), webSearchService, properties, Runnable::run);
    }

    private void uploadAndIndex() throws IOException {
        Path file = tempDir.resolve("faq.txt");
        Files.writeString(file, TEXT, StandardCharsets.UTF_8);
        document = new KbDocument();
        document.setId(DOC_ID);
        document.setShopId(SHOP_ID);
        document.setDocType("FAQ");
        document.setTitle("faq");
        document.setFilePath(file.toString());
        document.setSize((long) TEXT.length());
        document.setContentType("text/plain");
        document.setOwnerId(OWNER_ID);
        document.setStatus(DocumentPipeline.STATUS_PENDING);
        document.setChunkCount(0);
        when(documentMapper.selectById(DOC_ID)).thenReturn(document);
        when(documentMapper.updateById(any(KbDocument.class))).thenReturn(1);
        AtomicLong sequence = new AtomicLong(FIRST_ROW_ID);
        when(chunkMapper.insert(any(KbChunk.class))).thenAnswer(invocation -> {
            KbChunk chunk = invocation.getArgument(0);
            chunk.setId(sequence.getAndIncrement());
            return 1;
        });

        pipeline.process(DOC_ID);
    }
}
