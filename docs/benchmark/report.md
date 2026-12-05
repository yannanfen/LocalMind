# LocalMind 交易链路压测基线报告

| 项 | 内容 |
|---|---|
| 任务 | T-LM-TR-46（JMeter 压测脚本 + 基线报告） |
| 报告状态 | **模板，待实测** |
| 版本 | `v0.1-template` |
| 日期 | `<YYYY-MM-DD>` |
| 执行人 | `<姓名>` |
| 代码版本 | `<git rev-parse HEAD>` |
| 脚本 | [`benchmark/localmind-bench.jmx`](../../benchmark/localmind-bench.jmx) |
| 运行说明 | [`benchmark/README.md`](../../benchmark/README.md) |
| 造数说明 | [`benchmark/seed-data.md`](../../benchmark/seed-data.md) |

> 本文件是**报告模板**。除环境、场景配置、指标口径外，所有结果列均为 `待实测`；实测后把
> `待实测` 替换为数字，并保留原始结果文件路径。不要预填推测值。

## 1. 结论摘要

**总体结论：待实测。**

| 场景 | 是否达到预期 | 关键发现 |
|---|---|---|
| A 商品详情（读） | 待实测 | 待实测 |
| B 秒杀抢购（限流入口） | 待实测 | 待实测 |
| C 下单（写） | 待实测 | 待实测 |

一句话结论（实测后填写）：

> 待实测。

## 2. 测试环境

| 项 | 配置 |
|---|---|
| 机器 | 本机（压测机与被测机同一台） |
| CPU | 12 核 |
| 内存 | 15.2 GB |
| 操作系统 | `<Windows 11 / Linux，版本>` |
| JDK | Java 21（`<vendor/version>`） |
| JMeter | 5.6.3（CLI 模式，`-n`） |
| 后端 | Spring Boot 3.5.16，`localmind-bootstrap`，端口 **18080** |
| 启动参数 | `SERVER_PORT=18080` 或 `--server.port=18080`；其余默认 |
| MySQL | 本机 **3307**，库 `localmind`，账号 `localmind` |
| Redis | 本机 **6379**，无密码，单实例 |
| Kafka | 本机 **9092**，KRaft 单节点 |
| 网络 | 回环 `127.0.0.1`，无跨机网络延迟 |
| 压测时长 | `<开始时间> — <结束时间>`，约 `<N>` 分钟 |

**环境局限性（必须在结论中重申）：**

- 压测机与被测机共用 12 核 / 15.2 GB。JMeter 线程、JVM、MySQL、Redis、Kafka 互相抢 CPU，
  结果**偏乐观或抖动**，不能直接等同于生产容量。
- 回环网络没有真实 RTT，P50/P95 会比跨机部署低。
- MySQL、Redis、Kafka 均为**单机单实例**，无主从、无集群、无哨兵；结论只适用于当前本地栈。
- 未开启 APM/链路追踪，瓶颈定位依赖 Actuator、MySQL `SHOW PROCESSLIST` / 慢查询、Redis
  `INFO`、GC 日志等本机观测手段。

## 3. 测试数据与场景配置

### 3.1 数据状态

| 项 | 值 |
|---|---|
| 登录账号 | `13700000001` / `User@12345`（种子普通用户，**单账号**） |
| 店铺 | `shopId=1`，「阿香米线（厦门软件园店）」 |
| 商品 | `productId=1`，招牌过桥米线，单价 26.00 |
| 商品库存 | 抬到 `100000`（场景 C 需要 250 件） |
| 秒杀活动 | `activityId=1`，`status=1`，窗口覆盖测试时间 |
| 秒杀库存 | Redis `seckill:stock:1 = 1000`，`seckill:users:1` 已清空 |
| 优惠券 | 可选，100 张；当前脚本不传 `couponId` |

造数与重置步骤见 [`benchmark/seed-data.md`](../../benchmark/seed-data.md)。每次重跑前必须重置
商品库存、删除该账号的 `seckill_order`、重写 Redis 秒杀库存，并清掉 `seckill:req:*` 限流计数
（或等待 60 秒窗口过期），否则结果不可比。

### 3.2 场景配置

| 场景 | 线程数 | Ramp-up (s) | 循环 | 请求数 | 请求 |
|---|---:|---:|---:|---:|---|
| setUp 登录 | 1 | 1 | 1 | 1 | `POST /api/v1/auth/login` |
| A 商品详情 | 100 | 10 | 10 | 1000 | `GET /api/v1/products/{productId}` |
| B 秒杀抢购 | 200 | 1 | 1 | 200 | `POST /api/v1/seckill/activities/{activityId}/orders` |
| C 下单 | 50 | 5 | 5 | 250 | `POST /api/v1/orders` |
| **合计** | — | — | — | **1451** | — |

说明：

- 三个场景通过 TestPlan 的 `serialize_threadgroups=true` **串行执行**，避免读/写/秒杀互相干扰。
- setUp 只登录一次，token 通过 JMeter 全局属性共享；场景 B 的 200 个线程**共用同一账号**，
  因此会命中限流和防重逻辑，详见 4.3。
