# LocalMind

> AI 原生本地生活服务平台：能扛秒杀、能查订单、能语音对话的「AI 店长」。

[![CI](https://github.com/yannanfen/localmind/actions/workflows/ci.yml/badge.svg)](https://github.com/yannanfen/localmind/actions/workflows/ci.yml)

> 仓库地址：https://github.com/yannanfen/localmind

## 项目状态

| 阶段 | 内容 | 状态 |
|---|---|---|
| D1 | 多模块骨架、统一返回/异常、Actuator、Compose、CI、ADR | ✅ 已完成 |
| D2 | 账号/商家/店铺/商品、JWT + RBAC、种子数据、OpenAPI | ✅ 已完成 |
| D3–D5 | 券/订单/支付、前端骨架 | 🟡 交易闭环完成；AI/商家页面待做 |
| D6–D10 | 秒杀、Kafka 最终一致、二级缓存、限流、压测 | ✅ 代码完成；压测数字待实测回填 |
| D11–D15 | 知识库、混合检索、SSE 对话、Agent 工具、评测 | 🟡 知识库/检索/对话完成；Agent 进行中，评测待做 |
| D16–D20 | 语音（可选）、可观测、复测、开源发布 | ⏳ 待开始 |

## 简介

LocalMind 不是「上传 PDF 再问答」的 RAG 套壳，而是把 AI 放进交易闭环：

- **静态知识走 RAG**：退换政策、活动规则、商品介绍、FAQ，回答带引用。
- **实时数据走 Tool Calling**：订单、优惠券、库存、预约，Agent 直接调用业务服务。
- **写操作要确认**：发券、预约等敏感动作，前端二次确认，后端幂等 + 审计。

同时保留真实的高并发交易链路：Redis + Lua 原子扣减、Kafka 异步落单、Outbox + 幂等表、二级缓存，用压测与 SQL 对账证明「0 超卖、0 重复」。

## 架构

```mermaid
flowchart LR
    U[用户 / 商家] --> W[Vue 3 Web]
    W -->|HTTPS / SSE / WS| N[Nginx]
    N --> A[LocalMind Server<br/>Spring Boot 3 · Java 21]
    A --> M[(MySQL 8)]
    A --> R[(Redis 7)]
    A --> K[(Kafka 3.8)]
    A --> ES[(Elasticsearch 8.15 + IK)]
    A --> LLM[DeepSeek]
    A --> EMB[SiliconFlow BGE-M3]
    A --> OBS[Prometheus / Grafana]
```

模块化单体，模块之间只通过 Service 接口 + DTO 调用：

| 模块 | 职责 |
|---|---|
| `localmind-common` | 统一返回、错误码、异常、工具类、traceId |
| `localmind-trade` | 用户、商家、店铺、商品、券、秒杀、订单 |
| `localmind-ai` | 知识库、混合检索、Agent、工具、会话、评测 |
| `localmind-admin` | 审核、活动配置、AI 质检、成本看板 |
| `localmind-bootstrap` | 启动、配置、Web 层、Actuator |
| `localmind-web` | Vue 3 前端（D4 加入） |

## 技术栈

| 层 | 选型 |
|---|---|
| 语言 / 运行时 | Java 21 |
| 后端 | Spring Boot 3.5.16 |
| AI | Spring AI 1.1.8（ChatClient / Tool Calling / VectorStore） |
| 数据 | MySQL 8.0 + MyBatis-Plus 3.5.19 |
| 缓存 | Redis 7 + Caffeine |
| 消息 | Kafka 3.8（KRaft） |
| 检索 | Elasticsearch 8.15 + IK |
| 前端 | Vue 3 + Vite + TypeScript + Element Plus |
| 可观测 | Micrometer + Prometheus + Grafana |
| 测试 | JUnit 5 + Testcontainers + JMeter |
| 部署 | Docker Compose |

## 快速开始

前置：JDK 21、Maven 3.9+。

### 方式一：Docker Compose（Linux / macOS / CI）

```bash
cp .env.example .env
docker compose -f deploy/docker-compose.yml up -d
mvn -DskipTests package
java -jar localmind-bootstrap/target/localmind-bootstrap-0.1.0-SNAPSHOT.jar
```

### 方式二：Windows 便携栈（无 Docker）

复用本机 MySQL 8.0 二进制，在 **3307** 起一个独立数据目录的实例，不触碰已有 3306：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev-up.ps1
mvn -DskipTests package
java -jar localmind-bootstrap/target/localmind-bootstrap-0.1.0-SNAPSHOT.jar
```

停止：`scripts/dev-down.ps1`。端口、账号、种子数据与重置方式见
[docs/dev/local-stack.md](docs/dev/local-stack.md)。

验证：

```bash
curl http://localhost:8080/actuator/health      # {"status":"UP"}
curl http://localhost:8080/api/system/info      # 模块与版本
curl http://localhost:8080/api/v1/shops         # 公开店铺列表（含种子店铺）
```

Swagger UI：<http://localhost:8080/swagger-ui.html>

种子账号（仅本地）：

| 角色 | 手机号 | 密码 |
|---|---|---|
| 管理员 | 13800000000 | Admin@123 |
| 商家 | 13900000001 | Merchant@123 |
| 普通用户 | 13700000001 | User@12345 |

> 当前开发机没有 Docker（无 WSL2/Hyper-V），本地依赖使用便携版
> MySQL / Redis / Kafka / Elasticsearch；MySQL 3307 已可用，Redis/Kafka/ES
> 脚本随 D5/D7/D11 补齐。Docker Compose 仍是面向 Linux/macOS 与 CI 的标准方式。

## 目录结构

```text
localmind/
├─ pom.xml
├─ localmind-common/
├─ localmind-trade/
├─ localmind-ai/
├─ localmind-admin/
├─ localmind-bootstrap/
├─ localmind-web/          # D4
├─ deploy/
│  └─ docker-compose.yml
├─ docs/
│  └─ adr/
├─ scripts/                # 本地依赖与压测脚本
├─ .github/workflows/ci.yml
└─ README.md
```

## 路线图

| 周 | 目标 |
|---|---|
| W1 | 基建 + 交易域 + 前端骨架 |
| W2 | 秒杀 + 缓存 + Kafka + 压测基线 |
| W3 | RAG + Agent + SSE + 聊天页 |
| W4 | 语音（可选）+ 可观测 + 复测 + 开源 |
| W5 | buffer：修 bug、补测试、在线部署（可选） |

详细任务清单见设计文档 `01-localmind.md` 第 12 节（该文档不随仓库发布）。

## 文档

- [ADR-001 模块化单体](docs/adr/001-modular-monolith.md)
- [ADR-002 技术栈](docs/adr/002-tech-stack.md)

## License

[MIT](LICENSE)
