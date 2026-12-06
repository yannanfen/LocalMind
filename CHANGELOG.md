# Changelog

所有重要变更记录在此文件，格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。
版本号遵循 [SemVer](https://semver.org/lang/zh-CN/)。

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
