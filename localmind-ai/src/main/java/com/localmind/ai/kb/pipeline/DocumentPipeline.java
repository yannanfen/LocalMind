package com.localmind.ai.kb.pipeline;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.localmind.ai.config.AiAsyncConfig;
import com.localmind.ai.kb.chunk.Chunk;
import com.localmind.ai.kb.chunk.TokenChunker;
import com.localmind.ai.kb.chunk.TokenCounter;
import com.localmind.ai.kb.entity.KbChunk;
import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.ai.kb.index.EmbeddingClient;
import com.localmind.ai.kb.index.KbIndexService;
import com.localmind.ai.kb.mapper.KbChunkMapper;
import com.localmind.ai.kb.mapper.KbDocumentMapper;
import com.localmind.ai.kb.parser.DocumentParser;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 知识库文档处理流水线（AI-10）：解析 → 切块 → 入库 → 向量化 → 建索引。
 *
 * <p>状态机：{@code PENDING → PARSING → INDEXING → READY}，任一步抛出
 * {@link RuntimeException} 都会把文档置为 {@code FAILED} 并写入 {@code error_msg}
 * （超过 500 字符按列宽截断）。失败只记录、不再向上抛，避免异步线程里出现无人消费的异常；
 * 唯一对外抛出的是「文档行不存在」的 {@link ErrorCode#NOT_FOUND}，因为那是调用方传错了 ID。
 *
 * <p>幂等性（reindex）：解析成功后才删除旧 {@code kb_chunk} 行与旧向量索引，再写入新数据。
 * 这样解析失败时旧数据仍然可用；重复执行同一文档不会产生重复分块。
 *
 * <p>父子块约定：父块与子块都写入 {@code kb_chunk}，子块 {@code parent_id} 指向父块行 ID，
 * {@code chunk_index} 在整篇文档内从 0 全局递增（父块占一个序号，其后紧跟它的子块）。
 * 向量化与索引只针对子块；交给索引的 {@code content} 用父块全文（检索命中子块、回填父块上下文）。
 *
 * <p>注意：{@link KbIndexService} 的父块序号解析依赖父块出现在同一批次里，而本流水线按需求
 * 只把子块交给索引，因此索引层会把 {@code parentIndex} 退化为子块自身序号。
 */
@Service
public class DocumentPipeline {

    /** 文档状态：待处理（上传后的初始状态，reindex 也会重置到该状态）。 */
    public static final String STATUS_PENDING = "PENDING";

    /** 文档状态：解析中。 */
    public static final String STATUS_PARSING = "PARSING";

    /** 文档状态：索引中。 */
    public static final String STATUS_INDEXING = "INDEXING";

    /** 文档状态：可检索。 */
    public static final String STATUS_READY = "READY";

    /** 文档状态：处理失败。 */
    public static final String STATUS_FAILED = "FAILED";

    /** 分块可见性：公开。 */
    public static final String VISIBILITY_PUBLIC = "PUBLIC";

    /** {@code kb_document.error_msg} 列宽。 */
    public static final int MAX_ERROR_MESSAGE_LENGTH = 500;

    private static final Logger log = LoggerFactory.getLogger(DocumentPipeline.class);

    private final KbDocumentMapper documentMapper;

    private final KbChunkMapper chunkMapper;

    private final DocumentParser documentParser;

    private final TokenChunker tokenChunker;

    private final TokenCounter tokenCounter;

    private final EmbeddingClient embeddingClient;

    private final KbIndexService indexService;

    public DocumentPipeline(KbDocumentMapper documentMapper,
                            KbChunkMapper chunkMapper,
                            DocumentParser documentParser,
                            TokenChunker tokenChunker,
                            TokenCounter tokenCounter,
                            EmbeddingClient embeddingClient,
                            KbIndexService indexService) {
        this.documentMapper = documentMapper;
        this.chunkMapper = chunkMapper;
        this.documentParser = Objects.requireNonNull(documentParser, "documentParser 不能为空");
        this.tokenChunker = Objects.requireNonNull(tokenChunker, "tokenChunker 不能为空");
        this.tokenCounter = Objects.requireNonNull(tokenCounter, "tokenCounter 不能为空");
        this.embeddingClient = Objects.requireNonNull(embeddingClient, "embeddingClient 不能为空");
        this.indexService = Objects.requireNonNull(indexService, "indexService 不能为空");
    }

    /**
     * 同步处理一份文档。
     *
     * @param documentId 文档 ID
     * @throws BizException {@code NOT_FOUND}「文档不存在」——文档行不存在（其余失败只落库不抛出）
     */
    public void process(Long documentId) {
        KbDocument document = documentId == null ? null : documentMapper.selectById(documentId);
        if (document == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "文档不存在");
        }
        try {
            updateStatus(document, STATUS_PARSING);

            String text = readText(document);
            List<Chunk> chunks = tokenChunker.split(text);

            // 解析成功后再清理旧数据：解析失败时保留上一次可检索的分块与索引。
            deleteOldChunks(documentId);

            List<KbChunk> indexChunks = persistChunks(document, chunks);
            updateStatus(document, STATUS_INDEXING);

            indexChunks(document, chunks, indexChunks);

            document.setChunkCount(indexChunks.size());
            document.setErrorMsg(null);
            updateStatus(document, STATUS_READY);
            log.info("知识库文档处理完成：id={}, chunks={}", documentId, indexChunks.size());
        } catch (RuntimeException exception) {
            document.setStatus(STATUS_FAILED);
            document.setErrorMsg(truncate(message(exception), MAX_ERROR_MESSAGE_LENGTH));
            documentMapper.updateById(document);
            log.error("知识库文档处理失败：id={}", documentId, exception);
        }
    }

    /**
     * {@link #process(Long)} 的异步薄包装：上传/重建接口只负责把任务丢进线程池。
     *
     * <p>{@link Async} 通过 Spring 代理生效，必须由其它 Bean 调用；本类内部直接调用
     * {@code processAsync} 会退化为同步执行（单测即依赖这一行为）。
     */
    @Async(AiAsyncConfig.KB_EXECUTOR)
    public void processAsync(Long documentId) {
        process(documentId);
    }

    /** 读取文档原文；路径缺失/不可读统一转成 {@code INTERNAL}，由调用方落 FAILED。 */
    private String readText(KbDocument document) {
        if (!StringUtils.hasText(document.getFilePath())) {
            throw new BizException(ErrorCode.INTERNAL, "文档文件路径为空");
        }
        Path path;
        try {
            path = Path.of(document.getFilePath());
        } catch (InvalidPathException exception) {
            throw new BizException(ErrorCode.INTERNAL, "文档文件路径不合法：" + message(exception));
        }
        Path fileName = path.getFileName();
        String name = fileName == null ? document.getTitle() : fileName.toString();
        try (InputStream in = Files.newInputStream(path)) {
            return documentParser.parse(in, name);
        } catch (IOException exception) {
            throw new BizException(ErrorCode.INTERNAL, "读取文档文件失败：" + message(exception));
        }
    }

    /** 删除旧分块行与旧索引，保证 reindex 幂等（两者都只按 documentId 清理）。 */
    private void deleteOldChunks(Long documentId) {
        chunkMapper.delete(new LambdaQueryWrapper<KbChunk>().eq(KbChunk::getDocumentId, documentId));
        indexService.deleteByDocumentId(documentId);
    }

    /**
     * 按切块结果写入父块/子块行，并返回与 {@code chunks} 一一对应的索引视图。
     *
     * <p>索引视图是独立对象：数据库里存子块正文，索引里放父块正文，互不污染。
     */
    private List<KbChunk> persistChunks(KbDocument document, List<Chunk> chunks) {
        List<KbChunk> indexChunks = new ArrayList<>(chunks.size());
        int nextChunkIndex = 0;
        int currentParentIndex = -1;
        KbChunk parentRow = null;
        for (Chunk chunk : chunks) {
            if (parentRow == null || chunk.parentIndex() != currentParentIndex) {
                parentRow = saveChunk(document, null, nextChunkIndex++, chunk.parentText(),
                        tokenCounter.count(chunk.parentText()));
                currentParentIndex = chunk.parentIndex();
            }
            KbChunk childRow = saveChunk(document, parentRow.getId(), nextChunkIndex++,
                    chunk.childText(), chunk.tokenCount());
            indexChunks.add(toIndexChunk(document, chunk, parentRow.getId(), childRow));
        }
        return indexChunks;
    }

    /** 写入一行 {@code kb_chunk}；自增主键由 MyBatis-Plus 回填到实体。 */
    private KbChunk saveChunk(KbDocument document, Long parentId, int chunkIndex,
                              String content, int tokenCount) {
        KbChunk chunk = new KbChunk();
        chunk.setDocumentId(document.getId());
        chunk.setShopId(document.getShopId());
        chunk.setParentId(parentId);
        chunk.setChunkIndex(chunkIndex);
        chunk.setContent(content);
        chunk.setTokenCount(tokenCount);
        chunk.setVisibility(VISIBILITY_PUBLIC);
        chunkMapper.insert(chunk);
        return chunk;
    }

    /** 构造交给向量索引的分块视图：ID 用子块行 ID，正文用父块全文。 */
    private static KbChunk toIndexChunk(KbDocument document, Chunk chunk, Long parentRowId, KbChunk childRow) {
        KbChunk indexChunk = new KbChunk();
        indexChunk.setId(childRow.getId());
        indexChunk.setDocumentId(document.getId());
        indexChunk.setShopId(document.getShopId());
        indexChunk.setParentId(parentRowId);
        indexChunk.setChunkIndex(childRow.getChunkIndex());
        indexChunk.setContent(chunk.parentText());
        indexChunk.setTokenCount(chunk.tokenCount());
        indexChunk.setVisibility(VISIBILITY_PUBLIC);
        return indexChunk;
    }

    /** 只向量化子块正文；批量大小由 {@link EmbeddingClient} 实现内部决定。 */
    private void indexChunks(KbDocument document, List<Chunk> chunks, List<KbChunk> indexChunks) {
        if (indexChunks.isEmpty()) {
            log.warn("知识库文档切块为空，跳过向量化：id={}", document.getId());
            return;
        }
        List<String> childTexts = chunks.stream().map(Chunk::childText).toList();
        List<float[]> vectors = embeddingClient.embed(childTexts);
        if (vectors == null || vectors.size() != indexChunks.size()) {
            throw new BizException(ErrorCode.INTERNAL, "向量化结果数量与分块数不一致");
        }
        indexService.index(document, indexChunks, vectors);
    }

    private void updateStatus(KbDocument document, String status) {
        document.setStatus(status);
        documentMapper.updateById(document);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private static String message(Exception exception) {
        return StringUtils.hasText(exception.getMessage())
                ? exception.getMessage()
                : exception.getClass().getSimpleName();
    }
}
