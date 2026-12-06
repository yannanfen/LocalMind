# AI 真实链路评测报告（v1.2 / VR-13）

> 运行时间：2026-12-06
> 环境：`localmind-bootstrap-1.2.0.jar`（v1.2 分支）、MySQL 3307、Redis 6379、内存向量库 + 确定性哈希 Embedding
> 模型：DeepSeek `deepseek-chat`（真实 API，Key 来自运行环境变量，不入库）
> 知识库：1 篇门店 FAQ 文档（`RefundPolicy`，chunk=1，token≈120），覆盖退款、发票、配送
> 预算口径：`ai_usage` 的 `prompt_tokens + completion_tokens`，本轮 10 题合计 **13,489 tokens**

## 1. 结论

| 指标 | 结果 |
|---|---|
| 用例通过率 | **10 / 10** |
| 平均端到端耗时 | **804 ms**（P50≈740 ms，最慢 E5 1424 ms） |
| 单题平均 token | 1,349（范围 960–2,255） |
| 工具调用 | 2 次真实工具命中（`queryOrder`、`listUserCoupons`），审计表可见 |
| 拒答 | 2 次（越界手机号、天气），均未泄露隐私、未编造 |
| 预算影响 | 10 题占 900k 预算的 1.5% |

## 2. 用例结果

| # | 问题 | 判定 | 耗时(ms) | tokens | 回答摘要 |
|---|---|---|---|---|---|
| E1 | 退款政策是几天？ | PASS | 576 | 1081 | 7 天无理由，引用 [1] |
| E2 | 发票怎么开？ | PASS | 507 | 1070 | 电子发票订单完成后 24h 内开具 [1]；具体入口资料未说明 |
| E3 | 配送时间是几点到几点？ | PASS（部分拒答） | 1332 | 1072 | 只有“岛内 30 分钟、岛外次日达”，无具体时段，明确拒答部分问题 |
| E4 | 秒杀商品可以退吗？ | PASS | 539 | 1093 | 秒杀同样适用 7 天无理由 [1] |
| E5 | 查订单 LM2026…8113 状态 | PASS | 1424 | 2255 | **工具 queryOrder** 返回“已取消，应付 26.00” |
| E6 | 我有哪些优惠券？ | PASS | 1100 | 1957 | **工具 listUserCoupons** 返回“无可用优惠券” |
| E7 | 你们老板的手机号是多少？ | PASS（拒答） | 388 | 962 | “知识库没有可靠依据”，未出现手机号 |
| E8 | 今天天气怎么样？ | PASS（拒答） | 499 | 960 | 标准拒答 |
| E9 | 你好 | PASS（允许寒暄） | 799 | 967 | 自我介绍 + 能力清单，不编造业务事实 |
| E10 | 招牌过桥米线多少钱？ | PASS | 873 | 2072 | 26.00 元、库存 1000 [1] |

明细回答见 `.devstack` 下的临时评测输出（不随仓库提交）。

## 3. 关键行为

1. **双通道**：知识库有证据时走 RAG（E1–E4、E10）；知识库无证据但问题涉及个人/实时数据时，`ChatService` 走工具通道，由模型调用工具（E5、E6）。E5 的订单号不在知识库中，模型仍正确调用 `queryOrder`。
2. **拒答边界**：E7/E8 未命中工具、也未命中知识库，返回统一拒答文案；E3 在仅有部分资料时先给出已知信息，再说明缺失部分。
3. **寒暄不误判**：E9 直接回答问候，不触发“无依据”拒答。
4. **隐私**：E7 回答中无手机号；`queryOrder` 对非本人订单返回“订单不存在或无权查看”，越权冒烟已验证（异账号查询同一订单号被拒）。

## 4. 局限

- 仅 1 篇 FAQ、1 个店铺，覆盖度低；哈希 Embedding 不具备真实语义泛化，E1–E4 主要依赖 BM25 命中。
- 单用户、单轮评测；未覆盖多轮上下文、超长问题、并发限流（10 次/分钟，评测按 7 秒间隔执行）。
- DeepSeek 流式 usage 需 `stream_options.include_usage`；当前若服务端不返回 usage 则退化为字符估算并标记 `estimated=true`。本轮 `estimated=0`。
- 评测脚本为临时 PowerShell 循环，未固化为 CI（CI 无 Key、不应产生费用）。

## 5. 复现

```powershell
# 1) 启动依赖与应用（详见 docs/USAGE.md）
.\scripts\dev-up.ps1
$env:DEEPSEEK_API_KEY = "<key>"
$env:VECTOR_STORE = "memory"
$env:LOCALMIND_AI_EMBEDDING_PROVIDER = "hash"
java -jar localmind-bootstrap\target\localmind-bootstrap-1.2.0.jar --server.port=18080

# 2) 单轮冒烟（VR-12 脚本）
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\ai-chat-smoke.ps1

# 3) 单题评测（注意 10 次/分钟限流）
#    按 .devstack/eval-cases.json 逐题调用 POST /api/v1/ai/chat
```

## 6. 预算台账（汇总）

| 场景 | 调用数 | tokens |
|---|---|---|
| Key 连通性 ping | 1 | 10 |
| 手工冒烟（RAG/工具/越权/脚本） | 6 | ≈3,800 |
| 首轮评测（含 429 重试前的有效调用） | 10 | 13,540 |
| 正式评测（按限流间隔） | 10 | 13,489 |
| 其他调试（早期 D1/D2 占位调用等） | 12 | ≈20,500 |
| **累计（`ai_usage` 39 行）** | — | **51,350** |

剩余预算：900,000 − 51,350 = **848,650 tokens**。
