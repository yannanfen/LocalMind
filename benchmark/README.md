# LocalMind 交易链路压测（JMeter）

对应任务：**T-LM-TR-46**。脚本为 [`localmind-bench.jmx`](localmind-bench.jmx)，基线报告模板为
[`../docs/benchmark/report.md`](../docs/benchmark/report.md)。

> 本目录只包含压测脚本、数据准备和说明，**不修改后端代码**。JMX 只使用 JMeter 标准元件
> （HTTP Sampler、JSON Extractor、JSR223、Summary/Aggregate Report），**不依赖任何第三方插件**，
> 用 JMeter 5.6.x 可直接打开。

## 1. 前置条件

| 项 | 要求 |
|---|---|
| JDK | 17+（本项目使用 Java 21） |
| Maven | 3.9+（构建 `localmind-bootstrap`） |
| JMeter | 5.6.x（建议 5.6.3） |
| 后端 | `localmind` 已启动，监听 **18080** |
| MySQL | `127.0.0.1:3307`，库 `localmind`，账号/密码 `localmind/localmind` |
| Redis | `127.0.0.1:6379`，无密码 |
| Kafka | `127.0.0.1:9092`（秒杀异步落单需要） |
| 数据 | 种子账号、可售商品、**进行中**的秒杀活动、Redis 中已预热的秒杀库存 |

### 1.1 启动后端（18080）

后端默认端口是 `8080`，压测脚本的 `baseUrl` 是 `http://127.0.0.1:18080`，因此必须显式指定端口。
在仓库根目录 `localmind/` 下执行（PowerShell）：

```powershell
$env:SERVER_PORT = "18080"
mvn -DskipTests package
java -jar localmind-bootstrap/target/localmind-bootstrap-1.3.1.jar
```

也可以不改环境变量，直接在启动参数上覆盖：

```powershell
java -jar localmind-bootstrap/target/localmind-bootstrap-1.3.1.jar --server.port=18080
```

MySQL 3307 的启动方式见 [`../docs/dev/local-stack.md`](../docs/dev/local-stack.md)。Redis 6379、
Kafka 9092 必须可用；秒杀请求在 Kafka 发送失败时会补偿并返回 `50000`，会污染场景 B 的结果。

健康检查：

```powershell
Invoke-RestMethod http://127.0.0.1:18080/actuator/health
```

期望返回 `{"status":"UP"}`。

## 2. 安装 JMeter

1. 从 <https://jmeter.apache.org/download_jmeter.cgi> 下载 **apache-jmeter-5.6.3.zip**（Binary）。
2. 解压到例如 `C:\tools\apache-jmeter-5.6.3`，不要放在包含中文或空格的路径下。
3. 确认 `JAVA_HOME` 指向 JDK 17+，然后把 `C:\tools\apache-jmeter-5.6.3\bin` 加入 `PATH`；
   或直接使用完整路径。
4. 验证：

```powershell
jmeter -v
```

看到 `5.6.3` 即可。GUI 模式运行 `jmeter.bat`；命令行模式使用下面的 `jmeter -n ...`。

> 压测正式执行必须用 **CLI（-n）**，不要用 GUI 跑高并发：GUI 的监听器和界面刷新会消耗压测机 CPU，
> 结果不可比。

## 3. 准备数据

### 3.1 默认变量

脚本在 TestPlan 的“用户定义的变量”中提供以下默认值：

| 变量 | 默认值 | 含义 |
|---|---|---|
| `baseUrl` | `http://127.0.0.1:18080` | 后端地址，setUp 会解析出 protocol/host/port |
| `phone` | `13700000001` | 登录手机号（种子普通用户） |
| `password` | `User@12345` | 登录密码 |
| `activityId` | `1` | 秒杀活动 ID |
| `shopId` | `1` | 店铺 ID |
| `productId` | `1` | 商品 ID |

**这些是字面量，不是 `-J` 属性**，所以命令行传 `-Jphone=...` 不会覆盖它们。换账号/ID 时：
用 JMeter GUI 打开 JMX，修改 TestPlan → 用户定义的变量，保存后再跑；或直接编辑 JMX 中对应的
`Argument.value`。这样设计是为了让脚本双击打开就能跑，不依赖外部属性文件。

### 3.2 种子数据与 ID 核对

种子账号（首次启动由 `DataInitializer` 写入）：

| 角色 | 手机号 | 密码 |
|---|---|---|
| 管理员 | 由你设置：`SEED_ADMIN_PHONE` | 由你设置：`SEED_ADMIN_PASSWORD`（无默认值） |
| 商家 | 13900000001 | Merchant@123 |
| 普通用户 | 13700000001 | User@12345 |

种子店铺「阿香米线（厦门软件园店）」和 3 个商品。**全新数据库**下通常 `shopId=1`、`productId=1`
（招牌过桥米线）、`productId=2`（香卤鸡腿）。如果库不是全新的，先查实际 ID：

