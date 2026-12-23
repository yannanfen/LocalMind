# LocalMind

> AI 原生本地生活服务平台：能扛秒杀、能查订单、能语音对话的「AI 店长」。

[![CI](https://github.com/yannanfen/LocalMind/actions/workflows/ci.yml/badge.svg)](https://github.com/yannanfen/LocalMind/actions/workflows/ci.yml)

> 仓库地址：https://github.com/yannanfen/LocalMind

**当前版本：v1.3.1**（v1.3.0 真实公开商家数据与知识库丰富：5 家店 / 14 个新商品 / 24 篇内置文档；v1.3.1 修复全新数据库种子顺序与 CI compose 向量开关；AI 真实链路：DeepSeek 对话、双通道 RAG + 工具调用、token 预算守卫、韧性重试；评测 10/10）

> 🌐 **在线演示**：<http://175.178.217.36>（腾讯云 2C2G 单机，v1.3.1 已部署，登录页展示演示账号；80 端口已公网验证）。
> 部署与运维细节见 [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md)。

## 项目状态

| 阶段 | 内容 | 状态 |
|---|---|---|
| D1 | 多模块骨架、统一返回/异常、Actuator、Compose、CI、ADR | ✅ 已完成 |
| D2 | 账号/商家/店铺/商品、JWT + RBAC、种子数据、OpenAPI | ✅ 已完成 |
| D3–D5 | 券/订单/支付、前端骨架与 C 端页面 | ✅ 已完成 |
| D6–D10 | 秒杀、Kafka 最终一致、二级缓存、限流、压测脚本 | ✅ 已完成（单机基线见压测报告） |
| D11–D15 | 知识库、混合检索、SSE 对话、Agent 工具、评测集 | ✅ 已完成 |
| D16–D20 | 语音骨架、可观测、管理端、截图与开源材料 | ✅ 已完成（ASR/TTS 为可替换骨架） |

后端 576 个测试、前端 38 个测试全部通过；详见[测试](#测试)。

## 简介

LocalMind 不是「上传 PDF 再问答」的 RAG 套壳，而是把 AI 放进交易闭环：

- **静态知识走 RAG**：退换政策、活动规则、商品介绍、FAQ，回答带引用。
- **实时数据走 Tool Calling**：订单、优惠券、库存、预约，Agent 直接调用业务服务。
- **写操作要确认**：发券、预约等敏感动作，前端二次确认，后端幂等 + 审计。

同时保留真实的高并发交易链路：Redis + Lua 原子扣减、Kafka 异步落单、Outbox + 幂等表、二级缓存，用压测与 SQL 对账证明「0 超卖、0 重复」。

## 界面

| 首页 | 店铺 |
|---|---|
| ![首页](docs/screenshots/home.png) | ![店铺](docs/screenshots/shop.png) |

| 商品 | 秒杀 |
|---|---|
| ![商品](docs/screenshots/product.png) | ![秒杀](docs/screenshots/seckill.png) |

| 购物车 | 登录 |
|---|---|
| ![购物车](docs/screenshots/cart.png) | ![登录](docs/screenshots/login.png) |

> 截图由无头浏览器对本地运行的前后端实拍；秒杀页为 9.9 元/50 份的演示活动。

## 使用案例

四个能直接跑通的端到端场景（完整命令与「执行位置」见 [docs/USAGE.md](docs/USAGE.md#46-端到端使用案例)）。

> 下面示例中的用户/商家密码仅为本地 dev 默认值；管理员账号**没有默认值**，由你启动时通过 `SEED_ADMIN_PHONE` / `SEED_ADMIN_PASSWORD` 设置（见[快速开始](#快速开始)）。在线演示环境使用随机种子密码，登录页会自动填充演示账号。

**1. 用户点单：浏览 → 下单 → 取消回补**

登录 `13700000001 / User@12345` → 首页选「阿香米线」→ 商品加购 → 结算下单 → 订单页取消。取消后库存回补、优惠券回到未使用、Redis 延迟队列移除，`orders.status=CANCELLED`。

**2. 秒杀：Lua 原子扣减 + Kafka 异步落单**

秒杀页点「立即抢购」→ 接口返回 `QUEUED` → Kafka `seckill-order` 消费 → 订单出现在「我的订单」。同一用户重复抢返回 `40900 请勿重复抢购`，售罄返回 `已售罄`，高峰期限流返回 `42900`。

**3. AI 店小二：RAG 引用 + 工具调用 + 写操作确认**

商家在后台上传菜单/政策文档 → 用户在「AI 助手」问「有什么招牌菜、能预约吗」→ 回答带 `[1]` 引用；问「我的订单到哪了」走 `queryOrder` 工具；说「帮我预约今晚 7 点 2 人」生成待确认动作，用户点确认后才落 `shop_booking`，全过程写 `ai_tool_audit`。

**4. 商家与平台：上架 → 审核 → 看板**

商家登录 `13900000001 / Merchant@123` 在商家中心新建商品/发券/建秒杀；管理员使用你通过 `SEED_ADMIN_PHONE` / `SEED_ADMIN_PASSWORD` 设置的账号登录，在管理后台审核商家、查看 AI 用量与审计日志、看经营看板。

## 真实商家数据与知识库（v1.3）

v1.3.0 聚焦**数据与知识库丰富**（不改交易与 AI 主链路）：

- **5 家店铺 / 14 个新商品**：1 家初始演示示例店（阿香米线，不声称真实）+ 4 家来自厦门集美软件园三期一带的公开信息商家：
  **无法出品咖啡（软三B区店）**、**尊宝比萨（集美软件园店）**、**西北牛骨汤拉面（软三店）**、**老街称盘麻辣烫**。
  公开参考价、地址、营业时间、人均、招牌菜与来源日期见店铺详情页与 [docs/DATA_SOURCES.md](docs/DATA_SOURCES.md)。
  所有数据为公开信息整理，**仅供演示参考、非官方合作、以门店实际为准**；不收录电话/评论/照片。
- **公开资料字段**：Flyway `V3__shop_public_profile.sql` 给 `shop` 增加 `business_hours`、`avg_price`、
  `signature_dishes`、`source_url`、`source_collected_at`（可空，旧数据兼容）；前端店铺详情页展示并带免责声明。
- **24 篇内置知识库**：每个店铺 4 篇（概览/到店、菜单与参考价、推荐点单、常见问答）+ 4 篇平台通用
  （下单、优惠券、秒杀、支付/取消/售后，`shop_id=0`）。`DemoKbSeeder` 在应用启动后按 `(shopId, title)` 幂等导入并同步重建内存索引
  （逐篇容错，重启容器后自动恢复）；memory 模式的 BM25 与向量检索会把 `shop_id=0` 的通用分块并入当前店铺结果（按 `chunkId` 去重），跨店隔离不变。
- **可尝试的提问**（店铺 AI 助手）：「尊宝比萨有什么推荐菜，多少钱」「老街称盘麻辣烫怎么计价」「未支付订单多久会自动取消」
  「西北牛骨汤拉面的营业时间和人均是多少」。回答会带 `[1]` 知识库引用。
- **向量说明**：线上没有真实 SiliconFlow Key，v1.3.0 用 `LOCALMIND_AI_EMBEDDING_PROVIDER=hash`（确定性 1024 维哈希向量，无外网依赖）完成索引→检索→引用；
  它只保证流程可演示、字面/关键词近似可用，**语义泛化能力有限**。配置 `SILICONFLOW_API_KEY` 后把 provider 切到 `spring-ai`（BGE-M3）并重建索引即可升级。

数据口径、来源链接与采集日期见 [docs/DATA_SOURCES.md](docs/DATA_SOURCES.md)。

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
| `localmind-common` | 统一返回、错误码、异常、traceId、JWT、多级缓存与限流切面 |
| `localmind-trade` | 用户、商家、店铺、商品、券、秒杀、订单、支付、Outbox |
| `localmind-ai` | 知识库、混合检索、SSE 对话、Agent 工具、语音骨架、评测 |
| `localmind-admin` | 商家审核、AI 用量、仪表盘、审计日志 |
| `localmind-bootstrap` | 启动、配置、Web 层、Actuator |
| `localmind-web` | Vue 3 + TypeScript 前端 |

## 技术栈

| 层 | 选型 |
|---|---|
| 语言 / 运行时 | Java 21 |
| 后端 | Spring Boot 3.5.16 |
| AI | Spring AI 1.1.8（ChatClient / Tool Calling / Embedding） |
| 数据 | MySQL 8.0 + MyBatis-Plus 3.5.19 |
| 缓存 | Redis 7 + Caffeine |
| 消息 | Kafka 3.8（KRaft） |
| 检索 | Elasticsearch 8.15 + IK |
| 前端 | Vue 3.5 + Vite 6 + TypeScript + Element Plus |
| 可观测 | Micrometer + Prometheus + Grafana |
| 测试 | JUnit 5 + Mockito + ArchUnit + Vitest + JMeter |
| 部署 | Nginx + Docker Compose 单机演示（4 容器）/ 本地 Windows 便携栈 |

## 快速开始

前置：JDK 21、Maven 3.9+（前端另需 Node 20+）。

### 方式一：Docker Compose 全栈（Linux / macOS / CI）

一次构建后端镜像，并把 MySQL / Redis / Kafka / Elasticsearch 一起拉起：

```bash
cp .env.example .env
# 编辑 .env：填写 JWT_SECRET（>=32 字节，生成示例：openssl rand -base64 48）
# 以及管理员初始账号 SEED_ADMIN_PHONE（你的 11 位手机号）、SEED_ADMIN_PASSWORD（>=8 位，自选，无默认值）
docker compose --env-file .env -f deploy/docker-compose.yml --profile app up -d --build
export SEED_ADMIN_PHONE='<你写入 .env 的管理员手机号>'
export SEED_ADMIN_PASSWORD='<你写入 .env 的管理员密码>'
bash scripts/smoke.sh http://127.0.0.1:18080
```

镜像首次构建要下载 Maven 依赖，约 **5–10 分钟**；之后复用层缓存会快很多。
`app` 服务使用 `dev` profile 并显式注入 `.env` 中的 `JWT_SECRET`：演示需要种子账号，
而 `prod` profile 会强制 `seed=false`；生产部署请切到 `prod` 并关闭种子。

- 应用与 Swagger：<http://localhost:18080/swagger-ui.html>
- 健康检查：<http://localhost:18080/actuator/health>
- 只起依赖、后端仍在本机跑 jar：`docker compose --env-file .env -f deploy/docker-compose.yml up -d`（`.env` 仍需填 `JWT_SECRET` 与 `SEED_ADMIN_PHONE` / `SEED_ADMIN_PASSWORD`，compose 会插值整个文件）
- 停止并清空数据：`docker compose --env-file .env -f deploy/docker-compose.yml --profile app down -v`

> `--env-file .env` 不能省：compose 文件在 `deploy/` 下，默认只会找 `deploy/.env`；
> 显式指定后才会读取仓库根的 `.env`。

### 方式二：Windows 便携栈（无 Docker）

复用本机 MySQL 8.0 二进制，在 **3307** 起一个独立数据目录的实例，不触碰已有 3306；
Redis 6379、Kafka 9092 由 `scripts/` 下的脚本与本机二进制启动：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev-up.ps1
mvn -DskipTests package
$env:SEED_ADMIN_PHONE = '<你的管理员手机号>'   # 自选，无默认值
$env:SEED_ADMIN_PASSWORD = '<你的管理员密码>'   # 至少 8 位，自选
java -jar localmind-bootstrap/target/localmind-bootstrap-1.3.1.jar
```

停止：`scripts/dev-down.ps1`。端口、账号、种子数据与重置方式见
[docs/dev/local-stack.md](docs/dev/local-stack.md)；**每条命令在哪里执行**见
[docs/USAGE.md](docs/USAGE.md)。

### 前端

```bash
cd localmind-web
npm install
npm run dev        # http://localhost:5173 ，/api 代理到 18080
```

验证：

```bash
curl http://localhost:18080/actuator/health      # {"status":"UP"}
curl http://localhost:18080/api/system/info      # 模块与版本
curl http://localhost:18080/api/v1/shops         # 公开店铺列表（含种子店铺）
```

Swagger UI：<http://localhost:18080/swagger-ui.html>

种子账号（仅本地；管理员账号由部署者设置）：

| 角色 | 手机号 | 密码 |
|---|---|---|
| 管理员 | 由你设置：`SEED_ADMIN_PHONE` | 由你设置：`SEED_ADMIN_PASSWORD`（无默认值，≥8 位） |
| 商家 | 13900000001 | Merchant@123 |
| 普通用户 | 13700000001 | User@12345 |

> 当前开发机没有 Docker（无 WSL2/Hyper-V），本地依赖使用便携版
> MySQL / Redis / Kafka；Elasticsearch 可选（`localmind.ai.vector-store=memory` 时
> 用内存索引）。Docker Compose 仍是面向 Linux/macOS 与 CI 的标准方式。

## 让 AI 直接部署

把下面这段 prompt 整段复制给能操作本机终端与 SSH 的 AI 编程助手（Codex、Claude Code、DeepSeek Harness 等）。
助手会先问你服务器 SSH 信息和你自选的管理员初始账号，再按 [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) 与 `deploy/` 里的脚本部署。
更完整的说明见 [docs/AI_DEPLOY_PROMPT.md](docs/AI_DEPLOY_PROMPT.md)。

```text
你是我的部署助手。请把 LocalMind（仓库：https://github.com/yannanfen/LocalMind）部署到我的 Linux 云服务器，让公网可以通过 http://<服务器IP>/ 访问。需要我提供信息时先问我，不要猜测我的凭据。

【先问我】
1. 服务器公网 IP、SSH 用户名、SSH 端口（默认 22）和登录方式（私钥文件路径或密码）；
2. 管理员初始账号：我要用的 11 位手机号和至少 8 位密码（不要替我编造，也不要写进仓库、README、commit 或日志）；
3. 是否提供 DeepSeek API Key（可选；不填则 AI 对话不可用）以及模型名（默认 deepseek-chat）；
4. 登录页是否展示普通用户演示账号（默认手机号 13700000001，密码由我设置），是否配置 GitHub Actions 自动部署（需要我的仓库写权限）。

【安全红线】
- 所有密码、JWT 密钥、API Key 只保存在服务器 /opt/localmind/shared/localmind.conf（chmod 600）、本机被 .gitignore 忽略的 .env 或 GitHub Secrets / Environment Secrets。
- 不要把任何真实密钥、密码、管理员手机号写进仓库文件、README、commit、issue 或聊天输出。
- 不要复用你或仓库作者的个人 Key；.env.example 里是空占位，必须由我填写自己的值。
- 只放行 SSH（22）和 80（如装 HTTPS 再放行 443），不要关闭防火墙，不要把 MySQL/Redis/Kafka 端口暴露到公网。

【部署要求】
- 先阅读仓库的 docs/DEPLOYMENT.md、deploy/ 与 README，沿用现有 deploy 目录的 compose、Nginx 配置和脚本，不要另起炉灶。
- 目标：Linux 服务器 + Docker + Docker Compose v2 + Nginx，公网 http://<服务器IP>/ 可访问。
- 按 docs/DEPLOYMENT.md 第 4 节：初始化 /opt/localmind 目录；从 deploy/runtime.conf.example 生成 /opt/localmind/shared/localmind.conf（随机生成 MySQL 密码与 JWT_SECRET，写入我问你的 SEED_ADMIN_PHONE、SEED_ADMIN_PASSWORD，设置 SEED_MERCHANT_PASSWORD、SEED_USER_PASSWORD 以及可选的 DEEPSEEK_API_KEY）；上传 deploy/docker-compose.prod.yml、Nginx 配置与 scripts 并执行。
- 构建后端（mvn -B -ntp -DskipTests clean package）和前端（在 localmind-web 下 npm ci 后设置 VITE_DEMO_PHONE / VITE_DEMO_PASSWORD 再 npm run build），组装 release、上传并执行 deploy.sh <release-id>。
- 健康检查：服务器本机 curl http://127.0.0.1:18081/actuator/health 返回 UP，http://127.0.0.1:18080/ 返回 200；从公网访问 http://<服务器IP>/ 返回 200；用我设置的管理员账号执行（先导出 SEED_ADMIN_PHONE / SEED_ADMIN_PASSWORD 环境变量）bash scripts/smoke.sh http://127.0.0.1:18080 并通过。
- 部署完成后告诉我：访问地址、演示账号是什么、如何更新和回滚、已知限制（2 GB 内存的机器未部署 Elasticsearch，向量索引在进程内存中，重启后需重建知识库索引）。
- 任何一步失败都要先诊断并修复再继续，不要跳过健康检查。全程不要询问或使用仓库作者的个人凭据。
```

## 配置与安全

| 项 | dev（默认） | prod |
|---|---|---|
| `JWT_SECRET` | `application-dev.yml` 内置开发密钥 | **必填**，≥32 字节；缺失时启动直接失败 |
| LLM Key | 可留空（AI 走拒答/占位），由你填自己的 Key | `DEEPSEEK_API_KEY` / `SILICONFLOW_API_KEY` 由部署者注入，不入库 |
| 种子数据 | `localmind.seed.enabled=true`；管理员账号无默认值，必须设置 `SEED_ADMIN_PHONE` / `SEED_ADMIN_PASSWORD` | 必须 `false`（`ProdGuard` 校验） |

- `SPRING_PROFILES_DEFAULT=dev`：不显式指定 profile 时按 dev 启动；生产请显式 `--spring.profiles.active=prod`。
- 管理员初始账号只在首次种子时创建：`SEED_ADMIN_PHONE` 必须是合法 11 位手机号，`SEED_ADMIN_PASSWORD` 至少 8 位；缺失时启动会直接失败并提示要设置的环境变量（或显式 `SEED_ENABLED=false` 关闭种子）。种子密码只在首次建号时生效，之后改环境变量不会修改已有账号密码。
- 语音 WebSocket `/ws/voice` 握手要求 `?token=<accessToken>` 或 `Authorization: Bearer <accessToken>`，无 token / 坏 token 返回 401，不再信任客户端自报 `userId`。
- `.env.example` 提供本地变量样例，复制为 `.env` 后使用；`.env` 不入库。

### AI 真实链路（v1.2）

- **对话**：`DEEPSEEK_API_KEY`（必填才可真实对话）、`DEEPSEEK_BASE_URL`（默认 `https://api.deepseek.com`）、`DEEPSEEK_MODEL`（默认 `deepseek-chat`）。
- **知识库向量**：默认（含 v1.3.0 线上）为 `LOCALMIND_AI_EMBEDDING_PROVIDER=hash`（确定性哈希，无外网依赖，用于联调/演示）；配置真实 `SILICONFLOW_API_KEY` 后切 `spring-ai`（SiliconFlow `BAAI/bge-m3`）并重建知识库索引。线上 v1.3.0 仍为 hash，原因与升级方式见 [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) 第 12 节。
- **预算**：`localmind.ai.budget.limit`（默认 900,000 tokens）对每次真实对话累计 `ai_usage.total_tokens`；达到 800k 打 WARN，达到上限返回 `429 AI 预算已用尽，请稍后再试`。查看进度：`scripts/ai-usage.ps1`。
- **双通道**：知识库有证据时走 RAG（带 `[n]` 引用）；无证据但涉及订单/优惠券/预约等实时数据时，模型调用工具（`queryOrder` / `listUserCoupons` / `recommendProducts` / `createBooking`），工具无结果再拒答。
- **评测基线**（2026-12-06，真实 API）：10 题 10/10 通过，平均 804 ms，10 题消耗 13,489 tokens；累计 51,350 / 900,000。详见 `docs/tasks/ai-eval-v1.2.md`。

## 测试

```bash
# 后端：单元 + 集成（有本地 MySQL/Redis 时执行，否则自动跳过）
mvn -B -ntp test

# 前端：Vitest + 类型检查 + 构建
cd localmind-web && npm test && npm run build

# 架构约束
mvn -B -ntp -pl localmind-admin test -Dtest=ArchitectureTest
```

| 模块 | 测试数 | 说明 |
|---|---|---|
| common | 7 | traceId、JWT、分页 |
| trade | 248 | 券/订单/支付/秒杀、并发、集成（真实库） |
| ai | 281 | 解析/分块/检索/RRF/对话/工具/评测/WS 鉴权/平台通用文档检索 |
| bootstrap | 39 | 上下文、异常映射、Flyway 迁移、ProdGuard、管理员种子校验、演示数据目录 |
| admin | — | ArchUnit 分层规则 |
| web | 38 | SSE 解析、格式化、路由守卫 |

压测脚本与实测基线（1451 样本、0 非预期错误、商品 P95 3 ms / 下单 P95 19 ms）见
[benchmark/README.md](benchmark/README.md) 与 [docs/benchmark/report.md](docs/benchmark/report.md)。

## 目录结构

```text
localmind/
├─ pom.xml
├─ localmind-common/
├─ localmind-trade/
├─ localmind-ai/
├─ localmind-admin/
├─ localmind-bootstrap/
├─ localmind-web/
├─ deploy/
│  ├─ docker-compose.yml
│  ├─ docker-compose.prod.yml   # 2C2G 单机演示编排
│  ├─ nginx/localmind.http.conf
│  ├─ scripts/                  # deploy / rollback / healthcheck / backup
│  └─ runtime.conf.example
├─ docs/
│  ├─ adr/
│  ├─ dev/local-stack.md
│  ├─ DEPLOYMENT.md
│  ├─ DATA_SOURCES.md           # v1.3 商家数据来源、参考价与口径
│  ├─ AI_DEPLOY_PROMPT.md      # 给 AI 的部署 Prompt
│  ├─ screenshots/
│  └─ benchmark/report.md
├─ benchmark/              # JMeter 脚本与压测说明
├─ scripts/                # 本地依赖、冒烟脚本
├─ .github/workflows/{ci.yml,deploy.yml}
└─ README.md
```

## 路线图

| 周 | 目标 | 状态 |
|---|---|---|
| W1 | 基建 + 交易域 + 前端骨架 | ✅ |
| W2 | 秒杀 + 缓存 + Kafka + 压测基线 | ✅ |
| W3 | RAG + Agent + SSE + 聊天页 | ✅ |
| W4 | 语音（可选）+ 可观测 + 复测 + 开源 | ✅ |
| W5 | buffer：修 bug、补测试、在线部署 | ✅ 已部署单机演示（云防火墙放行后公网可访问） |
| W6 | v1.3.0 真实公开商家数据 + 24 篇知识库 + 自动建索引 | ✅ |

## 文档

- [使用文档（命令 + 执行位置）](docs/USAGE.md)
- [部署手册（腾讯云单机演示、运维、回滚、CI/CD）](docs/DEPLOYMENT.md)
- [AI 一键部署 Prompt（复制给 AI 编程助手）](docs/AI_DEPLOY_PROMPT.md)
- [优化路线（v1.1–v1.4）](docs/OPTIMIZATION.md)
- [演示数据来源与口径（v1.3 商家/菜单/知识库）](docs/DATA_SOURCES.md)
- [ADR-001 模块化单体](docs/adr/001-modular-monolith.md)
- [ADR-002 技术栈](docs/adr/002-tech-stack.md)
- [本地依赖栈](docs/dev/local-stack.md)
- [压测说明](benchmark/README.md)

## License

[MIT](LICENSE)
