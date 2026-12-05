package com.localmind.ai.eval;

import java.util.List;

/**
 * 单条评测用例（AI-34）。
 *
 * @param id              用例编号，如 {@code q01}
 * @param question        中文问题
 * @param expectedDocIds  期望命中的知识文档 ID；拒答用例可为空
 * @param shouldRefuse    是否应当拒答
 */
public record EvalCase(String id,
                       String question,
                       List<Long> expectedDocIds,
                       boolean shouldRefuse) {

    public EvalCase {
        expectedDocIds = expectedDocIds == null ? List.of() : List.copyOf(expectedDocIds);
    }
}
