package com.localmind.ai.rag;

import com.localmind.ai.config.AiProperties;
import com.localmind.ai.kb.retrieval.Bm25Searcher;
import com.localmind.ai.kb.retrieval.KnnSearcher;
import com.localmind.ai.kb.retrieval.RrfFuser;
import com.localmind.ai.kb.retrieval.ScoredChunk;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 混合检索编排（AI-16）。
 *
 * <p>流程：BM25 与 KNN 两路各取 {@code max(topK * 2, 10)} 条 → RRF 融合 →
 * 按 {@code min-score} 过滤并截断到 {@code topK} → 本地无结果且联网兜底开启时调用
 * {@link WebSearchService} → 仍无结果则标记拒答，原因由 {@link AnswerGuard} 给出。
 *
 * <p>降级约定：任一路检索抛 {@link RuntimeException}（ES 超时、向量化失败等）只记 warn，
 * 并按空列表参与融合，另一路仍可产出结果；联网兜底抛异常同样按空结果处理。
 * 也就是说，检索后端故障只会让结果变少，不会让检索整体失败。查询为 {@code null}
 * 或空白属于入参错误，直接抛 {@link BizException}。
 *
 * <p>阈值口径：{@code min-score} 默认 0.65 只作用于 <b>KNN 余弦相似度</b>，
 * 在融合前丢弃低相似度的向量召回；BM25 是关键字命中，分数量纲与余弦不同，不参与该阈值。
 * RRF 分数（{@code Σ 1/(60 + rank)}）只用于排序，不再二次过滤，避免“有召回却恒拒答”。
 * 若 KNN 全部低于阈值且 BM25 也没有命中，则视为无证据；此时仍可按配置走联网兜底。
 */
@Service
public class RetrieverService {

    private static final Logger log = LoggerFactory.getLogger(RetrieverService.class);

    private final Bm25Searcher bm25Searcher;
    private final KnnSearcher knnSearcher;
    private final RrfFuser rrfFuser;
    private final CitationService citationService;
    private final AnswerGuard answerGuard;
    private final WebSearchService webSearchService;
    private final AiProperties properties;

    public RetrieverService(Bm25Searcher bm25Searcher,
                            KnnSearcher knnSearcher,
                            RrfFuser rrfFuser,
                            CitationService citationService,
                            AnswerGuard answerGuard,
                            WebSearchService webSearchService,
                            AiProperties properties) {
        this.bm25Searcher = bm25Searcher;
        this.knnSearcher = knnSearcher;
        this.rrfFuser = rrfFuser;
        this.citationService = citationService;
        this.answerGuard = answerGuard;
        this.webSearchService = webSearchService;
        this.properties = properties;
    }

    /**
     * 执行一次检索编排。
     *
     * @param shopId 门店 ID，可为 {@code null}（由检索实现决定是否返回空）
     * @param query  用户查询原文，调用方无需 trim
     * @return 检索结果；没有可用证据时 {@code refused=true} 且 {@code refusalReason} 非空
     * @throws BizException 查询为 {@code null} 或空白（{@link ErrorCode#PARAM_INVALID}）
     */
    public RetrievalResult retrieve(Long shopId, String query) {
        if (query == null || query.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "查询内容不能为空");
        }
        String trimmedQuery = query.trim();
        AiProperties.Retrieval retrieval = properties.getRetrieval();
        int topK = retrieval.getTopK();
        int candidateLimit = Math.max(topK * 2, 10);

        List<ScoredChunk> bm25 = safeSearch("BM25",
                () -> bm25Searcher.search(shopId, trimmedQuery, candidateLimit));
        List<ScoredChunk> knn = safeSearch("KNN",
                () -> knnSearcher.search(shopId, trimmedQuery, candidateLimit));
        double minScore = retrieval.getMinScore();
        boolean hadCandidates = !bm25.isEmpty() || !knn.isEmpty();
        List<ScoredChunk> knnAboveThreshold = knn.stream()
                .filter(Objects::nonNull)
                .filter(chunk -> chunk.score() >= minScore)
                .toList();
        List<ScoredChunk> candidates = rrfFuser.fuse(bm25, knnAboveThreshold, RrfFuser.DEFAULT_K);
        if (candidates == null) {
            candidates = List.of();
        }

        List<ScoredChunk> chunks = candidates.stream()
                .filter(Objects::nonNull)
                .limit(topK)
                .toList();

        if (chunks.isEmpty() && isWebSearchEnabled()) {
            chunks = webSearch(trimmedQuery, topK);
        }

        boolean refused = chunks.isEmpty();
        // 有原始召回但被阈值挡掉才算“低置信”，两路都空才是“无证据”。
        String refusalReason = refused
                ? (hadCandidates ? AnswerGuard.REASON_LOW_CONFIDENCE : AnswerGuard.REASON_NO_EVIDENCE)
                : null;
        return new RetrievalResult(chunks, citationService.build(chunks), refused, refusalReason);
    }

    /**
     * 单路检索降级：异常或 {@code null} 返回值都归一为空列表。
     */
    private List<ScoredChunk> safeSearch(String path, Supplier<List<ScoredChunk>> search) {
        try {
            List<ScoredChunk> result = search.get();
            return result == null ? List.of() : result;
        } catch (RuntimeException ex) {
            log.warn("{} 召回失败，按空结果降级: {}", path, ex.toString());
            return List.of();
        }
    }

    /**
     * 联网兜底；失败只降级为空结果，不向外抛。
     */
    private List<ScoredChunk> webSearch(String query, int topK) {
        try {
            List<ScoredChunk> hits = webSearchService.search(query, topK);
            if (hits == null) {
                return List.of();
            }
            return hits.stream().filter(Objects::nonNull).limit(topK).toList();
        } catch (RuntimeException ex) {
            log.warn("联网检索兜底失败，按无结果降级: {}", ex.toString());
            return List.of();
        }
    }

    /**
     * 联网兜底是否开启；未配置时视为关闭。
     */
    private boolean isWebSearchEnabled() {
        AiProperties.WebSearch webSearch = properties.getWebSearch();
        return webSearch != null && webSearch.isEnabled();
    }
}
