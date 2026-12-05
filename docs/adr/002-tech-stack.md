# ADR-002：技术栈选型

- 状态：已接受
- 日期：2026-12-05
- 决策人：蔡定寿

## 决策一览

| 关注点 | 选择 | 理由 | 备选 |
|---|---|---|---|
| 语言 | Java 21 | 校招主流；虚拟线程可讲 | Java 17 |
| 框架 | Spring Boot 3.5.16 | 生态成熟，锁定 GA | — |
| AI | Spring AI 1.1.8 | ChatClient / Tool Calling / VectorStore 统一抽象，换供应商只改配置 | LangChain4j |
| 主库 | MySQL 8.0 + MyBatis-Plus 3.5.19 | 交易强一致；MyBatis-Plus 提效 | JPA |
| 缓存 | Redis 7 + Caffeine | Lua 原子性 + 本地多级缓存 | — |
| 消息 | Kafka 3.8（KRaft） | 削峰、异步、Outbox；面试常见 | RocketMQ 5.x |
| 检索 | Elasticsearch 8.15 + IK | 中文 BM25 + KNN + RRF 一个引擎搞定 | pgvector + BGE-M3 |
| 前端 | Vue 3 + Vite + TS + Element Plus | 上手快，参考项目也用 Vue | React |
| 可观测 | Micrometer + Prometheus + Grafana | 指标全，看板直观 | SkyWalking |
| 测试 | JUnit 5 + Testcontainers + JMeter | 真实依赖集成测试；JMeter 压测 | Gatling |
| 部署 | Docker Compose | 一键起，面试官可复现 | K8s（过重） |

## 关键取舍

### ES 而不是 Milvus / pgvector

中文检索需要分词，IK 是现成的；BM25 与 KNN 在同一引擎里做 RRF 最省事。代价是内存，Compose 限制 1GB 堆。

### Kafka 而不是 RocketMQ

简历已有 Kafka 叙事，延续一致性；延迟关单用 Redis ZSet + 定时扫描补足。若面试想聊延迟消息，可补充 RocketMQ 对比。

### Spring AI 而不是自己封装 HTTP

Tool Calling、流式、VectorStore 都是标准接口，省 30% 代码；缺点是版本迭代快，因此锁定 GA 版本。

### DeepSeek + SiliconFlow

- 对话：DeepSeek（`deepseek-chat`），OpenAI 兼容接口。
- Embedding：DeepSeek 没有公开的 Embedding 接口，使用 SiliconFlow 的 `BAAI/bge-m3`。
- 两者都通过环境变量注入，仓库不保存密钥。

## 后果

- 依赖版本集中在父 POM 管理，升级只需改一处。
- Spring AI 升级可能带来包名/API 变化，升级前先跑集成测试。
- 本地开发需要 MySQL / Redis / Kafka / ES 四个依赖，CI 只跑编译与单测。
