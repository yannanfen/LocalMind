package com.localmind.ai.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 评测数据集加载器（AI-34）。
 *
 * <p>从 classpath 读取 {@value #DEFAULT_RESOURCE}，JSON 顶层为用例数组。资源缺失或
 * 格式错误时抛出 {@link IllegalStateException}，避免评测静默跑空集。
 */
@Component
public class EvalDatasetLoader {

    /** 默认数据集路径（相对 classpath）。 */
    public static final String DEFAULT_RESOURCE = "eval/questions.json";

    private final ObjectMapper objectMapper;

    public EvalDatasetLoader(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** 读取默认数据集。 */
    public List<EvalCase> load() {
        return load(DEFAULT_RESOURCE);
    }

    /**
     * 读取指定 classpath 数据集。
     *
     * @param resourcePath 相对 classpath 的路径
     * @return 用例列表，永不为 {@code null}
     */
    public List<EvalCase> load(String resourcePath) {
        ClassPathResource resource = new ClassPathResource(resourcePath);
        try (InputStream input = resource.getInputStream()) {
            List<EvalCase> cases = objectMapper.readValue(input, new TypeReference<List<EvalCase>>() {
            });
            return cases == null ? List.of() : List.copyOf(cases);
        } catch (IOException exception) {
            throw new IllegalStateException("读取评测数据集失败：" + resourcePath, exception);
        }
    }
}
