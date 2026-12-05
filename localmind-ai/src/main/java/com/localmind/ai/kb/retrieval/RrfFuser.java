package com.localmind.ai.kb.retrieval;

import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reciprocal Rank Fusion：把 BM25 与 KNN 两路召回融合成一路（T-LM-AI-15）。
 *
 * <p>公式：{@code score(chunk) = Σ 1.0 / (k + rank)}，其中 {@code rank} 是该 chunk 在单路结果中的
 * 位置，从 1 开始；同一 chunk 在两路都出现时累加两份贡献。默认 {@code k=60}（设计文档 §4.3），
 * 入参 {@code k <= 0} 时回退为 60——RRF 只使用排名、不使用原始分数，因此 BM25 的
 * {@code _score} 与余弦相似度量纲不同也不会互相压制。
 *
 * <p>合并规则：
 * <ul>
 *   <li>以 {@code chunkId} 为唯一键；重复出现时保留<b>首见</b>的元数据
 *       （title/content/parentIndex 等），分数累加；</li>
 *   <li>输出 {@code source=RRF}，表示分数来自融合而非单路；</li>
 *   <li>按分数降序；同分按 {@code chunkId} 升序，保证结果稳定、可断言；</li>
 *   <li>单路内部的重复 chunkId 只计一次，rank 仍按其在列表中的位置计算；</li>
 *   <li>入参列表为 {@code null} 时按空列表处理；元素为 {@code null} 时跳过。</li>
 * </ul>
 *
 * <p>本类无状态，线程安全，注册为 Spring Bean 供检索编排层复用。
 */
@Component
public class RrfFuser {

    /** 设计文档约定的 RRF 常数。 */
    public static final int DEFAULT_K = 60;

    /**
     * 融合两路召回结果。
     *
     * @param bm25 BM25 结果（按相关性降序），可为 {@code null}
     * @param knn  KNN 结果（按相似度降序），可为 {@code null}
     * @param k    RRF 平滑常数，{@code <=0} 时使用 {@link #DEFAULT_K}
     * @return 按融合分降序、同分按 chunkId 升序的结果；永不为 {@code null}
     */
    public List<ScoredChunk> fuse(List<ScoredChunk> bm25, List<ScoredChunk> knn, int k) {
        int effectiveK = k <= 0 ? DEFAULT_K : k;
        Map<Long, ScoredChunk> metadata = new LinkedHashMap<>();
        Map<Long, Double> scores = new LinkedHashMap<>();
        accumulate(bm25, effectiveK, metadata, scores);
        accumulate(knn, effectiveK, metadata, scores);
        return scores.entrySet().stream()
                .map(entry -> toFused(metadata.get(entry.getKey()), entry.getValue()))
                .sorted(Comparator.comparingDouble(ScoredChunk::score).reversed()
                        .thenComparingLong(ScoredChunk::chunkId))
                .toList();
    }

    /**
     * 累加单路贡献：{@code 1/(k+rank)}，rank 为 1-based 列表下标。
     */
    private static void accumulate(List<ScoredChunk> chunks,
                                   int k,
                                   Map<Long, ScoredChunk> metadata,
                                   Map<Long, Double> scores) {
        if (chunks == null) {
            return;
        }
        Set<Long> seenInPath = new HashSet<>();
        for (int i = 0; i < chunks.size(); i++) {
            ScoredChunk chunk = chunks.get(i);
            if (chunk == null || !seenInPath.add(chunk.chunkId())) {
                continue;
            }
            metadata.putIfAbsent(chunk.chunkId(), chunk);
            scores.merge(chunk.chunkId(), 1.0 / (k + i + 1), Double::sum);
        }
    }

    /**
     * 生成融合结果：保留首见元数据，分数替换为 RRF 分，来源标记为 RRF。
     */
    private static ScoredChunk toFused(ScoredChunk first, double score) {
        return new ScoredChunk(first.chunkId(), first.docId(), first.shopId(), first.title(),
                first.content(), first.parentIndex(), score, ScoredChunk.SOURCE_RRF);
    }
}
