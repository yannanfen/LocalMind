package com.localmind.ai.kb.service;

import com.localmind.ai.kb.entity.KbDocument;
import com.localmind.ai.kb.mapper.KbDocumentMapper;
import com.localmind.ai.kb.pipeline.DocumentPipeline;
import com.localmind.ai.kb.storage.KbFileStorage;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 知识库文档服务（AI-05）：上传文件、落盘、写入 {@code kb_document}。
 *
 * <p>本服务只负责「接收 + 存档」，解析/切块/向量化由后续流水线异步执行，
 * 因此新记录状态固定为 {@code PENDING}、{@code chunk_count=0}。
 *
 * <p>校验规则：
 * <ul>
 *   <li>扩展名白名单 pdf/docx/md/txt（大小写不敏感）；</li>
 *   <li>大小不超过 {@link #MAX_FILE_SIZE}（20MB）；</li>
 *   <li>上传者必须是已登录用户，归属校验统一走 {@code SecurityUtils.currentUserId()}，
 *       Controller 取到 userId 后传入；</li>
 *   <li>文件先落盘再写库，写库失败会删除已落盘文件，避免孤儿文件。</li>
 * </ul>
 */
@Service
public class KbDocumentService {

    /** 单文件大小上限：20MB。 */
    public static final long MAX_FILE_SIZE = 20L * 1024 * 1024;

    /** 允许的扩展名白名单。 */
    public static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "docx", "md", "txt");

    /** 默认文档类型：M1 先按 FAQ 入库，后续支持前端选择。 */
    public static final String DEFAULT_DOC_TYPE = "FAQ";

    /**
     * 未绑定店铺时写入的 shop_id。
     *
     * <p>{@code kb_document.shop_id} 为 {@code NOT NULL}，而 M1 的商家可能尚未开店，
     * 因此约定 0 表示「未绑定店铺」；检索时按真实 shopId 过滤不会命中该值。
     */
    public static final long UNBOUND_SHOP_ID = 0L;

    /** 数据库列长度限制。 */
    private static final int MAX_TITLE_LENGTH = 200;

    private static final int MAX_DOC_TYPE_LENGTH = 20;

    private static final String DEFAULT_TITLE = "未命名文档";

    private static final Map<String, String> CONTENT_TYPE_BY_EXTENSION = Map.of(
            "pdf", "application/pdf",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "md", "text/markdown",
            "txt", "text/plain");

    private static final Logger log = LoggerFactory.getLogger(KbDocumentService.class);

    private final KbDocumentMapper documentMapper;

    private final KbFileStorage fileStorage;

    /** 文档处理流水线；由 Spring 通过 setter 注入，未注入时（纯单测）上传后不触发解析。 */
    private DocumentPipeline documentPipeline;

    public KbDocumentService(KbDocumentMapper documentMapper, KbFileStorage fileStorage) {
        this.documentMapper = documentMapper;
        this.fileStorage = fileStorage;
    }

    /**
     * 注入文档处理流水线（AI-10 接入点）。
     *
     * <p>用 setter 而不是构造器参数，是为了保持 {@link #upload(Long, MultipartFile)} 的
     * 既有 2 参构造器签名不变——既有调用方与测试都按 2 参构造。
     */
    @Autowired(required = false)
    public void setDocumentPipeline(DocumentPipeline documentPipeline) {
        this.documentPipeline = documentPipeline;
    }

    /**
     * 上传文档（设计文档 §4.2 约定的方法签名）。
     *
     * @param merchantUserId 当前登录用户 ID，不能为空
     * @param file           上传文件
     * @return 新文档信息
     */
    public DocumentResponse upload(Long merchantUserId, MultipartFile file) {
        return upload(merchantUserId, null, file, null, null);
    }

    /**
     * 上传文档。
     *
     * @param merchantUserId 当前登录用户 ID，不能为空
     * @param shopId         店铺 ID，为空表示未绑定店铺（落库为 0）
     * @param file           上传文件
     * @param title          标题，为空时取原始文件名（不含扩展名）
     * @param docType        文档类型，为空时取 {@link #DEFAULT_DOC_TYPE}
     * @return 新文档信息
     */
    public DocumentResponse upload(Long merchantUserId, Long shopId, MultipartFile file, String title, String docType) {
        if (merchantUserId == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "请先登录");
        }
        validateFile(file);
        String extension = extensionOf(file.getOriginalFilename());
        long actualShopId = normalizeShopId(shopId);
        String actualTitle = normalizeTitle(title, file.getOriginalFilename());
        String actualDocType = normalizeDocType(docType);
        String contentType = resolveContentType(file.getContentType(), extension);

        KbFileStorage.StoredFile stored = fileStorage.store(file, extension);

        KbDocument document = new KbDocument();
        document.setShopId(actualShopId);
        document.setDocType(actualDocType);
        document.setTitle(actualTitle);
        document.setFilePath(stored.path());
        document.setSize(stored.size());
        document.setContentType(contentType);
        document.setOwnerId(merchantUserId);
        document.setStatus("PENDING");
        document.setChunkCount(0);

        try {
            int rows = documentMapper.insert(document);
            if (rows <= 0) {
                throw new BizException(ErrorCode.INTERNAL, "文档记录保存失败");
            }
        } catch (RuntimeException exception) {
            // 写库失败必须回收文件，否则解析流水线扫描目录会读到无主文件。
            fileStorage.deleteQuietly(stored.path());
            log.error("知识库文档记录写入失败：userId={}, path={}", merchantUserId, stored.path(), exception);
            if (exception instanceof BizException bizException) {
                throw bizException;
            }
            throw new BizException(ErrorCode.INTERNAL, "文档记录保存失败：" + message(exception));
        }

        log.info("知识库文档已上传：id={}, shopId={}, userId={}, size={}, type={}",
                document.getId(), actualShopId, merchantUserId, stored.size(), extension);
        return DocumentResponse.from(document, stored.size(), contentType, merchantUserId);
    }

    /**
     * 上传文档并立即触发异步处理（AI-10 接入点）。
     *
     * <p>与 {@link #upload(Long, MultipartFile)} 的唯一区别是上传成功后再调用
     * {@link DocumentPipeline#processAsync(Long)}；{@code upload} 本身的行为完全不变，
     * 需要「上传即解析」的调用方使用本方法。
     *
     * @param merchantUserId 当前登录用户 ID，不能为空
     * @param file           上传文件
     * @return 新文档信息（状态为 PENDING，处理在后台线程继续）
     */
    public DocumentResponse uploadAndProcess(Long merchantUserId, MultipartFile file) {
        return uploadAndProcess(merchantUserId, null, file, null, null);
    }

    /**
     * 上传文档并立即触发异步处理。
     *
     * @param merchantUserId 当前登录用户 ID，不能为空
     * @param shopId         店铺 ID，为空表示未绑定店铺（落库为 0）
     * @param file           上传文件
     * @param title          标题，为空时取原始文件名（不含扩展名）
     * @param docType        文档类型，为空时取 {@link #DEFAULT_DOC_TYPE}
     * @return 新文档信息（状态为 PENDING，处理在后台线程继续）
     */
    public DocumentResponse uploadAndProcess(Long merchantUserId, Long shopId, MultipartFile file,
                                             String title, String docType) {
        DocumentResponse response = upload(merchantUserId, shopId, file, title, docType);
        dispatchProcessing(response.id());
        return response;
    }

    /** 投递异步处理；流水线未注入（非 Spring 环境的单测）时跳过，避免空指针。 */
    private void dispatchProcessing(Long documentId) {
        if (documentPipeline == null) {
            log.warn("未注入 DocumentPipeline，文档仅上传不解析：id={}", documentId);
            return;
        }
        documentPipeline.processAsync(documentId);
    }

    /** 文件非空、扩展名白名单、大小上限。 */
    private static void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请上传文件");
        }
        String extension = extensionOf(file.getOriginalFilename());
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不支持的文件类型，仅支持 pdf/docx/md/txt");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new BizException(ErrorCode.PARAM_INVALID, "文件大小不能超过 20MB");
        }
    }

    /** 取小写扩展名；文件名缺失、无扩展名或扩展名为空时返回空串。 */
    static String extensionOf(String filename) {
        if (!StringUtils.hasText(filename)) {
            return "";
        }
        String name = filename.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static long normalizeShopId(Long shopId) {
        if (shopId == null) {
            return UNBOUND_SHOP_ID;
        }
        if (shopId < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "店铺 ID 不合法");
        }
        return shopId;
    }

    /** 标题优先用入参，其次原始文件名去扩展名，最后兜底「未命名文档」；按列宽截断。 */
    private static String normalizeTitle(String title, String originalFilename) {
        String candidate = title;
        if (!StringUtils.hasText(candidate)) {
            candidate = stemOf(originalFilename);
        }
        if (!StringUtils.hasText(candidate)) {
            candidate = DEFAULT_TITLE;
        }
        return truncate(candidate.strip(), MAX_TITLE_LENGTH);
    }

    private static String normalizeDocType(String docType) {
        String candidate = StringUtils.hasText(docType) ? docType.strip().toUpperCase(Locale.ROOT) : DEFAULT_DOC_TYPE;
        return truncate(candidate, MAX_DOC_TYPE_LENGTH);
    }

    private static String resolveContentType(String contentType, String extension) {
        if (StringUtils.hasText(contentType)) {
            return contentType;
        }
        return CONTENT_TYPE_BY_EXTENSION.getOrDefault(extension, "application/octet-stream");
    }

    /** 原始文件名去掉目录与扩展名，作为默认标题。 */
    private static String stemOf(String filename) {
        if (!StringUtils.hasText(filename)) {
            return "";
        }
        String name = filename.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private static String message(Exception exception) {
        return StringUtils.hasText(exception.getMessage())
                ? exception.getMessage()
                : exception.getClass().getSimpleName();
    }
}
