# LocalMind 优化路线（v1.0.0 基线）

> 基线：`v1.0.0`，126/126 任务、39 个提交、409 个受版本控制文件。
> 后端 495 测试、前端 38 测试、压测 1451 样本 0 非预期错误。
> 本文档记录**现阶段已知问题、优先级、验收标准与版本迭代计划**；后续每个版本按此推进并打 tag。

---

## 1. 问题分级

| 级别 | 定义 | 处理时限 |
|---|---|---|
| **P0** | 阻塞演示/上线，或新环境跑不起来、存在默认安全风险 | 下一个小版本必须修 |
| **P1** | 明显影响可信度或体验，但不阻塞主流程 | 1~2 个版本内 |
| **P2** | 增强项、工程整洁度、可选能力 | 有空再做 |

原则：**先修「别人 clone 下来能不能跑」，再修「跑起来像不像生产」，最后才是「功能多不多」。**

---

## 2. 问题清单

### 2.1 交易与数据一致性

| ID | 问题 | 现状/证据 | 影响 | 级别 | 建议方案 | 验收标准 |
|---|---|---|---|---|---|---|
| T1 | 秒杀压测只用了单账号 | `docs/benchmark/report.md`：B 场景 200 请求全部被限流/防重，未进 Lua | 无法证明去重之外的真实吞吐 | P1 | 造 500 个用户 token，压 `seckill_grab.lua` | 10 库存 / 1000 并发：成功恰 10、`remaining=0`、无 5xx |
| T2 | 对账只打点不自愈 | `SeckillReconcileJob` 发现不一致只记 metric + error 日志 | 超卖/多卖需要人工介入 | P1 | 增加「自动回滚多余订单 + 告警」开关，默认观察模式 | 注入不一致数据后，下一次任务自动修复或明确告警 |
| T3 | 补偿幂等键 24h、DLQ 失败会重投 | `seckill:compensated:*` TTL 1 天；DLQ recoverer 失败重投同 topic | 极端情况下补偿被跳过或循环 | P1 | 幂等键改为「补偿结果」状态机；DLQ 投递加次数上限与死信终态 | 同一消息重复投递 3 次只补偿一次；死信超过阈值进终态表 |
| T4 | 关单依赖 Redis ZSet | `OrderTimeoutJob` 只扫 `order:expire` | Redis 丢数据时订单永不关闭 | P1 | 增加「DB `expire_at` 扫描」兜底任务（低峰、分页） | 清空 ZSet 后，兜底任务仍能把超时单置为 TIMEOUT |
| T5 | 支付是 Mock | `PaymentService.mockCallback` + HMAC | 不能体现真实支付/退款/对账 | P1（简历可接受） | 抽象 `PaymentChannel`，补退款与日对账；README 标注 Mock 边界 | 退款接口 + 对账报表；文档明确「非真实资金」 |
| T6 | 状态转换分散 | 订单/券/秒杀各自判断，无统一守卫 | 新增状态时容易漏分支 | P2 | 抽 `OrderStateMachine`（允许的 from→to + 副作用） | 单测覆盖全部非法转换 |
| T7 | Outbox 锁无续租 | Redis SETNX 锁 + Lua 释放，无 watchdog | 长事务/多实例时可能重复投递 | P2 | 锁续租或改 DB `SELECT ... FOR UPDATE SKIP LOCKED` | 双实例并发发布，事件只发一次 |

### 2.2 AI 链路

