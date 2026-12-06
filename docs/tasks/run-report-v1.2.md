# v1.2 执行记录（AI 真实链路）

> 基线 `v1.1.0`（`437cdb2`），分支 `v1.2`，回退 tag `v1.2-base`。
> 预算：真实 DeepSeek 调用累计 ≤ 900,000 tokens（`ai_usage` prompt+completion）；800k 告警。

| 时间 | 任务 | 提交 | 验证 | 备注 |
|---|---|---|---|---|
| 2026-12-06 | 基线 | `437cdb2` | v1.1.0 CI 三 job 绿 | 本轮起点 |
| 2026-12-06 | Key 连通性 | — | `POST /chat/completions` 200，usage total=10 | 模型返回 `deepseek-flash`，Key 有效 |
| 2026-12-06 | 计划/Prompt | — | `docs/tasks/v1.2-plan.md`、`prompt-v1.2.md` | 16 条任务 |

## 预算台账

| 日期 | 场景 | prompt | completion | total | 累计 |
|---|---|---|---|---|---|
| 2026-12-06 | Key 连通性 ping | 5 | 5 | 10 | 10 |

> 其余真实调用由 `ai_usage` 汇总；本表随任务更新。
