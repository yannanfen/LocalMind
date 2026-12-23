# LocalMind 使用文档

> 面向本机运行与验收。**每一段命令都标注了「执行位置」**，照着复制即可。
> 仓库根目录统一记为 `S:\dsh_workplace\jianli\localmind`（下文简称「仓库根」）。

---

## 0. 终端约定（先看这段）

| 约定 | 说明 |
|---|---|
| 终端 | Windows PowerShell 5.1（系统自带），**不需要管理员权限** |
| 不支持 `&&` | PS 5.1 用 `;` 分隔命令，或一行一条 |
| `.ps1` 默认被拦截 | 必须用 `powershell -NoProfile -ExecutionPolicy Bypass -File 脚本.ps1` 启动 |
| 不要用 `npm.ps1` | 用 `S:\Nodejs\npm.cmd`（或已加入 PATH 的 `npm`） |
| 中文乱码 | 命令里尽量不写中文字面量；读文件用 `Get-Content -Encoding utf8` |

---

## 1. 环境要求

| 组件 | 版本/位置 | 是否必需 |
|---|---|---|
| JDK | 21（本机 `S:\Minecraft\jdk-21.0.7`） | 必需 |
| Maven | 3.9+（本机 `S:\maven\apache-maven-3.9.16`） | 必需 |
| Node.js | 20+（本机 `S:\Nodejs`） | 前端必需 |
| MySQL | 8.0（复用本机安装，数据目录隔离） | 必需 |
| Redis | 5.0+（`.devstack\redis`） | 缓存/秒杀/限流必需 |
| Kafka | 3.8（`.devstack\kafka_2.13-3.8.0`） | 秒杀落单必需；普通下单不依赖 |

端口占用：后端 **18080**、前端 **5173**、MySQL **3307**、Redis **6379**、Kafka **9092**。

---

## 2. 首次启动（按顺序执行）

### 2.1 启动 MySQL（3307）

**【执行位置】仓库根，PowerShell**

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\dev-up.ps1
```

脚本会：复用本机 `C:\Program Files\MySQL\MySQL Server 8.0\bin\mysqld.exe` → 在 `.devstack\mysql\data` 初始化/启动 3307 → 建 `localmind` 库与账号。看到 `[run ]`/`[skip]` 与 `tables_now=4` 即成功。

- 数据目录：`S:\dsh_workplace\jianli\localmind\.devstack\mysql\data`
- 失败日志：`.devstack\logs\mysql.err`
- 停止：见 §6

### 2.2 启动 Redis（6379）

**【执行位置】仓库根，PowerShell**

```powershell
Start-Process -FilePath ".\.devstack\redis\redis-server.exe" -ArgumentList "`"$PWD\.devstack\redis\redis.conf`""
.\.devstack\redis\redis-cli.exe -p 6379 ping
```

期望输出 `PONG`。Redis 配置在 `.devstack\redis\redis.conf`（bind 127.0.0.1、save 关闭、数据目录 `.devstack\redis\data`）。

### 2.3 启动 Kafka（9092，可选）

**【执行位置】仓库根，PowerShell**（首次需格式化，已格式化可跳过前两步）

```powershell
cd .devstack\kafka_2.13-3.8.0
java -cp "libs/*" kafka.tools.StorageTool random-uuid
java -cp "libs/*" kafka.tools.StorageTool format -t <上一步uuid> -c config\kraft\server.properties
java -Xmx512M -Dlog4j.configuration=file:config\log4j.properties -cp "libs/*" kafka.Kafka config\kraft\server.properties
```

- `log.dirs` 已指向 `.devstack/kafka/data`
- 不启动 Kafka 时：普通下单、券、店铺、AI 功能都正常；**秒杀抢购会报「抢购排队失败」**
- 不要用 `kafka-storage.bat`（本机报 `The input line is too long`）

### 2.4 启动后端（18080）

**【执行位置】仓库根，PowerShell**

```powershell
mvn -B -ntp -DskipTests package
# 管理员初始账号没有默认值：首次启动前由你自行设置（已有旧库请填首次种子时的管理员手机号）
$env:SEED_ADMIN_PHONE = '<你的管理员手机号>'
$env:SEED_ADMIN_PASSWORD = '<你的管理员密码>'
$env:LOCALMIND_AI_EMBEDDING_PROVIDER = 'hash'   # v1.3 本地演示知识库：确定性向量，无外网依赖
java -jar .\localmind-bootstrap\target\localmind-bootstrap-1.3.0.jar --server.port=18080
```

