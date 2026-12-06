# v1.2 执行记录（AI 真实链路）

> 基线 `v1.1.0`（`437cdb2`），分支 `v1.2`，回退 tag `v1.2-base`。
> 预算：真实 DeepSeek 调用累计 ≤ 900,000 tokens（`ai_usage` prompt+completion）；800k 告警。

| 时间 | 任务 | 提交 | 验证 | 备注 |
|---|---|---|---|---|
| 2026-12-06 | 基线 | `437cdb2` | v1.1.0 CI 三 job 绿 | 本轮起点 |
| 2026-12-06 | Key 连通性 | — | `POST /chat/completions` 200，usage total=10 | 模型返回 `deepseek-flash`，Key 有效 |
| 2026-12-06 | 计划/Prompt | — | `docs/tasks/v1.2-plan.md`、`prompt-v1.2.md` | 16 条任务 |
| 2026-12-06 | VR-01~08 配置/预算/假向量 RAG | `3a29f00` | `mvn verify` 通过；本地 `flyway_schema_history` 0/1/2 | ai 271 测试 |
| 2026-12-06 | VR-09 真实集成测试 | `0c56ef4` | `RealChatIT` 3/3 通过（真实 API，6.5 s） | 需 `-Dtest=RealChatIT` |
| 2026-12-06 | VR-10 工具调用 | `0c56ef4` | `queryOrder`/`listUserCoupons` 命中，审计 12 行；越权被拒 | 双通道回退修复 |
| 2026-12-06 | VR-11 韧性 | `0c56ef4` | `ChatAdapterResilienceTest` 5/5；AI 全量 276 绿 | 60 s 超时、5xx 重试 1 次、已出首 chunk 不重试 |
| 2026-12-06 | VR-12 冒烟脚本 | `0c56ef4` | `scripts/ai-chat-smoke.ps1` 首 token 738 ms、exit 0 | 接受 done 后的 curl 18 |
| 2026-12-06 | VR-13 评测 | 本文件同提交 | 10/10、平均 804 ms、13,489 tokens | 见 `ai-eval-v1.2.md` |
| 2026-12-06 | VR-14 预算报告 | 本文件同提交 | 累计 51,350 / 900,000（5.7%） | `ai_usage` 39 行 |

## 预算台账

| 日期 | 场景 | prompt | completion | total | 累计 |
|---|---|---|---|---|---|
| 2026-12-06 | Key 连通性 ping | 5 | 5 | 10 | 10 |
| 2026-12-06 | 手工冒烟 6 次（RAG/工具/越权/脚本） | ≈3,200 | ≈600 | ≈3,800 | ≈3,810 |
| 2026-12-06 | 首轮评测 10 题 | 12,946 | 594 | 13,540 | ≈17,350 |
| 2026-12-06 | 正式评测 10 题（限流间隔） | 12,873 | 616 | 13,489 | ≈30,839 |
| 2026-12-06 | 早期占位/调试调用 12 次 | ≈19,800 | ≈700 | ≈20,511 | **51,350** |

> 口径：`ai_usage` 的 `prompt_tokens + completion_tokens`；`estimated=0` 表示均为服务端真实 usage。
> 剩余预算 848,650 tokens；达到 800k 告警、900k 硬停（`AiBudgetService`）。

## 发布记录

| 日期 | 任务 | 结果 | 验证 |
|---|---|---|---|
| 2026-12-06 | VR-15 文档 | README/USAGE/OPTIMIZATION/CHANGELOG 更新到 1.2.0 | 文档审阅 |
| 2026-12-06 | VR-16 发布 | 版本 1.2.0、tag `v1.2.0` | `mvn clean verify` 563 绿、`npm test` 38、`npm run build` |