```sql
SELECT id, name FROM shop ORDER BY id;
SELECT id, shop_id, name, stock, status FROM product ORDER BY id;
SELECT id, shop_id, product_id, stock, start_at, end_at, status
FROM seckill_activity ORDER BY id;
```

把查到的值填回 JMX 的用户定义变量。

### 3.3 场景 C 的库存

场景 C 会创建 `50 × 5 = 250` 笔订单，每笔扣 1 件库存。种子商品 1 只有 100 件，直接跑会出现
“库存不足”的 `40900`。先把库存抬高（仅本地压测库）：

```sql
UPDATE product SET stock = 100000 WHERE id = 1;
```

### 3.4 秒杀活动、Redis 预热与 100 个用户/券

秒杀活动必须是 `status=1`（ONLINE），且当前时间在 `[start_at, end_at]` 内；Redis 中必须有
`seckill:stock:{activityId}`，否则 Lua 会直接返回售罄。完整的 SQL、Redis 预热命令、100 个压测
账号和优惠券的造数脚本见 [`seed-data.md`](seed-data.md)。

### 3.5 每次重跑前重置

场景 B 同一账号对同一活动只能成功一次（`seckill_order` 有 `UNIQUE(activity_id, user_id)`），
场景 C 会持续消耗库存。重跑前至少执行：

```sql
UPDATE product SET stock = 100000 WHERE id = 1;
DELETE FROM seckill_order
WHERE activity_id = 1
  AND user_id = (SELECT id FROM `user` WHERE phone = '13700000001');
```

并重置 Redis：

```powershell
redis-cli -p 6379 SET "seckill:stock:1" 1000
redis-cli -p 6379 DEL "seckill:users:1"
# 限流计数 key 的 TTL 是 60 秒；刚跑完就重跑会一直 429，建议一并清掉
redis-cli -p 6379 --scan --pattern "seckill:req:*" |
  ForEach-Object { redis-cli -p 6379 DEL $_ }
```

把 `1` 换成实际 `activityId`。限流 key 的完整格式是
`seckill:req:{userId}:{activityId}`，其中 `userId` 是数据库主键，不是手机号；上面的 `--scan`
会清掉所有压测账号的计数。若不想清，等待 60 秒窗口自然过期也可以。

## 4. 运行

### 4.1 GUI（调试用）

```powershell
jmeter.bat
```

打开 `benchmark/localmind-bench.jmx`，确认用户定义变量后点绿色启动按钮。首次建议先用
“查看结果树”（自行添加，仅调试）确认登录、商品详情、秒杀、下单各一条请求的响应。

### 4.2 CLI（正式压测）

在仓库根目录 `localmind/` 执行：

```powershell
New-Item -ItemType Directory -Force benchmark/results | Out-Null
Remove-Item benchmark/results/*.csv,benchmark/results/*.jtl -ErrorAction SilentlyContinue
Remove-Item -Recurse -Force benchmark/results/html -ErrorAction SilentlyContinue

jmeter -n -t benchmark/localmind-bench.jmx `
  -l benchmark/results/raw.jtl `
  -e -o benchmark/results/html
```

说明：

- `-n`：非 GUI；`-t`：JMX；`-l`：原始 JTL；`-e -o`：生成 HTML 报告。
- `-o` 的目标目录必须不存在或为空，所以上面先删除 `html/`。
- 脚本内的 Summary/Aggregate 监听器还会写 `benchmark/results/summary.csv` 和
  `benchmark/results/aggregate.csv`；这两个路径是相对 JMeter 工作目录的，**务必在 `localmind/`
  根目录启动**，否则会写到 `bin/` 下。
- 运行日志默认在 `bin/jmeter.log`；失败时先看它。

预计请求量：setUp 1 + A 1000 + B 200 + C 250 = **1451**。本机回环通常 1–3 分钟内跑完；
若出现 3 秒连接池等待，C 会明显变慢。

## 5. 场景与断言

| 场景 | 线程 × 循环 | 请求 | 断言通过的 `code` |
|---|---|---|---|
| setUp | 1 × 1 | `POST /api/v1/auth/login` | `0`，且响应含 `accessToken` |
| A 商品详情 | 100 × 10 | `GET /api/v1/products/{productId}` | `0` |
| B 秒杀抢购 | 200 × 1 | `POST /api/v1/seckill/activities/{activityId}/orders` | `0` / `40900` / `42900` |
| C 下单 | 50 × 5 | `POST /api/v1/orders` | `0` |

- setUp 用 `$.data.accessToken` 提取 token，并发布为 JMeter 全局属性 `accessToken`；三个场景线程组
  再通过 `${__P(accessToken,)}` 取回。JMeter 的变量是线程私有的，所以必须走属性中转。