启动时会由 Flyway 自动执行 `db/migration/V1__baseline.sql` 建表（老库自动 baseline，不重复建表），并写入种子数据（`localmind.seed.enabled=true`）。
种子启用时 `SEED_ADMIN_PHONE`（合法 11 位手机号）与 `SEED_ADMIN_PASSWORD`（至少 8 位）必填，否则启动会直接失败并提示缺失项；不想启用种子可显式设置 `$env:SEED_ENABLED='false'`。
v1.3.0 起，种子启用时还会由 `DataEnrichmentInitializer` 幂等补齐 4 家公开信息商家与 14 个新商品，并由 `DemoKbSeeder` 自动导入 24 篇内置知识库文档后重建内存索引
（日志会出现 `演示例数据丰富完成：涉及店铺=5，新增商品=14，知识库 READY=24/24`）。知识库不依赖外部 Key；若后续配置真实 `SILICONFLOW_API_KEY`，把 `LOCALMIND_AI_EMBEDDING_PROVIDER` 设为 `spring-ai` 并重启重建。

验证：

**【执行位置】任意目录，PowerShell**

```powershell
curl.exe http://127.0.0.1:18080/actuator/health
curl.exe http://127.0.0.1:18080/api/v1/shops
```

期望：`{"status":"UP"}` 与 `"code":0` 的店铺列表。

### 2.5 启动前端（5173）

**【执行位置】`S:\dsh_workplace\jianli\localmind\localmind-web`**

```powershell
npm install
npm run dev
```

浏览器打开 <http://localhost:5173>，`/api` 已代理到 18080。

> 注意：这里必须用 `npm.cmd`；直接跑 `npm.ps1` 会被执行策略拦截。

---

## 3. 种子账号

| 角色 | 手机号 | 密码 |
|---|---|---|
| 管理员 | 由你设置：`SEED_ADMIN_PHONE` | 由你设置：`SEED_ADMIN_PASSWORD`（无默认值，≥8 位） |
| 商家 | 13900000001 | `Merchant@123` |
| 商家（v1.3 演示数据，4 家新店） | 13900000011 无法出品咖啡 / 13900000012 尊宝比萨 / 13900000013 西北牛骨汤拉面 / 13900000014 老街称盘麻辣烫 | 同商家种子密码（本地默认 `Merchant@123`） |
| 普通用户 | 13700000001 | `User@12345` |

管理员账号没有默认值，只在你首次启动并写入种子数据时创建；之后改环境变量不会修改已有账号。前端登录页直接输入即可；管理员/商家登录后右上角出现对应入口。

---

## 4. 常用操作

### 4.1 Swagger 调试

**【执行位置】任意目录（浏览器打开）**

```text
http://localhost:18080/swagger-ui.html
```

### 4.2 登录拿 Token

**【执行位置】仓库根，PowerShell**

```powershell
$body = '{"phone":"13700000001","password":"User@12345"}'
Set-Content .\login.json $body -Encoding ascii
curl.exe -s -X POST http://127.0.0.1:18080/api/v1/auth/login `
  -H "Content-Type: application/json" --data-binary "@.\login.json"
```

返回 `data.accessToken`，后续请求加 `Authorization: Bearer <token>`。

### 4.3 下单

**【执行位置】仓库根，PowerShell**

```powershell
$order = '{"shopId":1,"items":[{"productId":1,"quantity":1}]}'
Set-Content .\order.json $order -Encoding ascii
curl.exe -s -X POST http://127.0.0.1:18080/api/v1/orders `
  -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" `
  --data-binary "@.\order.json"
```

### 4.4 AI 对话（SSE 流式）

**【执行位置】仓库根，PowerShell**

```powershell
$chat = '{"conversationId":null,"shopId":1,"question":"有什么招牌菜"}' 
Set-Content .\chat.json $chat -Encoding ascii
curl.exe -N -X POST http://127.0.0.1:18080/api/v1/ai/chat `
  -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" `
  --data-binary "@.\chat.json"
