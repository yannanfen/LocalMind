package com.localmind.ai.kb.parser;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.apache.tika.Tika;
import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 文档解析（AI-06）：把 pdf/docx/md/txt 转成清洗后的纯文本。
 *
 * <p>txt/md 直接按 UTF-8 读取，避免 Tika 在无文件名的场景下按二进制探测；
 * pdf/docx 交给 Tika {@link Tika}（内部 {@code AutoDetectParser}）解析，解析器包由
 * 后续依赖补充，本模块只依赖 tika-core。
 *
 * <p>清洗规则：去 BOM（含文件中间的零宽 BOM）、统一换行为 {@code \n}、
 * 三个及以上连续换行压缩为两个（保留段落分隔）、去首尾空白。
 *
 * <p>失败统一抛 {@link BizException}：不支持的扩展名/空文件/无有效文本为
 * {@code PARAM_INVALID}，读取或 Tika 解析异常为 {@code INTERNAL}，文案以
 * 「文档解析失败：」开头，便于前端统一提示。
 */
@Component
public class DocumentParser {

    /** 支持的扩展名，与上传白名单保持一致。 */
    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of("pdf", "docx", "md", "txt");

    /** 直接按 UTF-8 读取的扩展名。 */
    private static final Set<String> TEXT_EXTENSIONS = Set.of("md", "txt");

    private static final String ERROR_PREFIX = "文档解析失败：";

    private final Tika tika;

    /** Spring 使用的构造器：内部创建 Tika 门面，无需额外 Bean。 */
    public DocumentParser() {
        this(new Tika());
    }

    /** 测试用构造器，可注入 Mock Tika 验证解析失败分支。 */
    DocumentParser(Tika tika) {
        this.tika = Objects.requireNonNull(tika, "tika 不能为空");
    }

    /**
     * 解析上传文件。文件流由本方法负责关闭。
     *
     * @param file multipart 文件
     * @return 清洗后的纯文本
     * @throws BizException 文件为空、类型不支持或解析失败
     */
    public String parse(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, ERROR_PREFIX + "文件不能为空");
        }
        try (InputStream in = file.getInputStream()) {
            return parse(in, file.getOriginalFilename());
        } catch (IOException exception) {
            throw new BizException(ErrorCode.INTERNAL, ERROR_PREFIX + message(exception));
        }
    }

    /**
     * 解析指定文件名的文档流。不关闭调用方传入的流。
     *
     * @param in       文档字节流
     * @param filename 原始文件名，仅用于判断扩展名与提示 Tika 资源类型
     * @return 清洗后的纯文本，保证非空白
     * @throws BizException 类型不支持、流为空或解析失败
     */
    public String parse(InputStream in, String filename) {
        if (in == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, ERROR_PREFIX + "文件流不能为空");
        }
        String extension = extensionOf(filename);
        if (!SUPPORTED_EXTENSIONS.contains(extension)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    ERROR_PREFIX + "不支持的文件类型 " + extension + "，仅支持 pdf/docx/md/txt");
        }
        try {
            String raw = TEXT_EXTENSIONS.contains(extension)
                    ? readUtf8(in)
                    : parseWithTika(in, filename);
            String cleaned = clean(raw);
            if (!StringUtils.hasText(cleaned)) {
                throw new BizException(ErrorCode.PARAM_INVALID, ERROR_PREFIX + "未提取到有效文本");
            }
            return cleaned;
        } catch (BizException exception) {
            throw exception;
        } catch (IOException | TikaException | RuntimeException exception) {
            throw new BizException(ErrorCode.INTERNAL, ERROR_PREFIX + message(exception));
        }
    }

    /** Tika 解析：文件名写入 Metadata，便于按扩展名探测 MIME。 */
    private String parseWithTika(InputStream in, String filename) throws IOException, TikaException {
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, filename);
        return tika.parseToString(in, metadata);
    }

    /** 直接按 UTF-8 读取文本；BOM 交给 {@link #clean(String)} 统一处理。 */
    private static String readUtf8(InputStream in) throws IOException {
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }

    /** 清洗：去 BOM → 统一换行 → 压缩 3+ 空行 → 去首尾空白。 */
    static String clean(String text) {
        if (text == null) {
            return "";
        }
        return text
                .replace("\uFEFF", "")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("\n{3,}", "\n\n")
                .strip();
    }

    /** 取小写扩展名；文件名缺失或没有扩展名时返回空串。 */
    private static String extensionOf(String filename) {
        if (!StringUtils.hasText(filename)) {
            throw new BizException(ErrorCode.PARAM_INVALID, ERROR_PREFIX + "文件名不能为空");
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

    private static String message(Exception exception) {
        return StringUtils.hasText(exception.getMessage())
                ? exception.getMessage()
                : exception.getClass().getSimpleName();
    }
}
