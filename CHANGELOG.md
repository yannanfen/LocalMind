# Changelog

所有重要变更记录在此文件，格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。
版本号遵循 [SemVer](https://semver.org/lang/zh-CN/)。

## [1.3.1] - 2026-12-23

补丁版本：修复全新数据库首次启动的种子顺序与 CI compose 环境的向量开关。

### Fixed

- **全新数据库首次启动的种子顺序**：`DataInitializer` 增加 `@Order(0)`，确保先于 `@Order(100)` 的 `DataEnrichmentInitializer` 执行。
  此前新库会先创建 4 家新增商家并占用 shop id 1–4，示例店「阿香米线」变成 id 5 且 enrich 阶段找不到它，
  导致店铺顺序与线上不一致、其 4 篇知识库文档缺失（新库只有 20 篇 READY）。修复后新库与已上线库一致：
  shop id 1 为阿香米线，5 店 / 17 商品 / 24 篇 READY。
- **dev compose 向量开关**：`deploy/docker-compose.yml` 的 app 环境增加 `LOCALMIND_AI_EMBEDDING_PROVIDER: ${LOCALMIND_AI_EMBEDDING_PROVIDER:-hash}`。
  此前 CI compose job 只把 `.env` 用于插值、未把该变量传入容器，默认 `spring-ai` 使用占位 `SILICONFLOW_API_KEY`
  调用 SiliconFlow 收到 HTTP 401 并逐篇重试，20 篇文档导入阻塞超过 smoke 的 30 秒等待窗口，
  `admin-login` 在管理员种子写入前只拿到 HTTP 401。
- **CI 失败诊断**：`.github/workflows/ci.yml` 的失败日志转储改为只输出 app 服务最近 500 行（原 `--tail=300` 被 kafka/Elasticsearch 日志淹没）。
- 新增回归测试 `SeedInitializerOrderTest`；本地 `mvn -B -ntp verify` 576 个后端测试通过（common 7 / trade 248 / ai 281 / bootstrap 40）。

## [1.3.0] - 2026-12-23

数据与知识库丰富版本：只新增真实公开商家资料、店铺公开展示字段与内置知识库，不改交易/AI 主链路。

### Added

- **真实公开商家数据**：新增 4 家厦门集美软件园三期一带的公开信息商家（无法出品咖啡、尊宝比萨、西北牛骨汤拉面、老街称盘麻辣烫），
  共 14 个新商品（公开参考价）；与初始演示示例店合计 5 家店。公开信息整理、仅供演示参考，详见 `docs/DATA_SOURCES.md`。
- Flyway `V3__shop_public_profile.sql`：`shop` 增加 `business_hours`、`avg_price`、`signature_dishes`、`source_url`、`source_collected_at`（可空）；
  `Shop`/`ShopResponse` 与前端 `Shop` 类型、店铺详情页展示营业时间/人均/招牌菜/来源/采集日期与免责声明（`ShopRequest` 不变）。
- `demo/demo-data.json` 数据清单 + `DataEnrichmentInitializer` 幂等种子（4 个演示商家账号 `13900000011`–`13900000014`、4 家新店、14 个新商品）；
  管理员/用户/商家初始密码与 `DataInitializer` 校验逻辑不变。
- 24 篇内置知识库 Markdown：5 店 × 4 篇 + 4 篇平台通用（`shopId=0`）；`DemoKbSeeder` 在应用启动后逐篇幂等上传并同步重建内存索引
  （复用已有 `(shopId, title)` 文档，逐篇 try/catch，重启容器后自动恢复可检索）。
- memory 模式 BM25 与向量检索纳入 `shop_id=0` 平台通用分块并按 `chunkId` 去重（跨店隔离与 `shopId=null` 行为不变）。
- `docs/DATA_SOURCES.md`：来源链接、采集日期（2026-12-23）、参考价口径与免责声明；`docs/tasks/{prompt-v1.3.0.md,v1.3.0-tasks.md}`。
- 测试：`DemoDataCatalogTest`、`PlatformDocMemorySearchTest`，Flyway/集成测试覆盖 V3 新列；后端 575 个、前端 38 个测试全部通过。

### Changed

- 版本号升为 `1.3.0`（poms、OpenApiConfig、`application.yml` info、前端 package.json/package-lock、脚本与文档示例 jar 名）。
- `deploy/docker-compose.prod.yml`、`deploy/runtime.conf.example` 增加 `LOCALMIND_AI_EMBEDDING_PROVIDER`（线上使用 `hash`）；
  README / USAGE / DEPLOYMENT / OPTIMIZATION 更新 v1.3 数据、知识库演示与已知限制。

### Known limitations

- 线上无真实 SiliconFlow Key，使用确定性 hash 向量（无语义泛化能力）；配置 `SILICONFLOW_API_KEY` 后切 `spring-ai`（BGE-M3）并重建索引。
- 公开资料未实地核验，价格/营业时间可能变化；不包含电话、评论原文与照片。

## [Unreleased]

### Added

- **单机演示部署**（`deploy` 分支）：`deploy/docker-compose.prod.yml`（MySQL/Redis/Kafka/App，2C2G 资源限额）、
  `deploy/nginx/localmind.http.conf`（80 公网入口 + 18080 备用：静态站 + `/api` 反代 + SSE 关闭缓冲）、
  `deploy/scripts/{deploy,rollback,healthcheck,backup-mysql}.sh`、`deploy/runtime.conf.example`、
  `.github/workflows/deploy.yml`（push main / 手动触发，待配置 Secrets）。
- `docs/DEPLOYMENT.md`：架构、目录布局、手动发布/回滚、备份与健康巡检 cron、云防火墙、踩坑记录、验收结果。
- 演示环境可注入的前端变量 `VITE_DEMO_PHONE` / `VITE_DEMO_PASSWORD`（仅构建期，不提交密码）。
- 种子账号密码可通过 `SEED_ADMIN_PASSWORD` / `SEED_MERCHANT_PASSWORD` / `SEED_USER_PASSWORD` 覆盖；**管理员初始手机号与密码改为无默认值**，必须由部署者通过 `SEED_ADMIN_PHONE` / `SEED_ADMIN_PASSWORD` 设置（否则 seed 启用时启动失败）。
- `docs/AI_DEPLOY_PROMPT.md` 与 README「让 AI 直接部署」：可复制给 AI 编程助手的完整部署 Prompt。

### Changed

- README 增加在线演示入口、部署手册链接、部署相关目录结构。
- GitHub Actions 自动部署已启用并完成首次成功运行；清理了旧的 `v1.0.0` / `v1.1.0` 标签与过期 artifacts。

### Security

- 移除代码、脚本与文档中的管理员默认手机号/密码；`DataInitializer` 启动时校验部署者提供的管理员凭据。
- 冒烟脚本 `scripts/smoke.sh` / `scripts/smoke.ps1` 不再内置管理员凭据，改为读取 `SEED_ADMIN_PHONE` / `SEED_ADMIN_PASSWORD` 环境变量。
- Compose（dev/prod）要求显式传入管理员初始账号；CI compose job 每次运行生成随机临时管理员密码。

## [1.2.0] - 2026-12-06

AI 真实链路版本：DeepSeek 真实对话跑通，知识库与实时工具双通道并存，token 预算可观测、可拦截，真实 API 评测 10/10。

### Added

- **真实对话**：`ChatClientConfig` 从 `DEEPSEEK_API_KEY`/`DEEPSEEK_BASE_URL`/`DEEPSEEK_MODEL` 构造 `@Primary` 模型；
  `JdkClientHttpConnector` 改用系统 DNS 并设 10s 建连超时（规避部分 Windows 网络下 Reactor Netty 的 DNS 超时）。
- **token 预算**：`AiBudgetService`（Redis `ai:budget:total` + DB 兜底）、`UsageExtractor`/`TokenUsage` 记录真实或估算 usage，
  `V2__ai_budget.sql` 为 `ai_usage` 增加 `total_tokens`/`estimated`；达到 800k 告警、900k 返回 429。
- **双通道**：知识库无证据但问题涉及实时数据时，`ChatService` 走工具通道，模型可调用 `queryOrder`/`listUserCoupons`/
  `recommendProducts`/`createBooking`；工具无结果再拒答。提示词明确「先调工具、禁止编造」。
- **韧性**：`SpringAiChatCompletionAdapter` 60s 超时、5xx 固定退避重试 1 次、4xx 直接映射、已出首 chunk 不重试。
- **验证资产**：`RealChatIT`（真实 API、无 Key 自动跳过）、`ChatAdapterResilienceTest`（本地 HttpServer）、
  `scripts/ai-chat-smoke.ps1`、`scripts/ai-usage.ps1`、评测报告 `docs/tasks/ai-eval-v1.2.md`。

### Changed

- 版本号由 `1.1.0` 升为 `1.2.0`，jar 名同步为 `localmind-bootstrap-1.2.0.jar`。
- 默认 `localmind.ai.embedding.provider=hash`（确定性哈希，离线可测）；生产可切 `openai`（SiliconFlow `BAAI/bge-m3`）。

### Known limitations

- Elasticsearch 真集群与语义 Embedding 未在本轮回归，仍默认内存向量库；列为 v1.3 候选。
- 流式 usage 依赖服务端返回 `stream_options.include_usage`，缺失时按字符估算并标记 `estimated=true`。

## [1.1.0] - 2026-12-06

可复现与安全版本：空库可由 Flyway 自动建到 V1，Docker Compose 一键起全栈并通过冒烟，生产档不再有 JWT 默认密钥，语音 WebSocket 必须携带 access token。

### Added

- **数据库**：Flyway 接管建表，`V1__baseline.sql`（20 张表，来自真实库 dump）；删除应用运行时 `schema.sql`；
  `FlywayMigrationTest` 覆盖空库迁移、幂等与存量库 baseline。
- **部署**：多阶段 `Dockerfile`（Maven 构建 + JRE 运行、非 root、TCP 健康检查）；`deploy/docker-compose.yml`
  新增 `app` 服务（`--profile app`）与容器网络地址变量；`scripts/smoke.sh` 跨平台冒烟；
  CI 新增 `compose` job（构建镜像、起栈、跑冒烟）。
- **安全**：`JWT_SECRET` 在 base/prod 档无默认值，dev/test 档才注入开发/测试密钥，`spring.profiles.default=dev`；
  `/ws/voice` 握手校验 `?token=` 或 `Authorization: Bearer`，失败 401，Handler 只信 session attributes。

### Changed

- CI backend 增加 MySQL 8.0 + Redis 7 service 与「MySQL 就绪」等待步骤，新增 frontend job（`npm ci`/`npm test`/`npm run build`）。
- 应用数据源、Redis、Kafka、ES 地址支持 `MYSQL_HOST`/`REDIS_HOST`/`KAFKA_BOOTSTRAP`/`ES_URIS` 环境变量，容器与宿主机共用一份配置。
- 版本号由 `1.0.0` 升为 `1.1.0`，jar 名同步为 `localmind-bootstrap-1.1.0.jar`。

### Fixed

- CI 首次接入 MySQL service 时 `LocalMindApplicationTests` 偶发 `Connection refused`（service 初始化阶段短暂重启），
  通过容器内 `mysqladmin ping` 等待步骤消除。

## [1.0.0] - 2026-12-06

首个可运行、可演示、可压测的完整版本；126/126 任务完成，后端 495 测试、前端 38 测试全绿。

### Added

- **交易域**：优惠券模板/领取/使用/释放/过期；订单创建（库存、券、金额、Outbox、延迟队列）、
  详情/列表/取消/超时关单；Mock 支付（HMAC 校验、幂等回调）；秒杀活动、Lua 原子抢购、
  Kafka 异步落单、补偿/死信/对账；多级缓存、布隆过滤器、限流、幂等、Outbox 发布与交易 Facade。
- **AI 域**：知识库上传/解析/父子分块/Embedding/索引；BM25 + KNN + RRF 混合检索；
  引用与拒答（`NO_EVIDENCE`/`LOW_CONFIDENCE`）；SSE 流式对话、会话与消息持久化、点踩反馈；
  Agent 四工具（订单/券/推荐/预约）与写操作二次确认、工具审计；语音 WebSocket 骨架；
  评测集 50 题与 Runner；AI 用量、TTFT、工具调用指标。
- **管理端**：经营看板、AI 用量、审计日志、商家审核（带前后快照）。
- **前端**：Vue 3 + Vite + TS 严格模式；C 端首页/店铺/商品/购物车/下单/秒杀/订单/AI 助手；
  商家中心（商品/营销/知识库/看板）；管理后台；Vitest 单测。
- **工程**：便携依赖栈脚本（MySQL 3307 / Redis 6379 / Kafka 9092）、一键冒烟脚本、
  JMeter 压测脚本与实测报告、6 张界面截图、使用文档（含执行位置）、优化路线文档。
- **测试**：后端 495（含券/订单真实 MySQL + Redis 集成测试）、前端 38；ArchUnit 架构约束。

### Changed

- 默认端口统一为 **18080**（原 8080），前端 Vite 代理同步。
- 版本号由 `0.1.0-SNAPSHOT` 升为 `1.0.0`，jar 名同步为 `localmind-bootstrap-1.0.0.jar`。

### Fixed

- 券并发领取重复插入唯一键、订单取消与支付竞态、重复回调、超时关单重复取消等边界。
- 修复 Get-Content 默认 ANSI 导致的源码中文损坏、JMX 中文字符串导致的 XML 非法、
  Kafka 容器内 topic 工具路径等环境问题。

## [0.1.0] - 2026-12-05

### Added

- Maven 多模块骨架：common / trade / ai / admin / bootstrap。
- 统一返回体 `ApiResponse`、错误码 `ErrorCode`、业务异常 `BizException`、全局异常处理。
- Actuator 健康检查与 Prometheus 端点，`/api/system/info` 冒烟接口。
- `deploy/docker-compose.yml`：MySQL 8 / Redis 7 / Kafka 3.8 / Elasticsearch 8.15。
- GitHub Actions CI（JDK 21 + Maven verify）。
- ADR-001 模块化单体、ADR-002 技术栈。
- MIT License、`.env.example`、`.gitignore`、`.editorconfig`。