```

- 没有配置 `DEEPSEEK_API_KEY` 时返回 `event:refusal`（无知识库证据），属预期
- 知识库上传：商家登录后 `POST /api/v1/merchant/kb/documents`（multipart）

### 4.5 秒杀

**【执行位置】仓库根，PowerShell**

```powershell
curl.exe -s "http://127.0.0.1:18080/api/v1/seckill/activities?shopId=1"
curl.exe -s -X POST http://127.0.0.1:18080/api/v1/seckill/activities/1/orders `
  -H "Authorization: Bearer $TOKEN"
```

返回 `QUEUED` 后由 Kafka 异步落单，订单出现在 `/api/v1/orders`。

---

## 4.6 端到端使用案例

> 以下命令默认已按 §4.2 拿到 `$TOKEN`；全部在 **仓库根 / PowerShell** 执行。
> 需要中文返回值时，把 `curl.exe` 输出重定向到文件再用 UTF-8 打开，避免终端乱码。

### 案例 1：用户点单 → 下单 → 取消回补

```powershell
# 1) 浏览店铺与商品
curl.exe -s "http://127.0.0.1:18080/api/v1/shops?page=1&size=10"
curl.exe -s "http://127.0.0.1:18080/api/v1/shops/1/products"

# 2) 下单（商品 1，数量 1）
$order = '{"shopId":1,"items":[{"productId":1,"quantity":1}]}'
Set-Content .\order.json $order -Encoding ascii
$resp = curl.exe -s -X POST http://127.0.0.1:18080/api/v1/orders -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" --data-binary "@.\order.json"
$resp
$orderNo = ($resp | ConvertFrom-Json).data.orderNo

# 3) 查详情 + 取消
curl.exe -s "http://127.0.0.1:18080/api/v1/orders/$orderNo" -H "Authorization: Bearer $TOKEN"
curl.exe -s -X POST "http://127.0.0.1:18080/api/v1/orders/$orderNo/cancel" -H "Authorization: Bearer $TOKEN"
```

预期：下单 `code=0`；取消后 `status=CANCELLED`，商品库存回补，`order:expire` ZSet 中该单被移除。

### 案例 2：秒杀（Redis Lua + Kafka 异步落单）

前置：Redis 6379、Kafka 9092 已启动（§2.2/§2.3），且有进行中的活动（无则用商家账号建一个）。

```powershell
# 1) 活动列表
curl.exe -s "http://127.0.0.1:18080/api/v1/seckill/activities?shopId=1"

# 2) 抢购（返回 QUEUED 表示进入队列）
curl.exe -s -X POST http://127.0.0.1:18080/api/v1/seckill/activities/1/orders -H "Authorization: Bearer $TOKEN"

# 3) 等 1~2 秒后查订单
Start-Sleep -Seconds 2
curl.exe -s "http://127.0.0.1:18080/api/v1/orders?page=1&size=5" -H "Authorization: Bearer $TOKEN"
```

预期：首次 `data.status=QUEUED`；重复抢 `40900 请勿重复抢购`；库存耗尽 `已售罄`；下单成功后订单金额为秒杀价。

### 案例 3：AI 店小二（知识库 → 对话 → 预约确认）

前置：`DEEPSEEK_API_KEY`（对话）与 `SILICONFLOW_API_KEY`（Embedding）已配置；否则对话返回 `refusal`。

```powershell
# 0) 商家凭证
$mlogin = '{"phone":"13900000001","password":"Merchant@123"}'
Set-Content .\mlogin.json $mlogin -Encoding ascii

