package com.localmind.ai.agent;

/**
 * 待确认的写操作（AI-28/AI-29）。
 *
 * <p>模型只负责生成这条“确认请求”，真正的落库发生在用户显式确认之后
 * （{@code POST /api/v1/ai/actions/{id}/confirm}）。整条记录以 JSON 存在 Redis，
 * 5 分钟后自动过期。
 *
 * <p>时间统一用 ISO-8601 字符串保存，避免 Redis 序列化器对 JavaTime 的额外配置依赖。
 *
 * @param id        确认请求 ID（{@code pa_} 前缀 + UUID）
 * @param userId    发起用户，确认时用于归属校验
 * @param shopId    目标店铺
 * @param partySize 就餐人数
 * @param arriveAt  到店时间（ISO-8601，本地时区）
 * @param remark    备注，可为 {@code null}
 * @param createdAt 创建时间（ISO-8601）
 */
public record PendingAction(String id, Long userId, Long shopId, Integer partySize,
                            String arriveAt, String remark, String createdAt) {
}