| ID | 问题 | 现状/证据 | 影响 | 级别 | 建议方案 | 验收标准 |
|---|---|---|---|---|---|---|
| A1 | 没有真实 key，端到端未验证 | 未配置 `DEEPSEEK_API_KEY` / `SILICONFLOW_API_KEY`，对话走 refusal，Embedding 快速失败 | 演示时「AI 是假的」观感 | **P0** | 提供 key 注入方式（`.env`/启动参数），跑通「上传→索引→问答→引用」 | 真实文档 3 篇、10 个问题，回答带正确引用 |
| A2 | ES 向量检索未实现 | `ElasticKbIndexService.searchByVector` 抛 `UnsupportedOperationException` | 只能内存检索，重启丢索引 | P1 | 实现 ES kNN 写入/查询，补 mapping 与集成测试 | 重启后检索结果不变；1000 chunk 检索 P95 < 200ms |
| A3 | 索引文档缺过滤字段 | `KbChunkEsDocument` 未写 `visibility/effective_at` | 真实 ES 上时间/可见性过滤会召回 0 条 | P1 | 写入时补字段，查询侧对齐 `KbChunkQuerySupport` | ES 模式检索命中率与内存模式一致 |
| A4 | 评测无基线 | `eval/questions.json` 50 题，未产出报告 | 无法证明 RAG 质量 | P1 | 跑基线并写入 `docs/eval/baseline.md`，CI 加阈值 | Top-5 命中率 ≥ 85%，引用准确率 ≥ 80% |
| A5 | 语音是 Noop | `NoopAsrClient/NoopTtsClient` | 只有骨架 | P2 | 接一家 ASR/TTS，或明确标注「可插拔未接」 | 语音问答可跑通一轮 |
| A6 | 长期记忆未落库 | 会话记忆只在 Redis，20 条 + 摘要 | 重启后上下文丢失 | P2 | 摘要写 `ai_conversation.summary`，按需回填 | 重启后追问仍能引用早期结论 |

### 2.3 工程化与 CI

| ID | 问题 | 现状/证据 | 影响 | 级别 | 建议方案 | 验收标准 |
|---|---|---|---|---|---|---|
| E1 | CI 只跑后端 | `.github/workflows/ci.yml` 仅 `mvn verify` | 前端坏了 CI 仍绿 | **P0** | 加 Node job：`npm ci && npm test && npm run build` | PR 上前端失败会红 |
| E2 | 无覆盖率门禁 | 无 JaCoCo | 测试数量不等于覆盖 | P1 | 接 JaCoCo，核心模块行覆盖 ≥ 60% | CI 产出报告并卡阈值 |
| E3 | 无数据库迁移 | `spring.sql.init` + `schema.sql`，改表靠手工 ALTER | 新环境/升级会缺列 | **P0** | 引 Flyway，`V1__init.sql` 对齐现状，后续增量脚本 | 空库启动 + 旧库升级都能成功 |
| E4 | 日志无统一结构 | logback pattern 带 traceId，但无 JSON/脱敏 | 排障靠 grep | P1 | 结构化日志 + 敏感字段脱敏（手机号/身份证） | 日志可被采集，敏感字段打码 |
| E5 | 无依赖漏洞扫描 | 无 Dependabot/OWASP | 依赖风险不可见 | P1 | 开 Dependabot + 每月 `dependency-check` | 高危依赖 0 |
| E6 | 前端无 E2E | 只有 Vitest 单测 | 关键链路回归靠手点 | P2 | Playwright 覆盖「登录→下单→取消」 | 一条 E2E 在 CI 稳定通过 |

### 2.4 安全

| ID | 问题 | 现状/证据 | 影响 | 级别 | 建议方案 | 验收标准 |
|---|---|---|---|---|---|---|
| S1 | JWT 默认密钥可直接启动 | `JwtProperties` 默认开发密钥，仅校验长度 | 部署忘改即被伪造 token | **P0** | 非 dev profile 缺 `JWT_SECRET` 直接启动失败 | `prod` 下无环境变量启动报错 |
| S2 | 语音 WS 免鉴权 | `SecurityConfig` 对 `/ws/voice` permitAll | 任何人可连 | **P0** | 握手校验 token（query/header） | 无 token 握手 401 |
| S3 | 登录无限流/锁定 | 仅全局 `@RateLimit` 未覆盖 auth | 可暴力撞库 | P1 | 按 IP+手机号限流，失败 5 次锁 10 分钟 | 连续失败触发 429 并记录 |
| S4 | refresh token 无轮换/吊销 | 7 天有效，无黑名单 | 泄露后长期可用 | P1 | 轮换 + `jti` 黑名单（Redis） | 旧 refresh 第二次使用失败 |
| S5 | CORS 写死 localhost | `SecurityConfig` 仅放行本机 | 部署后前端跨域失败 | P2 | 配置化 `localmind.cors.allowed-origins` | 配置域名后前端可访问 |
| S6 | 密钥只靠环境变量 | 无 `.env` 校验/文档 | 新同学易漏配 | P2 | 启动自检并打印缺失项（不打印值） | 缺 key 时日志明确提示 |

