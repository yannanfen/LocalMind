package com.localmind.ai.kb.index;

import com.localmind.ai.config.AiProperties;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 基于 Spring AI {@link EmbeddingModel} 的向量化实现（AI-08）。
 *
 * <p>负责三件事，避免落到调用方：
 * <ol>
 *   <li>按 {@code localmind.ai.embedding.batch-size}（默认 16）切批，控制单次请求体量；</li>
 *   <li>单批失败时整批重试，最多 3 次，指数退避 200ms/400ms/800ms；</li>
 *   <li>校验返回向量的数量与维度（必须等于 {@code localmind.ai.embedding.dimension}）。</li>
 * </ol>
 *
 * <p>维度校验失败属于配置/模型不匹配，重试没有意义，因此直接抛出
 * {@link BizException}，不进入重试循环。
 */
@Service
public class SpringAiEmbeddingClient implements EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(SpringAiEmbeddingClient.class);

    /** 首次重试退避毫秒数，之后按 2 倍递增（200/400/800）。 */
    private static final long BASE_BACKOFF_MILLIS = 200L;

    /** 默认最大重试次数：共 1 次正常调用 + 3 次重试。 */
    private static final int DEFAULT_MAX_RETRIES = 3;

    private final EmbeddingModel embeddingModel;
    private final int batchSize;
    private final int maxRetries;
    private final int dimensions;
    private final Sleeper sleeper;

    /** 生产构造：未配置 key 时直接失败，避免请求打到 DNS/网关后长时间超时。 */
    private boolean apiKeyConfigured = true;

    /**
     * 生产构造：批大小与向量维度取自 {@link AiProperties}。
     */
    @Autowired
    public SpringAiEmbeddingClient(EmbeddingModel embeddingModel, AiProperties properties) {
        this(embeddingModel,
                properties.getEmbedding().getBatchSize() == null ? 16 : properties.getEmbedding().getBatchSize(),
                DEFAULT_MAX_RETRIES,
                properties.getEmbedding().getDimension() == null ? 1024 : properties.getEmbedding().getDimension(),
                Thread::sleep);
        String apiKey = properties.getEmbedding().getApiKey();
        this.apiKeyConfigured = apiKey != null && !apiKey.isBlank();
    }

    /**
     * 测试友好构造：可注入批大小、重试次数、维度与 sleeper，避免单测真的 sleep。
     */
    SpringAiEmbeddingClient(EmbeddingModel embeddingModel, int batchSize, int maxRetries,
                            int dimensions, Sleeper sleeper) {
        this.embeddingModel = embeddingModel;
        this.batchSize = Math.max(1, batchSize);
        this.maxRetries = Math.max(0, maxRetries);
        this.dimensions = dimensions;
        this.sleeper = sleeper;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        if (!apiKeyConfigured) {
            throw new BizException(ErrorCode.INTERNAL,
                    "未配置 Embedding API Key（SILICONFLOW_API_KEY），无法向量化");
        }
        for (String text : texts) {
            if (text == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "待向量化文本不能为 null");
            }
        }
        List<float[]> result = new ArrayList<>(texts.size());
        for (int from = 0; from < texts.size(); from += batchSize) {
            int to = Math.min(from + batchSize, texts.size());
            List<String> batch = List.copyOf(texts.subList(from, to));
            result.addAll(embedBatch(batch));
        }
        return result;
    }

    /**
     * 单个批次：模型调用失败才重试；返回结果的数量/维度校验失败不重试。
     */
    private List<float[]> embedBatch(List<String> batch) {
        RuntimeException lastError = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            if (attempt > 0) {
                sleepBackoff(attempt);
            }
            List<float[]> vectors;
            try {
                vectors = embeddingModel.embed(batch);
            } catch (RuntimeException e) {
                lastError = e;
                log.warn("文本向量化失败，第 {}/{} 次尝试：{}", attempt + 1, maxRetries + 1, e.getMessage());
                continue;
            }
            return validate(batch.size(), vectors);
        }
        String reason = lastError == null ? "未知原因" : lastError.getMessage();
        throw new BizException(ErrorCode.INTERNAL, "文本向量化失败：" + reason);
    }

    /**
     * 校验模型返回：数量与入参一致，且每个向量维度等于配置维度。
     */
    private List<float[]> validate(int expectedCount, List<float[]> vectors) {
        if (vectors == null || vectors.size() != expectedCount) {
            throw new BizException(ErrorCode.INTERNAL, "向量数量与输入不一致");
        }
        for (float[] vector : vectors) {
            if (vector == null || vector.length != dimensions) {
                throw new BizException(ErrorCode.INTERNAL, "向量维度不一致");
            }
        }
        return vectors;
    }

    /**
     * 第 {@code attempt} 次重试前等待 {@code 200 * 2^(attempt-1)} 毫秒。
     */
    private void sleepBackoff(int attempt) {
        long millis = BASE_BACKOFF_MILLIS << (attempt - 1);
        try {
            sleeper.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.INTERNAL, "向量化重试被中断");
        }
    }

    /**
     * 可注入的休眠器，测试中替换为「记录调用」的实现即可断言退避序列。
     */
    @FunctionalInterface
    public interface Sleeper {

        void sleep(long millis) throws InterruptedException;
    }
}
