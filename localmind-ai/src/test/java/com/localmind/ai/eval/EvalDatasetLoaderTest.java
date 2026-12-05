package com.localmind.ai.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link EvalDatasetLoader} 单元测试（AI-34）。
 *
 * <p>校验 classpath 下的 50 条中文评测集：数量、拒答比例、字段完整性。离线执行。
 */
class EvalDatasetLoaderTest {

    private final EvalDatasetLoader loader = new EvalDatasetLoader(new ObjectMapper());

    @Test
    void loadsFiftyCasesFromClasspath() {
        List<EvalCase> cases = loader.load();

        assertThat(cases).hasSize(50);
        assertThat(cases).extracting(EvalCase::id).doesNotHaveDuplicates();
        assertThat(cases).allSatisfy(evalCase -> {
            assertThat(evalCase.id()).isNotBlank();
            assertThat(evalCase.question()).isNotBlank();
        });
    }

    @Test
    void refusalCasesAreAboutEightAndCarryNoExpectedDocs() {
        List<EvalCase> cases = loader.load();
        List<EvalCase> refusals = cases.stream().filter(EvalCase::shouldRefuse).toList();

        assertThat(refusals).hasSize(8);
        assertThat(refusals).allSatisfy(evalCase ->
                assertThat(evalCase.expectedDocIds()).isEmpty());
        assertThat(cases.stream()
                .filter(evalCase -> !evalCase.shouldRefuse())
                .allMatch(evalCase -> !evalCase.expectedDocIds().isEmpty())).isTrue();
    }

    @Test
    void expectedDocIdsStayWithinDatasetRange() {
        List<EvalCase> cases = loader.load();

        assertThat(cases.stream()
                .flatMap(evalCase -> evalCase.expectedDocIds().stream())
                .allMatch(docId -> docId >= 1L && docId <= 10L)).isTrue();
    }
}
