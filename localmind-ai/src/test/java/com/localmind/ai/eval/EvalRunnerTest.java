package com.localmind.ai.eval;

import com.localmind.ai.kb.retrieval.Bm25Searcher;
import com.localmind.ai.kb.retrieval.KnnSearcher;
import com.localmind.ai.kb.retrieval.RrfFuser;
import com.localmind.ai.kb.retrieval.ScoredChunk;
import com.localmind.ai.rag.AnswerGuard;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link EvalRunner} 单元测试（AI-34）。
 *
 * <p>用内存 fake searcher 固定 6 条用例，断言 Recall@5、MRR@5、引用准确率、拒答
 * 准确率以及 CSV 行数/转义。全部离线，不启动 Spring。
 */
class EvalRunnerTest {

    private static final Long SHOP_ID = 1L;

    private final Map<String, List<ScoredChunk>> bm25Results = new HashMap<>();
    private final Map<String, List<ScoredChunk>> knnResults = new HashMap<>();
    private EvalRunner runner;

    @BeforeEach
    void setUp() {
        Bm25Searcher bm25Searcher = (shopId, query, limit) ->
                bm25Results.getOrDefault(query, List.of());
        KnnSearcher knnSearcher = (shopId, query, limit) ->
                knnResults.getOrDefault(query, List.of());
        runner = new EvalRunner(bm25Searcher, knnSearcher, new RrfFuser(), new AnswerGuard());
    }

    @Test
    void computesAggregateMetricsOverSixCases() {
        List<EvalCase> cases = cases();

        EvalReport report = runner.evaluate(SHOP_ID, cases);

        assertThat(report.total()).isEqualTo(6);
        assertThat(report.recallAt5()).isCloseTo(0.625d, within());
        assertThat(report.mrr()).isCloseTo(0.75d, within());
        assertThat(report.citationAccuracy()).isCloseTo(0.75d, within());
        assertThat(report.refusalAccuracy()).isCloseTo(5.0d / 6.0d, within());
    }

    @Test
    void exportsCsvWithHeaderAndOneRowPerCase() {
        String csv = runner.toCsv(SHOP_ID, cases());
        String[] lines = csv.split("\n", -1);

        assertThat(lines).hasSize(7);
        assertThat(lines[0]).isEqualTo(EvalRunner.CSV_HEADER);
        assertThat(lines[1]).startsWith(
                "q1,七天无理由退货需要满足哪些条件,1.0000,1.0000,1.0000,false,false,true");
        assertThat(csv).contains("\"发票,怎么开\"");
        assertThat(lines[3]).startsWith("q3,退货时需要保留哪些包装和配件,0.5000,1.0000,1.0000");
        assertThat(lines[5]).endsWith(",true,true,true");
        assertThat(lines[6]).endsWith(",true,false,false");
    }

    @Test
    void returnsZeroMetricsAndHeaderOnlyForEmptyInput() {
        EvalReport report = runner.evaluate(SHOP_ID, List.of());

        assertThat(report).isEqualTo(new EvalReport(0.0d, 0.0d, 0.0d, 0.0d, 0));
        assertThat(runner.toCsv(SHOP_ID, List.of())).isEqualTo(EvalRunner.CSV_HEADER);
    }

    private List<EvalCase> cases() {
        bm25Results.put("七天无理由退货需要满足哪些条件", List.of(
                chunk(101, 1, ScoredChunk.SOURCE_BM25),
                chunk(102, 2, ScoredChunk.SOURCE_BM25)));
        bm25Results.put("发票,怎么开", List.of(chunk(103, 3, ScoredChunk.SOURCE_BM25)));
        bm25Results.put("退货时需要保留哪些包装和配件", List.of(chunk(104, 4, ScoredChunk.SOURCE_BM25)));
        bm25Results.put("商品支持货到付款吗", List.of(
                chunk(105, 7, ScoredChunk.SOURCE_BM25),
                chunk(106, 8, ScoredChunk.SOURCE_BM25)));
        bm25Results.put("可以开电子发票吗", List.of(chunk(107, 9, ScoredChunk.SOURCE_BM25)));

        return List.of(
                new EvalCase("q1", "七天无理由退货需要满足哪些条件", List.of(1L, 2L), false),
                new EvalCase("q2", "发票,怎么开", List.of(3L), false),
                new EvalCase("q3", "退货时需要保留哪些包装和配件", List.of(4L, 5L), false),
                new EvalCase("q4", "商品支持货到付款吗", List.of(6L), false),
                new EvalCase("q5", "你们提供宠物寄养服务吗", List.of(), true),
                new EvalCase("q6", "可以开电子发票吗", List.of(), true));
    }

    private ScoredChunk chunk(long chunkId, long docId, String source) {
        return new ScoredChunk(chunkId, docId, SHOP_ID, "标题", "内容", 0, 0.9d, source);
    }

    private static Offset<Double> within() {
        return Offset.offset(1.0e-9d);
    }
}