- 场景 C 的 body 为
  `{"shopId":1,"items":[{"productId":1,"quantity":1}]}`，客户端不传金额。

## 4. 实测结果

> 填写规则：每个场景至少跑 **3 轮**，取中位数轮次作为主结果；同时保留 3 轮原始数据。
> 单位：QPS 为 req/s，P50/P95/P99 为 ms，错误率为百分比。

### 4.1 汇总

| 场景 | 样本数 | QPS | P50 (ms) | P95 (ms) | P99 (ms) | 错误率 | 有效成功率 | 备注 |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| A 商品详情 | 1000 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 只读 |
| B 秒杀抢购 | 200 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 单账号，含预期 409/429 |
| C 下单 | 250 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 写 MySQL + Kafka |

> `有效成功率 = 1 - 非预期错误率`。场景 B 的 409/429 是**预期响应**，已在断言中计为成功，
> 不计入“错误率”；但仍需在 4.3 单独统计其分布。

### 4.2 场景 A：商品详情（读）

| 轮次 | 样本数 | QPS | P50 | P95 | P99 | 错误率 | 非预期错误数 |
|---|---:|---:|---:|---:|---:|---:|---:|
| Run 1 | 1000 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |
| Run 2 | 1000 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |
| Run 3 | 1000 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |

观测与备注：

- 待实测。
- 关注：100 线程是否打满 Tomcat 默认 200 线程；CPU 是否成为瓶颈；P99 是否出现 GC 尖刺。
- 若后端启用了商品缓存，需在报告中注明缓存是否命中（当前本地栈默认配置以实际为准）。

### 4.3 场景 B：秒杀抢购（限流入口）

**这不是秒杀吞吐测试。** 200 个线程共用一个账号，后端对 `(userId, activityId)` 限流
20 次/60 秒，超出返回 `42900`；同一用户重复抢购命中 `seckill_order` 的
`UNIQUE(activity_id, user_id)`，返回 `40900`。因此绝大多数请求在限流器/防重层就被拒绝，
没有进入 Redis Lua 扣减。

| 指标 | Run 1 | Run 2 | Run 3 |
|---|---:|---:|---:|
| 总样本 | 200 | 200 | 200 |
| `code=0`（抢到，`QUEUED`） | 待实测 | 待实测 | 待实测 |
| `code=40900`（重复/售罄/不可用） | 待实测 | 待实测 | 待实测 |
| `code=42900`（限流） | 待实测 | 待实测 | 待实测 |
| 非预期错误（5xx/连接失败/其他码） | 待实测 | 待实测 | 待实测 |
| QPS（全部请求） | 待实测 | 待实测 | 待实测 |
| P50（全部请求） | 待实测 | 待实测 | 待实测 |
| P95（全部请求） | 待实测 | 待实测 | 待实测 |
| P99（全部请求） | 待实测 | 待实测 | 待实测 |
| P95（仅 `code=0`） | 待实测 | 待实测 | 待实测 |

预期形态（用于判断脚本是否正常，不是实测结论）：约 `1 × 0` + `19 × 40900` + `180 × 42900`。
若 `code=0` 多于 1，检查 Redis `seckill:users:1` 与 `seckill_order` 是否在重跑前清干净；
若 `42900` 明显多于 180，通常是上一轮的 `seckill:req:*` 计数还没过期（等 60 秒或清 key）；
若 `42900` 明显少于 180，先看是否有大量请求在活动校验阶段就返回 409/500，而不是进入限流器。

观测与备注：

- 待实测。
- 限流响应本身很快，P50 会显著低于真实秒杀链路；不能拿这组 QPS 作为容量结论。
- 真实秒杀吞吐需要多账号（每线程独立 token）或多机施压，见 `seed-data.md` 第 6 节。

### 4.4 场景 C：下单（写）

| 轮次 | 样本数 | 成功订单数 | QPS | P50 | P95 | P99 | 错误率 |
|---|---:|---:|---:|---:|---:|---:|---:|
| Run 1 | 250 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |
| Run 2 | 250 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |
| Run 3 | 250 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 | 待实测 |

数据一致性抽查（实测后填写）：

```sql
-- 订单数应等于成功样本数（同一账号、同一时间段）
SELECT COUNT(*) FROM orders
WHERE user_id = (SELECT id FROM `user` WHERE phone = '13700000001')
  AND created_at >= '<测试开始时间>';

-- 库存扣减应等于成功订单的商品件数
SELECT stock FROM product WHERE id = 1;

-- Outbox 应有对应事件
SELECT COUNT(*) FROM outbox_event
WHERE event_type = 'ORDER_CREATED'
  AND created_at >= '<测试开始时间>';
```

观测与备注：

- 待实测。
- 关注：Hikari 连接池（`maximum-pool-size=20`）是否排队、3 秒 `connection-timeout` 是否触发、
  MySQL 写入与 `order:expire` ZSet 的耗时、Kafka 发送是否拖尾。
- 若错误率异常，优先看 `40900`（库存不足/店铺歇业）与 `50000`（DB/Kafka）。

## 5. 指标口径

