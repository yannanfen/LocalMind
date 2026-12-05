package com.localmind.ai.kb.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/**
 * 知识库文档管理服务（AI-11）：列表、删除、重建索引，以及「上传后立即处理」的入口。
 *
 * <p>为什么不直接扩展 {@link KbDocumentService}：上传接口的构造器与行为已被既有测试固化，
 * 本服务通过组合复用它的上传与「上传后处理」入口，把管理类操作单独收敛，
 * 避免改动已验收的公开签名。
 *
 * <p>归属校验一律以 {@code kb_document.owner_id} 与当前登录用户比对：他人文档既不暴露存在性
 * 之外的细节，也不允许删除/重建（抛 {@link ErrorCode#FORBIDDEN}「无权操作该文档」）。
 */
@Service
public class KbDocumentManageService {

    /** 列表单页最大条数，防止前端传入过大 size 拖垮数据库。 */
    public static final int MAX_PAGE_SIZE = 100;

    private static final int MIN_PAGE_NUMBER = 1;

    private static final int DEFAULT_PAGE_SIZE = 20;

    private static final Logger log = LoggerFactory.getLogger(KbDocumentManageService.class);

    private final KbDocumentService documentService;

    private final KbDocumentMapper documentMapper;

    private final KbChunkMapper chunkMapper;

    private final KbFileStorage fileStorage;

    private final KbIndexService indexService;

    private final DocumentPipeline documentPipeline;

    public KbDocumentManageService(KbDocumentService documentService,
                                   KbDocumentMapper documentMapper,
                                   KbChunkMapper chunkMapper,
                                   KbFileStorage fileStorage,
                                   KbIndexService indexService,
                                   DocumentPipeline documentPipeline) {
        this.documentService = documentService;
        this.documentMapper = documentMapper;
        this.chunkMapper = chunkMapper;
        this.fileStorage = fileStorage;
        this.indexService = indexService;
        this.documentPipeline = documentPipeline;
    }

    /**
     * 分页查询当前用户的文档。
     *
     * @param merchantUserId 当前登录用户 ID，只返回 {@code owner_id} 等于它的记录
     * @param page           页码，从 1 开始；小于 1 按 1 处理
     * @param size           每页条数，收敛到 [1, {@value #MAX_PAGE_SIZE}]；小于等于 0 取默认 20
     * @param status         可选状态过滤（大小写不敏感），空串表示不过滤
     */
    public PageResult<DocumentResponse> listDocuments(Long merchantUserId, long page, long size, String status) {
        Page<KbDocument> pager = new Page<>(normalizePageNumber(page), normalizePageSize(size));
        String normalizedStatus = normalizeStatus(status);
        LambdaQueryWrapper<KbDocument> query = new LambdaQueryWrapper<KbDocument>()
                .eq(KbDocument::getOwnerId, merchantUserId)
                .eq(StringUtils.hasText(normalizedStatus), KbDocument::getStatus, normalizedStatus)
                .orderByDesc(KbDocument::getId);

        IPage<KbDocument> result = documentMapper.selectPage(pager, query);
        return PageResult.of(result, KbDocumentManageService::toResponse);
    }

    /**
     * 删除文档：分块行 → 向量索引 → 落盘文件 → 文档行。
     *
     * <p>先删依赖再删主记录：即使中途失败，重试仍能按 documentId 把残留清理干净；
     * 文件删除用 {@code deleteQuietly}，文件缺失不应阻止数据库清理。
     */
    public void deleteDocument(Long documentId, Long merchantUserId) {
        KbDocument document = requireOwnedDocument(documentId, merchantUserId);
        chunkMapper.delete(new LambdaQueryWrapper<KbChunk>().eq(KbChunk::getDocumentId, document.getId()));
        indexService.deleteByDocumentId(document.getId());
        fileStorage.deleteQuietly(document.getFilePath());
        documentMapper.deleteById(document.getId());
        log.info("知识库文档已删除：id={}, userId={}", document.getId(), merchantUserId);
    }