- 场景 A/B/C 的 `protocol`、`host`、`port` 来自 setUp 对 `baseUrl` 的解析，改 `baseUrl` 即可整体切换目标。
- 场景 B 的 200 个线程**共用同一个账号**。后端对 `(userId, activityId)` 有限流：60 秒内 20 次，
  超出返回 `42900`；同一用户重复抢购会命中 `UNIQUE(activity_id, user_id)` 返回 `40900`。因此
  B 的预期结果大致是：**1 个 `0`（抢到）、19 个 `40900`（重复/Lua 拒绝）、180 个 `42900`（限流）**，
  具体比例受线程调度影响。断言把 `40900/42900` 也算成功，是为了让“入口限流/防重”这条路径的
  延迟和错误率可观测，而不是把预期内的拒绝误判成脚本失败。
- 场景 C 的 body 只带 `shopId/productId/quantity`，金额完全由后端按数据库单价计算，客户端不传金额。

## 6. 指标口径

在 Aggregate Report / `aggregate.csv` 中读取：

| 指标 | 口径 |
|---|---|
| **QPS（吞吐）** | `Throughput` 列，单位 req/s；取 Total 行。包含 ramp-up 阶段，若要看稳态需延长循环或单独截取时间窗 |
| **P50** | `Median` 列。JMeter 的 Aggregate 用该列表示中位数 |
| **P95 / P99** | `95% Line` / `99% Line` 列 |
| **错误率** | `Error %` = 断言失败样本 / 总样本。场景 B 的 409/429 已被断言标成功，所以这里的错误率只统计**非预期**错误（5xx、连接失败、非 0/40900/42900 的业务码） |
| **平均/最大 RT** | `Average` / `Max`，单位 ms；P99 比平均值更能反映尾延迟 |
| **有效成功率** | `1 - 非预期错误率`；B 场景还要单独统计 HTTP 200/409/429 的分布 |

JTL 里 `responseCode` 是 HTTP 状态码，`success` 是断言后的布尔值。统计场景 B 的入口路径分布：

```powershell
$rows = Import-Csv benchmark/results/raw.jtl
$rows | Where-Object { $_.label -like '*seckill*' } |
  Group-Object responseCode |
  Select-Object Name, Count
```

排除 setUp 登录，只看三个业务场景：

```powershell
$rows | Where-Object { $_.label -ne 'POST /api/v1/auth/login' } |
  Group-Object label |
  Select-Object Name, Count
```

**重要**：场景 B 的 QPS 不能当作秒杀系统容量。单账号被限流到 20 次/60 秒，绝大多数请求在
限流器就被拒绝，根本没有进入 Redis Lua。它测的是“入口限流 + 防重”的响应，不是吞吐上限。
真实吞吐需要多账号（每线程独立 token）或多机压测，当前脚本按 T-LM-TR-46 要求使用单账号。

## 7. 结果文件

| 文件 | 内容 |
|---|---|
| `benchmark/results/summary.csv` | Summary Report：每个 label 的样本数、平均、Min/Max、错误率、吞吐 |
| `benchmark/results/aggregate.csv` | Aggregate Report：在 summary 基础上增加 Median、90%、95%、99% |
| `benchmark/results/raw.jtl` | `-l` 生成的原始样本，后续可做分位数/时间窗二次分析 |
| `benchmark/results/html/index.html` | `-e -o` 生成的 HTML 报告，便于归档和贴图 |

`results/` 下生成物已在 `benchmark/results/.gitignore` 中忽略，只保留 `.gitkeep`。

## 8. 常见问题

| 现象 | 排查 |
|---|---|
| 所有场景 401 | 登录失败或 token 未提取。用 GUI 看登录响应；确认 `phone/password`、`SERVER_PORT=18080`、响应里确实有 `data.accessToken` |
| 商品详情 404 | `productId` 不存在或不是 `status=1`；查 `product` 表 |
| 下单 409 | 库存不足、店铺歇业、商品跨店/下架；先执行 3.3 的库存 SQL |
| 秒杀 409 | 活动未开始/已结束、库存未预热、同一用户已抢过；查 `seckill_activity` 和 Redis key |
| 秒杀 429 | 预期内限流（单账号 20 次/60 秒），不是脚本故障 |
| 秒杀 500 / `50000` | Kafka 9092 不可用，或活动配置异常；看后端日志和 `jmeter.log` |
| `-o` 报目录非空 | 先删除 `benchmark/results/html` |
| 结果文件写到了 `bin/` | 没有在 `localmind/` 根目录启动 JMeter；换到根目录或改监听器的绝对路径 |

## 9. 相关文件

- 压测脚本：[`localmind-bench.jmx`](localmind-bench.jmx)
- 造数说明：[`seed-data.md`](seed-data.md)
- 基线报告模板：[`../docs/benchmark/report.md`](../docs/benchmark/report.md)
- 本地依赖：[`../docs/dev/local-stack.md`](../docs/dev/local-stack.md)