### 2.5 性能与前端

| ID | 问题 | 现状/证据 | 影响 | 级别 | 建议方案 | 验收标准 |
|---|---|---|---|---|---|---|
| P1 | 主包 1.15 MB | `index-*.js 1,155.33 kB`，Element Plus 全量引入 | 首屏慢 | P1 | 按需引入 EP、`manualChunks` 拆 vendor | 首屏 JS < 500 kB（gzip < 180 kB） |
| P2 | 移动端未适配 | 截图按 1440×1000，无断点验证 | 手机体验差 | P1 | 加 768/480 断点，列表改卡片流 | 375px 下无横向滚动 |
| P3 | 无骨架统一/图片资源 | 部分页有骨架，无商品图 | 观感与 CLS | P2 | 统一 `<Skeleton>` 组件 + 占位图 | 慢网下无布局跳动 |
| P4 | 无静态资源缓存策略 | 未配置 Cache-Control | 重复访问慢 | P2 | Nginx/网关加 hash 长缓存 | 二次访问命中缓存 |

### 2.6 部署与可观测

| ID | 问题 | 现状/证据 | 影响 | 级别 | 建议方案 | 验收标准 |
|---|---|---|---|---|---|---|
| O1 | Compose 未实测 | 本机无 Docker，`deploy/docker-compose.yml` 只做过 YAML 校验 | 别人 clone 后可能起不来 | **P0** | 在 Linux/CI 跑 `docker compose up -d` + 冒烟脚本 | 一条命令起全栈并跑通 smoke |
| O2 | 无监控看板 | 有 Micrometer/Prometheus 端点，无 Grafana | 指标看了个寂寞 | P1 | 提供 `deploy/grafana` dashboard JSON + 告警规则 | 导入即见 QPS/P95/错误率/缓存命中 |
| O3 | 无 readiness 聚合 | 只有 `/actuator/health` | MySQL 挂了仍可能接流量 | P1 | 加 `readiness` group（DB/Redis/Kafka） | 依赖断开时 readiness=DOWN |
| O4 | 无在线 Demo | 用户明确不做 | 招聘方只能看截图 | P2（不做） | 保持截图 + 录屏可选 | — |

### 2.7 文档

| ID | 问题 | 现状/证据 | 影响 | 级别 | 建议方案 | 验收标准 |
|---|---|---|---|---|---|---|
| D1 | 截图缺 AI/商家/管理页 | 6 张全是公开页 | 核心亮点看不到 | P1 | 补 3 张登录态截图（AI 对话/商家中心/管理看板） | README 9 张图 |
| D2 | 使用文档未覆盖 Docker 路径 | USAGE 以 Windows 便携栈为主 | Linux 用户踩坑 | P2 | 补 Docker 章节并实测 | 按文档可起 |
| D3 | ADR 未记录 ES/语音降级 | ADR 只到技术栈 | 决策不可追溯 | P2 | 补 ADR-003（检索降级）、ADR-004（语音可插拔） | 文档与代码一致 |

---

## 3. 版本迭代计划