    /**
     * 重建索引：校验归属与文件存在性后把状态重置为 {@code PENDING}，再交给异步流水线。
     *
     * <p>这里先同步更新状态再投递任务，前端刷新列表能立刻看到 {@code PENDING}；
     * 真正的解析/向量化在 {@link DocumentPipeline#processAsync(Long)} 的线程池里执行。
     *
     * @throws BizException {@code NOT_FOUND} 文档不存在或文件已丢失；{@code FORBIDDEN} 非本人文档
     */
    public void reindex(Long documentId, Long merchantUserId) {
        KbDocument document = requireOwnedDocument(documentId, merchantUserId);
        assertFileExists(document);
        document.setStatus(DocumentPipeline.STATUS_PENDING);
        document.setErrorMsg(null);
        documentMapper.updateById(document);
        documentPipeline.processAsync(document.getId());
        log.info("知识库文档已提交重建索引：id={}, userId={}", documentId, merchantUserId);
    }

    /**
     * 上传并立即触发异步处理（等价于「上传 + 流水线」，供需要一步到位的调用方使用）。
     *
     * <p>真正的「上传后触发」落在 {@link KbDocumentService#uploadAndProcess(Long, MultipartFile)}；
     * 这里只做转发，既有的 {@code POST /documents} 仍走不解析的
     * {@link KbDocumentService#upload(Long, MultipartFile)}，行为不变。
     */
    public DocumentResponse uploadAndProcess(Long merchantUserId, MultipartFile file) {
        return documentService.uploadAndProcess(merchantUserId, file);
    }

    /**
     * 上传并立即触发异步处理。
     *
     * @param merchantUserId 当前登录用户 ID
     * @param shopId         店铺 ID，为空表示未绑定店铺
     * @param file           上传文件
     * @param title          标题，为空取原文件名
     * @param docType        文档类型，为空取默认 FAQ
     */
    public DocumentResponse uploadAndProcess(Long merchantUserId, Long shopId, MultipartFile file,
                                             String title, String docType) {
        return documentService.uploadAndProcess(merchantUserId, shopId, file, title, docType);
    }

    /** 读取文档并校验归属；不存在抛 NOT_FOUND，非本人抛 FORBIDDEN。 */
    private KbDocument requireOwnedDocument(Long documentId, Long merchantUserId) {
        KbDocument document = documentId == null ? null : documentMapper.selectById(documentId);
        if (document == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "文档不存在");
        }
        if (!Objects.equals(document.getOwnerId(), merchantUserId)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作该文档");
        }
        return document;
    }

    /** 重建索引前确认原始文件仍在：文件被手工清理后直接报错，避免任务进线程池才失败。 */
    private static void assertFileExists(KbDocument document) {
        if (!StringUtils.hasText(document.getFilePath())) {
            throw new BizException(ErrorCode.NOT_FOUND, "文档文件不存在，无法重建索引");
        }
        try {
            if (!Files.isRegularFile(Path.of(document.getFilePath()))) {
                throw new BizException(ErrorCode.NOT_FOUND, "文档文件不存在，无法重建索引");
            }
        } catch (InvalidPathException exception) {
            throw new BizException(ErrorCode.NOT_FOUND, "文档文件不存在，无法重建索引");
        }
    }

    private static DocumentResponse toResponse(KbDocument document) {
        return DocumentResponse.from(document, document.getSize(), document.getContentType(), document.getOwnerId());
    }

    private static long normalizePageNumber(long page) {
        return page < MIN_PAGE_NUMBER ? MIN_PAGE_NUMBER : page;
    }

    private static long normalizePageSize(long size) {
        if (size <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }

    private static String normalizeStatus(String status) {
        return StringUtils.hasText(status) ? status.strip().toUpperCase(Locale.ROOT) : null;
    }
}