# 1) 商家上传知识库文档（需要商家 token）
$m = (& curl.exe -s -X POST http://127.0.0.1:18080/api/v1/auth/login -H "Content-Type: application/json" --data-binary "@.\mlogin.json" | ConvertFrom-Json).data.accessToken
curl.exe -s -X POST http://127.0.0.1:18080/api/v1/merchant/kb/documents -H "Authorization: Bearer $m" -F "file=@.\menu.md;type=text/markdown"

# 2) 用户提问（SSE 流式）
$chat = '{"conversationId":null,"shopId":1,"question":"有什么招牌菜？"}' 
Set-Content .\chat.json $chat -Encoding ascii
curl.exe -N -X POST http://127.0.0.1:18080/api/v1/ai/chat -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" --data-binary "@.\chat.json"

# 3) 预约类请求会返回 pendingAction id，确认后才写库
curl.exe -s -X POST http://127.0.0.1:18080/api/v1/ai/actions/<actionId>/confirm -H "Authorization: Bearer $TOKEN"
```

预期：事件流依次 `event:meta`/`event:delta`/`event:done`；有知识命中时正文含 `[1]`；无证据时 `event:refusal`；确认接口返回 `{bookingId,status}`。

### 案例 4：商家上架 + 管理员审核

```powershell
# 0) 商家/管理员凭证
$mlogin = '{"phone":"13900000001","password":"Merchant@123"}'
$alogin = @{ phone = $env:SEED_ADMIN_PHONE; password = $env:SEED_ADMIN_PASSWORD } | ConvertTo-Json -Compress
Set-Content .\mlogin.json $mlogin -Encoding ascii
Set-Content .\alogin.json $alogin -Encoding ascii

# 1) 商家新建商品（店铺 1）
$p = '{"name":"新品套餐","description":"演示商品","price":19.90,"stock":100}'
Set-Content .\product.json $p -Encoding ascii
$m = (& curl.exe -s -X POST http://127.0.0.1:18080/api/v1/auth/login -H "Content-Type: application/json" --data-binary "@.\mlogin.json" | ConvertFrom-Json).data.accessToken
curl.exe -s -X POST http://127.0.0.1:18080/api/v1/merchant/shops/1/products -H "Content-Type: application/json" -H "Authorization: Bearer $m" --data-binary "@.\product.json"

# 2) 管理员查看商家并审核
$a = (& curl.exe -s -X POST http://127.0.0.1:18080/api/v1/auth/login -H "Content-Type: application/json" --data-binary "@.\alogin.json" | ConvertFrom-Json).data.accessToken
curl.exe -s "http://127.0.0.1:18080/api/v1/admin/merchants?page=1&size=10" -H "Authorization: Bearer $a"
curl.exe -s -X POST http://127.0.0.1:18080/api/v1/admin/merchants/1/approve -H "Authorization: Bearer $a"
```

预期：商品创建 `code=0`（默认上架）；审核通过后该商家 `user.role=MERCHANT`，可发布店铺/商品/券/秒杀。

## 4.7 真实 AI 与预算（v1.2）

【执行位置】仓库根目录 `localmind\`，PowerShell 5.1。

```powershell
# 1) 注入 Key（只对当前进程有效；不要把 Key 写进任何文件）
$env:DEEPSEEK_API_KEY = "<你的 DeepSeek Key>"
$env:VECTOR_STORE = "memory"
$env:LOCALMIND_AI_EMBEDDING_PROVIDER = "hash"
# 管理员初始账号同样需要（若当前 PowerShell 会话还未设置）
$env:SEED_ADMIN_PHONE = '<你的管理员手机号>'
$env:SEED_ADMIN_PASSWORD = '<你的管理员密码>'

# 2) 重启后端
Get-Process -Name java -ErrorAction SilentlyContinue | Stop-Process -Force
java -jar localmind-bootstrap\target\localmind-bootstrap-1.3.0.jar --server.port=18080

# 3) 一条命令验证真实 SSE（登录 + 提问 + 统计首 token/事件数）
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\ai-chat-smoke.ps1

# 4) 看预算用量（Redis 优先，DB 兜底）
.\scripts\ai-usage.ps1
```

预期：

- `ai-chat-smoke.ps1` 输出 `first token: ... ms`、`events: N, done: True`，最后 `OK: SSE stream completed`。
- `ai-usage.ps1` 显示 `used / limit`，默认上限 900,000 tokens；达到 800k 打 WARN，达到上限后对话返回 `429 AI 预算已用尽，请稍后再试`。
- 知识库问答先上传文档（见 §4.4 或案例 3），否则只能走工具/拒答。

> 为什么不直接配 `application.yml`：Key 属于敏感信息，本项目只从环境变量读取；`application-dev.yml` 只放开发用 JWT 密钥与数据库密码。

## 4.8 v1.3 数据丰富与知识库问答演示

【执行位置】仓库根目录 `localmind\`，PowerShell 5.1；先按 §2.4 以 `LOCALMIND_AI_EMBEDDING_PROVIDER=hash` 启动后端（只演示知识库检索不需要任何外部 Key；要真实生成对话回答，还需 `DEEPSEEK_API_KEY`）。

```powershell
# 1) 5 家店铺与公开信息字段（营业时间/人均/招牌菜/来源/采集日期）
curl.exe "http://127.0.0.1:18080/api/v1/shops?page=1&size=10"
curl.exe "http://127.0.0.1:18080/api/v1/shops/3"        # 3=尊宝比萨，4=西北牛骨汤拉面，5=老街称盘麻辣烫，2=无法出品咖啡

# 2) 普通用户登录（与 §4.2 相同）
$login = '{"phone":"13700000001","password":"User@12345"}'
Set-Content .devstack\user-login.json $login -Encoding ascii
$token = (Invoke-RestMethod -Method Post -Uri http://127.0.0.1:18080/api/v1/auth/login -ContentType 'application/json' -InFile .devstack\user-login.json).data.accessToken

# 3) 不带模型、直接看知识库检索命中了什么（会带 shopId=0 的平台通用文档）
$body = '{"shopId":3,"query":"尊宝比萨有什么推荐菜，多少钱"}'
Set-Content .devstack\retrieval.json $body -Encoding ascii
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:18080/api/v1/ai/retrieval -Headers @{ Authorization = "Bearer $token" } -ContentType 'application/json' -InFile .devstack\retrieval.json | ConvertTo-Json -Depth 6

# 4) 真实 DeepSeek SSE 问答（需已配置 DEEPSEEK_API_KEY；格式同 §4.4）
$chat = '{"shopId":3,"question":"尊宝比萨有什么推荐菜，多少钱？"}'
Set-Content .devstack\chat.json $chat -Encoding ascii
curl.exe -N -X POST http://127.0.0.1:18080/api/v1/ai/chat -H "Authorization: Bearer $token" -H "Content-Type: application/json" --data-binary "@.devstack\chat.json"
```

可尝试的提问：

- 店铺 3：「尊宝比萨有什么推荐菜，多少钱？」（应引用该店菜单文档，列出 3 个参考价）
- 店铺 5：「老街称盘麻辣烫怎么计价？」（素菜 4 元/碟、荤菜 12 元/碟）
- 店铺 4：「西北牛骨汤拉面的营业时间和人均是多少？」（09:00–22:00，约 ¥23）
- 店铺 2：「未支付订单多久会自动取消？」（命中 `shopId=0` 的《LocalMind 下单流程与订单超时》平台通用文档）
- 店铺 2：「停车方便吗？」（知识库没有该信息时拒答，不编造）

预期：24 篇文档在启动日志中 `READY=24/24`；回答中的 `[1]` 等引用可在 SSE 的 `sources`/`done` 中对应到文档标题。
本地数据来源、口径与限制见 [DATA_SOURCES.md](DATA_SOURCES.md)；hash 向量只适合演示与字面/关键词近似，语义泛化能力有限。

## 5. 测试与质量门禁

### 5.1 后端全量

**【执行位置】仓库根，PowerShell**

```powershell
mvn -B -ntp test
```

### 5.2 单模块

**【执行位置】仓库根，PowerShell**

```powershell
mvn -B -ntp -pl localmind-trade -am test
mvn -B -ntp -pl localmind-ai -am test
```

> `-Dtest=` 等参数在 PS 5.1 要整体加引号，否则报 `Unknown lifecycle phase`。

### 5.3 前端

**【执行位置】`...\localmind-web`**

```powershell
npm test
npm run build
```

### 5.4 集成测试（真实 MySQL/Redis）

**【执行位置】仓库根，PowerShell**

```powershell
mvn -B -ntp -pl localmind-trade -am test -Dtest="*IntegrationTest"
```

缺 MySQL/Redis 时测试自动 `Assumptions` 跳过，不会红。

---

## 6. 停止服务

**【执行位置】仓库根，PowerShell**

```powershell
# 后端：Ctrl+C，或按端口杀
Get-NetTCPConnection -LocalPort 18080 -State Listen | ForEach-Object { Stop-Process -Id $_.OwningProcess -Force }

# MySQL（脚本优雅关闭）
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\dev-down.ps1

# Redis
.\.devstack\redis\redis-cli.exe -p 6379 shutdown

# Kafka
Get-NetTCPConnection -LocalPort 9092 -State Listen | ForEach-Object { Stop-Process -Id $_.OwningProcess -Force }
```

> **打包前必须停后端**：Windows 下运行中的进程会锁住 jar，导致 `mvn package` 报 `PluginExecutionException`。

---

## 7. 压测

**【执行位置】仓库根，PowerShell**（需先启动后端、Redis、Kafka）

```powershell
.\.devstack\apache-jmeter-5.6.3\bin\jmeter.bat -n `
  -t .\benchmark\localmind-bench.jmx `
  -l .\.devstack\bench\result.jtl `
  -JbaseUrl=http://127.0.0.1:18080
```

结果解读与基线数字见 `docs/benchmark/report.md`。JMX 的 token 注入已在脚本内处理（JSR223 前置处理器）。

---

## 8. 构建与发布

**【执行位置】仓库根，PowerShell**

```powershell
mvn -B -ntp -DskipTests clean package
```

产物：`localmind-bootstrap\target\localmind-bootstrap-1.3.0.jar`。

推送到 GitHub：

**【执行位置】仓库根，PowerShell**

```powershell
git remote add origin https://github.com/yannanfen/LocalMind.git
git push -u origin main
```

---

## 9. 代码在哪里执行（模块 → 运行位置）

| 代码/能力 | 位置 | 运行在哪 |
|---|---|---|
| 后端入口 | `localmind-bootstrap/.../LocalMindApplication.java` | 18080 的 JVM 进程 |
| 建表/种子 | `localmind-bootstrap/src/main/resources/db/migration/V1__baseline.sql`（Flyway 迁移）、`seed/DataInitializer.java` | 后端启动时执行 |
| 交易域（券/订单/支付/秒杀） | `localmind-trade/` | 同后端进程 |
| AI 域（RAG/对话/Agent/语音） | `localmind-ai/` | 同后端进程 |
| 管理端接口 | `localmind-admin/` | 同后端进程 |
| 秒杀 Lua | `localmind-trade/src/main/resources/lua/*.lua` | **Redis 内**由 `EVAL` 执行 |
| 订单超时/券过期/预热/对账 | `*Job.java`（@Scheduled） | 后端进程内定时线程 |
| Kafka 消费 | `SeckillOrderConsumer` 等 | 后端进程内 listener |
| 前端页面 | `localmind-web/src/` | Vite 5173（生产为静态 dist） |
| 本地依赖脚本 | `localmind/scripts/*.ps1` | 仓库根 PowerShell |
| Docker 编排（Linux/CI） | `localmind/deploy/docker-compose.yml` | Docker 主机 |
| 压测脚本 | `localmind/benchmark/*.jmx` | JMeter 进程 |

---

## 10. 常见问题

| 现象 | 原因 | 处理 |
|---|---|---|
| `windows-acl workspace grant failed` | 沙箱在 workspace-write 下无法改 ACL | 用 danger-full-access 执行，或按 §0 直接跑 |
| `.ps1` 无法加载，禁止运行脚本 | 执行策略 | `powershell -NoProfile -ExecutionPolicy Bypass -File ...` |
| `Unknown lifecycle phase ".failIfNoSpecifiedTests=false"` | PS 5.1 拆参数 | 把整个 `-D...` 用引号包住 |
| `mvn package` PluginExecutionException | 后端进程占用 jar | 先停 18080 再打包 |
| 秒杀 500 / 排队失败 | Kafka 未启动 | 按 §2.3 启动，或先不压秒杀 |
| AI 对话只有 refusal | 未配 key 或知识库为空 | 配 `DEEPSEEK_API_KEY` / 先上传文档 |
| 端口 3307 起不来 | 上次未正常关闭 | 看 `.devstack\logs\mysql.err`，或删 `mysql\data` 重新初始化 |
| 页面中文乱码 | 终端编码问题 | 用 `curl.exe` 落盘后按 UTF-8 读，不要用 `Invoke-RestMethod` 判断 |

---

## 11. 目录速查

```text
localmind/
├─ localmind-bootstrap/     # 启动、配置、schema、种子、全局异常
├─ localmind-common/        # ApiResponse、JWT、Trace、MyBatis 基类
├─ localmind-trade/         # 账号/商家/店铺/商品/券/订单/支付/秒杀
├─ localmind-ai/            # 知识库、检索、SSE 对话、Agent、语音、评测
├─ localmind-admin/         # 管理后台接口
├─ localmind-web/           # Vue 3 前端（C 端 + 商家 + 管理）
├─ deploy/                  # docker-compose
├─ scripts/                 # dev-up/dev-down/fetch-devstack/smoke
├─ benchmark/               # JMeter 脚本与造数说明
├─ docs/                    # 架构决策、压测报告、截图、本文档
└─ .devstack/               # 本机便携依赖（不入库）
```