| 版本 | 主题 | 范围 | 出口标准 |
|---|---|---|---|
| **v1.0.0** | 基线（当前） | 126 任务、交易 + AI + 前端 + 压测 | 已打 tag |
| **v1.1.0** | 可复现与安全 | E1、E3、S1、S2、O1、D2 | 空库 + Compose 一键起；CI 前后端全绿；prod 无默认密钥 |
| **v1.2.0** | AI 真实链路 | A1、A2、A3、A4、D1 | 真实 key 跑通 RAG；ES 检索可用；评测报告入库 |
| **v1.3.0** | 数据与知识库丰富（用户调整范围） | 真实公开商家数据 + 店铺公开字段 + 24 篇内置知识库 + 启动自动建索引 + `shop_id=0` 通用检索 | 5 店 / 14 个新商品 / 24 篇 READY，线上问答带 `[1]` 引用；原性能与体验项（T1/T2/T4/P1/P2/O2）顺延 |
| **v1.4.0** | 深化（可选） | T3、T5、A5、A6、E6 | 支付退款闭环 / 语音 / 长期记忆 / E2E |

每个版本的节奏：**先补测试与文档，再改代码，最后压测回归**；版本号遵循 SemVer，破坏性变更升 minor 并在 CHANGELOG 标注。

> 进度（2026-12-23）：v1.0.0 ✅（tag `v1.0.0`）；v1.1.0 ✅（22/22，见 `docs/tasks/progress.md` 与 `docs/tasks/run-report-v1.1.md`）；v1.2.0 ✅（16/16，真实 DeepSeek 链路 10/10 评测，见 `docs/tasks/ai-eval-v1.2.md`）；v1.3.0 ✅（10/10，真实公开商家信息 + 24 篇知识库，见 `docs/tasks/v1.3.0-tasks.md` 与 `docs/DATA_SOURCES.md`；**本次只做数据与知识库丰富**，性能与体验项顺延至后续版本）。ES 真集群、语义 Embedding（BGE-M3）仍为后续候选：线上暂用确定性 hash 向量。

---

## 4. Git 版本规范

- **分支**：`main` 保持可发布；功能用 `feat/<topic>`，修复用 `fix/<topic>`，合并前 rebase。
- **提交**：Conventional Commits（`feat|fix|docs|test|chore|refactor(scope): subject`），一个提交只做一件事。
- **标签**：annotated tag `vX.Y.Z`，与 `pom.xml` 版本一致；tag 只在发布提交上打。
- **发布清单**：
  1. `mvn -B -ntp verify` + `npm test` + `npm run build` 全绿
  2. CHANGELOG 增加版本段与日期
  3. `pom.xml` 版本号更新（含子模块 parent）
  4. `git tag -a vX.Y.Z -m "..."`
  5. `git push origin main --tags`
- **回滚**：`git revert <commit>` 生成反向提交，不重写已推送历史。

---

## 5. 度量指标（每版对比）

| 指标 | v1.0.0 | 目标 |
|---|---|---|
| 后端测试 | 495 | 每版只增不减 |
| 前端测试 | 38 | ≥ 60 |
| 首屏 JS（gzip） | 383.58 kB | < 180 kB |
| 商品详情 P95 | 3 ms | ≤ 5 ms |
| 下单 P95 | 19 ms | ≤ 30 ms |
| 秒杀成功一致性 | 单账号未验 | 1000 并发 0 超卖 |
| CI 覆盖 | 仅后端 | 前后端 + Compose |

---

## 6. 已知取舍（不视为 bug）

- 不做在线 Demo 与录屏（用户决策），以截图 + 本地一键启动替代。
- 支付为 Mock，不接真实资金渠道。
- 语音为可插拔 Noop，未接商用 ASR/TTS。
- ES 在 v1.0.0 为骨架，默认内存向量库；v1.2.0 补齐。线上 2 GB 机器不部署 ES，v1.3.0 仍用内存向量库 + 启动时由 `DemoKbSeeder` 自动重建索引。
- 线上没有真实 SiliconFlow Key，v1.3.0 使用 `LOCALMIND_AI_EMBEDDING_PROVIDER=hash` 确定性向量完成索引→检索→引用；无语义泛化能力，待配置 `SILICONFLOW_API_KEY` 后切 `spring-ai`（BGE-M3）并重建。
- v1.3.0 商家资料来自公开地图/社区页面的信息整理（采集日期 2026-12-23），未实地核验、非官方合作，价格与营业时间以门店实际为准；不收录电话、评论原文与照片。
- 压测为单机基线，不代表生产容量。
