package com.localmind.ai.kb.index;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * 确定性 hash 向量（VR-05）：不调用任何 embedding API，也能把 memory 模式的 KNN 检索跑通。
 *
 * <p>算法：
 * <ol>
 *   <li>对文本的 UTF-8 字节求 SHA-256，取前 8 字节（大端）作为 SplitMix64 的种子；</li>
 *   <li>用 SplitMix64 依次生成 {@code dimension} 个 64 位随机数，取高 53 位映射到 {@code [-1, 1)}；</li>
 *   <li>对整个向量做 L2 归一化，模长为 1（空文本除外）。</li>
 * </ol>
 *
 * <p>性质与边界：
 * <ul>
 *   <li><b>确定性</b>：同一文本（含大小写、空白）永远得到同一向量，跨进程稳定；</li>
 *   <li><b>空文本</b>：{@code null} 或空串返回全零向量，零向量与任何向量的余弦都是 0
 *       （见 {@link KbIndexSupport#cosine(float[], float[])}），不会误命中；</li>
 *   <li><b>无语义</b>：向量只反映字面差异，<em>不</em>具备语义相似度。实测不同文本的余弦
 *       绝对值通常在 {@code 1/sqrt(dimension)} 量级（1024 维约 0.03），远低于
 *       {@code localmind.ai.retrieval.min-score} 默认的 0.65，因此在默认阈值下 KNN 路
 *       只有「同一段文本」才会高分命中——这正是 VR-05 想要的假向量：检索链路真实、
 *       不烧 token，语义召回由生产环境的 {@code spring-ai} 实现承担。</li>
 * </ul>
 *
 * <p>本类无状态，线程安全。由 {@link EmbeddingClientConfig} 在
 * {@code localmind.ai.embedding.provider=hash} 时注册为 {@code @Primary} Bean。
 */
public class HashEmbeddingClient implements EmbeddingClient {

    /** 默认向量维度，与 bge-m3 输出维度一致。 */
    public static final int DEFAULT_DIMENSION = 1024;

    /** SplitMix64 的黄金比例增量。 */
    private static final long GOLDEN_GAMMA = 0x9E3779B97F4A7C15L;

    /** 53 位尾数对应的 2 的负 53 次方，用于把 64 位随机数映射到 [0, 1)。 */
    private static final double DOUBLE_UNIT = 0x1.0p-53;

    private static final String HASH_ALGORITHM = "SHA-256";

    private final int dimension;

    public HashEmbeddingClient() {
        this(DEFAULT_DIMENSION);
    }

    /**
     * @param dimension 向量维度，必须为正数
     */
    public HashEmbeddingClient(int dimension) {
        if (dimension <= 0) {
            throw new IllegalArgumentException("向量维度必须为正数: " + dimension);
        }
        this.dimension = dimension;
    }

    /**
     * @return 本实例的向量维度
     */
    public int dimension() {
        return dimension;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(embedOne(text));
        }
        return List.copyOf(vectors);
    }

    /**
     * 单条文本的向量；{@code null} 或空串返回全零向量。
     */
    public float[] embedOne(String text) {
        float[] vector = new float[dimension];
        if (text == null || text.isEmpty()) {
            return vector;
        }
        long state = seedOf(text);
        double squaredNorm = 0.0;
        for (int i = 0; i < dimension; i++) {
            state += GOLDEN_GAMMA;
            // (x >>> 11) * 2^-53 ∈ [0, 1)，再线性映射到 [-1, 1)
            double unit = (splitMix64(state) >>> 11) * DOUBLE_UNIT;
            float value = (float) (unit * 2.0 - 1.0);
            vector[i] = value;
            squaredNorm += (double) value * value;
        }
        if (squaredNorm > 0.0) {
            float norm = (float) Math.sqrt(squaredNorm);
            for (int i = 0; i < dimension; i++) {
                vector[i] = vector[i] / norm;
            }
        }
        return vector;
    }

    /**
     * SplitMix64 终混函数：把状态扩散成 64 位伪随机输出。
     */
    private static long splitMix64(long state) {
        long z = state;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /**
     * 文本 UTF-8 字节的 SHA-256 前 8 字节（大端）作为种子。
     */
    private static long seedOf(String text) {
        byte[] digest;
        try {
            digest = MessageDigest.getInstance(HASH_ALGORITHM).digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            // SHA-256 是 JDK 必备算法，理论上不可达
            throw new IllegalStateException("当前 JDK 不支持 " + HASH_ALGORITHM, ex);
        }
        long seed = 0L;
        for (int i = 0; i < Long.BYTES; i++) {
            seed = (seed << 8) | (digest[i] & 0xFFL);
        }
        return seed;
    }
}