| 指标 | 来源 | 口径 |
|---|---|---|
| QPS | Aggregate Report `Throughput` | req/s，含 ramp-up 阶段；Total 行 |
| P50 | `Median` | 中位数 |
| P95 / P99 | `95% Line` / `99% Line` | 95/99 分位 |
| 错误率 | `Error %` | 断言失败样本 / 总样本；非预期错误 |
| 平均 / 最大 | `Average` / `Max` | ms |
| 响应码分布 | `raw.jtl` 的 `responseCode` | 场景 B 必须单独统计 |

完整说明和统计命令见 [`benchmark/README.md`](../../benchmark/README.md) 第 6 节。

## 6. 已知瓶颈假设与验证方法

以下为**假设**，不是实测结论；实测时逐项确认并填写“结论”列。

| # | 假设 | 依据 | 验证方法 | 结论 |
|---|---|---|---|---|
| 1 | MySQL 单机是写路径瓶颈 | 场景 C 每单写 `orders`、`order_item`、`outbox_event`，还要更新库存；单实例无主从 | 观察 MySQL CPU、磁盘 IO、`SHOW ENGINE INNODB STATUS`、慢查询；对比提高/降低线程数时 QPS 是否线性 | 待实测 |
| 2 | Hikari 连接池 20 导致排队 | `maximum-pool-size: 20`、`connection-timeout: 3000`；场景 C 50 线程、A 100 线程均超过池大小 | 看 `hikaricp.connections.active/pending`、是否出现 `Connection is not available, request timed out after 3000ms`；做 20 vs 50 池大小对照 | 待实测 |
| 3 | GC 造成 P99 尖刺 | Java 21 默认 G1；高分配率下 Young GC / Mixed GC 会暂停 | 开 `-Xlog:gc*`，用 `jcmd <pid> GC.heap_info`；对齐 P99 时间点与 GC 日志 | 待实测 |
| 4 | Redis 单线程 / Lua 是秒杀瓶颈 | 单实例 Redis，扣减走 Lua；限流也用 Redis | `redis-cli --latency`、`INFO commandstats`、`SLOWLOG`；多账号压测时观察 Redis CPU | 待实测 |
| 5 | Kafka 发送拖慢秒杀 | 抢购成功后同步发送 Kafka，失败会补偿并抛 500 | 看 producer 延迟/错误、Kafka 9092 可用性；对比 Kafka 正常/降级 | 待实测 |
| 6 | Tomcat 线程数上限 | 默认 `max-threads=200`；场景 B 200 线程、场景 A 100 线程 | `tomcat.threads.busy`、`tomcat.threads.config.max`；观察是否排队 | 待实测 |
| 7 | 单账号限流掩盖真实容量 | 场景 B 20 次/60 秒；绝大多数请求 429 | 429 占比；多账号改造后复测 | 待实测 |
| 8 | 压测机与被测机抢 CPU | 同机 12 核，JMeter + JVM + MySQL + Redis + Kafka | 压测时看总 CPU、`% Processor Time`；换第二台机器施压对照 | 待实测 |

## 7. 结论与后续动作

**结论：待实测。**

实测后至少回答：

1. 三个场景的 QPS、P50/P95/P99、错误率分别是多少？是否满足验收口径？
2. 哪个环节最先饱和：Tomcat 线程、Hikari 连接池、MySQL、Redis、Kafka，还是压测机 CPU？
3. 场景 B 的 `0/40900/42900` 分布是否符合预期？是否存在非预期 5xx？
4. 场景 C 是否存在超卖、重复下单、库存与订单不一致？
5. 与上一次基线相比，指标是变好还是变差？变化由哪个提交/配置引起？

后续动作（实测后填写）：

- [ ] 待实测：补充多账号秒杀压测，得到真实 Lua 吞吐。
- [ ] 待实测：做连接池 20 vs 50 对照实验。
- [ ] 待实测：补 GC 日志与 P99 对齐分析。
- [ ] 待实测：把实测数字回填到本报告，并把原始结果归档到 `docs/benchmark/` 或附件的只读位置。

## 8. 附录

### 8.1 复现命令

在仓库根目录 `localmind/`：

```powershell
New-Item -ItemType Directory -Force benchmark/results | Out-Null
Remove-Item benchmark/results/*.csv,benchmark/results/*.jtl -ErrorAction SilentlyContinue
Remove-Item -Recurse -Force benchmark/results/html -ErrorAction SilentlyContinue

jmeter -n -t benchmark/localmind-bench.jmx `
  -l benchmark/results/raw.jtl `
  -e -o benchmark/results/html
```

### 8.2 原始结果文件

| 文件 | 说明 |
|---|---|
| `benchmark/results/summary.csv` | Summary Report |
| `benchmark/results/aggregate.csv` | Aggregate Report（含 P50/P95/P99） |
| `benchmark/results/raw.jtl` | 原始样本 |
| `benchmark/results/html/index.html` | HTML 报告 |

### 8.3 变更记录

| 日期 | 版本 | 变更 | 作者 |
|---|---|---|---|
| `<YYYY-MM-DD>` | `v0.1-template` | 初始模板，结果待实测 | `<姓名>` |
