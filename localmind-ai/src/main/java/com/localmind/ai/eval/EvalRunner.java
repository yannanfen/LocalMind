package com.localmind.ai.eval;

import com.localmind.ai.kb.retrieval.Bm25Searcher;
import com.localmind.ai.kb.retrieval.KnnSearcher;
import com.localmind.ai.kb.retrieval.RrfFuser;
import com.localmind.ai.kb.retrieval.ScoredChunk;
import com.localmind.ai.rag.AnswerGuard;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 检索增强问答离线评测器（AI-34）。
 *
 * <p>对每条 {@link EvalCase} 走与线上一致的 BM25 + KNN → RRF 融合 → Top5 流程，
 * 再交给 {@link AnswerGuard} 判断是否拒答，最后汇总为 {@link EvalReport}，并可导出
 * 逐条明细 CSV。
 *
 * <p>指标口径：
 * <ul>
 *   <li>Recall@5：Top5 命中的去重文档数 / 期望文档数，在期望非空的用例上取平均；</li>
 *   <li>MRR@5：首个命中期望文档排名的倒数，未命中记 0，在期望非空的用例上取平均；</li>
 *   <li>引用准确率：Top5 中属于期望文档的比例，同样取平均；</li>
 *   <li>拒答准确率：预测拒答与 {@code shouldRefuse} 一致的比例，统计全部用例。</li>
 * </ul>
 *
 * <p>拒答阈值默认 {@value #DEFAULT_MIN_SCORE}：RRF 融合分数量级为 1/(k+rank)，
 * 与 KNN 余弦相似度阈值（0.65）不是同一量纲，因此默认只按“检索为空”拒答；
 * 需要低置信度拒答时可使用带 {@code minScore} 的构造器显式传入阈值。
 *
 * <p>本类不注册为 Spring Bean：评测通常在测试或运维脚本中离线执行，避免把评测
 * 依赖带进线上请求链路。
 */
public class EvalRunner {

    /** 评测截断与线上检索保持一致的 Top-K。 */
    public static final int TOP_K = 5;

    /** RRF 融合常数，与 {@link RrfFuser#DEFAULT_K} 一致。 */
    public static final int FUSION_K = RrfFuser.DEFAULT_K;

    /** 每个检索通道的候选数，与 RetrieverService 的 max(topK*2, 10) 同量级。 */
    public static final int CANDIDATE_LIMIT = 10;

    /** 默认拒答阈值：RRF 分数下只按空结果拒答。 */
    public static final double DEFAULT_MIN_SCORE = 0.0d;

    public static final String CSV_HEADER =
            "id,question,recall_at_5,mrr,citation_accuracy,expected_refusal,predicted_refusal,refusal_correct";

    private final Bm25Searcher bm25Searcher;
    private final KnnSearcher knnSearcher;
    private final RrfFuser rrfFuser;
    private final AnswerGuard answerGuard;
    private final double minScore;

    public EvalRunner(Bm25Searcher bm25Searcher,
                      KnnSearcher knnSearcher,
                      RrfFuser rrfFuser,
                      AnswerGuard answerGuard) {
        this(bm25Searcher, knnSearcher, rrfFuser, answerGuard, DEFAULT_MIN_SCORE);
    }

    public EvalRunner(Bm25Searcher bm25Searcher,
                      KnnSearcher knnSearcher,
                      RrfFuser rrfFuser,
                      AnswerGuard answerGuard,
                      double minScore) {
        this.bm25Searcher = Objects.requireNonNull(bm25Searcher, "bm25Searcher");
        this.knnSearcher = Objects.requireNonNull(knnSearcher, "knnSearcher");
        this.rrfFuser = Objects.requireNonNull(rrfFuser, "rrfFuser");
        this.answerGuard = Objects.requireNonNull(answerGuard, "answerGuard");
        this.minScore = minScore;
    }

    /**
     * 计算聚合指标。
     *
     * @param shopId 店铺 ID；评测数据按店隔离
     * @param cases  用例列表，允许为空
     * @return 聚合结果；无用例时全部指标为 0
     */
    public EvalReport evaluate(Long shopId, List<EvalCase> cases) {
        List<CaseOutcome> outcomes = outcomes(shopId, cases);
        if (outcomes.isEmpty()) {
            return new EvalReport(0.0d, 0.0d, 0.0d, 0.0d, 0);
        }
        double recallSum = 0.0d;
        double mrrSum = 0.0d;
        double citationSum = 0.0d;
        int retrievalCases = 0;
        int refusalCorrect = 0;
        for (CaseOutcome outcome : outcomes) {
            if (outcome.hasExpected()) {
                retrievalCases++;
                recallSum += outcome.recallAt5();
                mrrSum += outcome.mrr();
                citationSum += outcome.citationAccuracy();
            }
            if (outcome.refusalCorrect()) {
                refusalCorrect++;
            }
        }
        double recall = retrievalCases == 0 ? 0.0d : recallSum / retrievalCases;
        double mrr = retrievalCases == 0 ? 0.0d : mrrSum / retrievalCases;
        double citation = retrievalCases == 0 ? 0.0d : citationSum / retrievalCases;
        double refusal = (double) refusalCorrect / outcomes.size();
        return new EvalReport(recall, mrr, citation, refusal, outcomes.size());
    }

    /**
     * 导出逐条明细 CSV（表头 + 每个用例一行，行分隔符固定为 {@code \n}）。
     *
     * <p>问题文本按 RFC 4180 转义：含逗号、双引号或换行时整体加引号，内部引号翻倍。
     *
     * @param shopId 店铺 ID
     * @param cases  用例列表
     * @return CSV 文本；无用例时只返回表头
     */
    public String toCsv(Long shopId, List<EvalCase> cases) {
        StringBuilder builder = new StringBuilder(CSV_HEADER);
        for (CaseOutcome outcome : outcomes(shopId, cases)) {
            EvalCase evalCase = outcome.evalCase();
            builder.append('\n')
                    .append(escape(evalCase.id())).append(',')
                    .append(escape(evalCase.question())).append(',')
                    .append(format(outcome.recallAt5())).append(',')
                    .append(format(outcome.mrr())).append(',')
                    .append(format(outcome.citationAccuracy())).append(',')
                    .append(evalCase.shouldRefuse()).append(',')
                    .append(outcome.predictedRefusal()).append(',')
                    .append(outcome.refusalCorrect());
        }
        return builder.toString();
    }

    private List<CaseOutcome> outcomes(Long shopId, List<EvalCase> cases) {
        List<CaseOutcome> outcomes = new ArrayList<>();
        if (cases == null) {
            return outcomes;
        }
        for (EvalCase evalCase : cases) {
            if (evalCase != null) {
                outcomes.add(evaluateCase(shopId, evalCase));
            }
        }
        return outcomes;
    }

    private CaseOutcome evaluateCase(Long shopId, EvalCase evalCase) {
        List<ScoredChunk> top = retrieveTopK(shopId, evalCase.question());
        List<Long> expected = evalCase.expectedDocIds();
        List<Long> retrievedDocs = top.stream()
                .map(ScoredChunk::docId)
                .distinct()
                .toList();

        int hits = 0;
        for (Long docId : retrievedDocs) {
            if (expected.contains(docId)) {
                hits++;
            }
        }
        boolean hasExpected = !expected.isEmpty();
        double recall = hasExpected ? (double) hits / expected.size() : 0.0d;
        double mrr = 0.0d;
        for (int i = 0; i < retrievedDocs.size(); i++) {
            if (expected.contains(retrievedDocs.get(i))) {
                mrr = 1.0d / (i + 1);
                break;
            }
        }
        double citation = retrievedDocs.isEmpty() ? 0.0d : (double) hits / retrievedDocs.size();

        boolean predictedRefusal = answerGuard.shouldRefuse(top, minScore);
        boolean refusalCorrect = predictedRefusal == evalCase.shouldRefuse();
        return new CaseOutcome(evalCase, hasExpected, recall, mrr, citation, predictedRefusal, refusalCorrect);
    }

    private List<ScoredChunk> retrieveTopK(Long shopId, String question) {
        List<ScoredChunk> bm25 = bm25Searcher.search(shopId, question, CANDIDATE_LIMIT);
        List<ScoredChunk> knn = knnSearcher.search(shopId, question, CANDIDATE_LIMIT);
        List<ScoredChunk> fused = rrfFuser.fuse(
                bm25 == null ? List.of() : bm25,
                knn == null ? List.of() : knn,
                FUSION_K);
        if (fused == null) {
            return List.of();
        }
        return fused.stream().limit(TOP_K).toList();
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }

    private static String escape(String value) {
        String text = value == null ? "" : value;
        if (text.indexOf(',') < 0 && text.indexOf('"') < 0
                && text.indexOf('\n') < 0 && text.indexOf('\r') < 0) {
            return text;
        }
        return '"' + text.replace("\"", "\"\"") + '"';
    }

    /**
     * 单条用例的中间结果。
     */
    private record CaseOutcome(EvalCase evalCase,
                               boolean hasExpected,
                               double recallAt5,
                               double mrr,
                               double citationAccuracy,
                               boolean predictedRefusal,
                               boolean refusalCorrect) {
    }
}
