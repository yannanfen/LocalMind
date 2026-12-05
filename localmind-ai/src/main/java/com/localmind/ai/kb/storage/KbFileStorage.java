package com.localmind.ai.kb.storage;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * 知识库本地文件存储：把上传文件落到 {@code localmind.ai.kb.storage-dir}（默认 data/kb）。
 *
 * <p>文件名统一使用 {@code UUID + 原扩展名}，既避免同名覆盖，也避免原始文件名中的
 * 路径分隔符/中文/空格带来的路径穿越与编码问题。目录不存在时在首次上传时递归创建。
 *
 * <p>本类只负责字节落盘，不做类型/大小校验（由 {@code KbDocumentService} 在写入前完成），
 * 这样存储层可以被后续的解析/重建流程复用。
 */
@Component
public class KbFileStorage {

    private static final Logger log = LoggerFactory.getLogger(KbFileStorage.class);

    private final Path root;

    public KbFileStorage(KbStorageProperties properties) {
        this.root = Path.of(properties.getStorageDir()).toAbsolutePath().normalize();
    }

    /**
     * 保存上传文件。
     *
     * @param file      已通过类型/大小校验的上传文件
     * @param extension 小写扩展名，不含点，例如 {@code pdf}
     * @return 落盘路径与文件大小
     * @throws BizException {@code INTERNAL} 目录创建或写入失败
     */
    public StoredFile store(MultipartFile file, String extension) {
        Path target = null;
        try {
            Files.createDirectories(root);
            String fileName = UUID.randomUUID().toString().replace("-", "") + "." + extension;
            target = root.resolve(fileName).normalize();
            if (!root.equals(target.getParent())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "文件路径不合法");
            }
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return new StoredFile(target.toString(), Files.size(target));
        } catch (BizException exception) {
            deleteQuietly(target);
            throw exception;
        } catch (IOException exception) {
            deleteQuietly(target);
            log.error("知识库文件落盘失败：dir={}", root, exception);
            throw new BizException(ErrorCode.INTERNAL, "文档保存失败：" + message(exception));
        }
    }

    /**
     * 删除文件，失败只记日志不抛异常。
     *
     * <p>用于数据库写入失败后的补偿，避免留下孤儿文件；删除本身失败不应掩盖原始异常。
     */
    public void deleteQuietly(String filePath) {
        if (!StringUtils.hasText(filePath)) {
            return;
        }
        try {
            deleteQuietly(Path.of(filePath));
        } catch (InvalidPathException exception) {
            log.warn("清理知识库文件失败：path={}", filePath, exception);
        }
    }

    private void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException | InvalidPathException exception) {
            log.warn("清理知识库文件失败：path={}", path, exception);
        }
    }

    private static String message(Exception exception) {
        return StringUtils.hasText(exception.getMessage())
                ? exception.getMessage()
                : exception.getClass().getSimpleName();
    }

    /**
     * 落盘结果。
     *
     * @param path 绝对路径，写入 {@code kb_document.file_path}
     * @param size 实际写入字节数
     */
    public record StoredFile(String path, long size) {
    }
}
