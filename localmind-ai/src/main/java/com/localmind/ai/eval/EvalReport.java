package com.localmind.ai.eval;

/**
 * 评测聚合结果（AI-34）。
 *
 * <p>Recall@5 / MRR@5 / 引用准确率只在 {@code expectedDocIds} 非空的用例上取平均；
 * 拒答准确率在全部用例上统计。指标范围为 0~1。
 *
 * @param recallAt5        命中期望文档的比例均值
 * @param mrr              首个命中期望文档的倒数排名均值
 * @param citationAccuracy Top5 中属于期望文档的比例均值
 * @param refusalAccuracy  拒答判断正确率
 * @param total            用例总数
 */
public record EvalReport(double recallAt5,
                         double mrr,
                         double citationAccuracy,
                         double refusalAccuracy,
                         int total) {
}
