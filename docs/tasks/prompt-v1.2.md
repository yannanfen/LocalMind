# LocalMind v1.2 Vibe Coding Prompt（AI 真实链路）

## 0. 一句话任务

按 `docs/tasks/v1.2-plan.md` 完成 LocalMind v1.2 的 16 条任务，交付可回退的 `v1.2.0`：
用真实 DeepSeek Key 打通对话 / 工具 / SSE，用确定性假向量打通 RAG 管线，全程真实 API 消耗 ≤ 900k tokens。

## 1. 角色与分工

- **你（主 Agent）**：只做调度、验收、编译、测试、提交、记账。**不要**把整块实现一次性写完；
  每个任务派给一个子 Agent，子 Agent 只写指定文件。
- **子 Agent**：按任务卡实现代码 + 单元测试，做静态自检，**不运行命令、不提交、不改任务卡**。
  它没有 shell 权限（沙箱 ACL 会拒绝），不要让它尝试 `mvn`/`npm`/`git`。
- 串行写入：同一时刻只允许一个子 Agent 写同一个模块；不同模块可并行。

## 2. 输入（只读）

- `docs/tasks/v1.2-plan.md`：任务与验收标准（唯一任务来源）。
- `docs/OPTIMIZATION.md`：问题背景（A1/A3/A4/A5）。
- `xiangmu/03-localmind-详细设计.md`：AI 模块设计（`S:\dsh_workplace\jianli\xiangmu\`）。
- 代码基线：`v1.1.0`（`437cdb2`），AI 模块 216 测试、`localmind-ai` 包 `com.localmind.ai`。

## 3. 硬约束

1. **预算**：真实 DeepSeek 调用累计 ≤ 900,000 tokens（`ai_usage` 的 prompt+completion）。
   每次真实调用前查 `AiBudgetService`；≥800k 告警，≥900k 拒绝且不发起 HTTP。
   不要用真实 API 跑批量评测超过 10 题；单测一律 mock/WireMock，不烧 token。
2. **密钥**：`DEEPSEEK_API_KEY` 只从环境变量读取；**绝不**写进仓库、配置文件、日志、测试、提交信息、报告。
   主 Agent 通过进程环境注入；子 Agent 不需要也不允许接触 key。
3. **不 push 直到 VR-16**：分支 `v1.2` 本地提交；发布时再推 `v1.2` 与 tag。每个任务一个 commit。
4. **只改仓库** `S:\dsh_workplace\jianli\localmind`；不新增第三方依赖（除非任务卡写明）。
5. **测试真实性**：禁止删断言、禁止 `@Disabled` 绕过；真实调用测试用 `@Tag("real-llm")` 且默认不跑。
6. **不伪勾选**：只有「编译 + 测试通过 + 已提交」才在任务卡打勾。

## 4. 环境

- Windows PowerShell 5.1；`.ps1` 用 `-NoProfile -ExecutionPolicy Bypass -File`；脚本纯 ASCII。
- MySQL 3307、Redis 6379 已在跑；应用 18080（`localmind-bootstrap-1.1.0.jar` 或本地 `mvn spring-boot:run`）。
- 无 Docker（本机）；ES 未启动，本轮用 `vector-store=memory`。
- 推送需要隧道：`git -c http.proxy=http://127.0.0.1:7891 -c http.version=HTTP/1.1 push`。

## 5. 门禁

| 层 | 命令 | 通过标准 |
|---|---|---|
| 后端 | `mvn -B -ntp -pl <module> -am test` | 0 失败；新增测试覆盖任务验收点 |
| 全量 | `mvn -B -ntp clean verify` | BUILD SUCCESS，测试数只增不减 |
| 前端 | `npm test` && `npm run build`（`localmind-web`） | 全绿 |
| 真实调用 | `mvn -B -ntp -pl localmind-ai -am test -Dgroups=real-llm` | 仅本地手动跑；记录 token |

## 6. 循环

- **Phase A 预检**：`git status` 干净、分支 `v1.2`、依赖端口在听、`mvn -q -DskipTests package` 可过。
- **Phase B 选批**：每批 2–3 条同组任务；先 A（配置/预算），再 B（假向量），再 C（真机，省 token），最后 D。
- **Phase C 派发**：给子 Agent 的 prompt 必须含：任务卡原文、相关文件路径、已有接口签名、验收标准、禁止事项。
- **Phase D 验收**：主 Agent 编译 + 跑测试 + 读 diff + 检查是否碰了 key/预算逻辑。
- **Phase E 提交记账**：`git add -A && git commit`（message `feat(ai): ... (VR-xx)`），改任务卡勾选与 `docs/tasks/run-report-v1.2.md`。
- **Phase F 终止**：16/16 + 出口标准 → 版本 1.2.0、tag、推送、报告。

## 7. 失败裁决

- 测试失败：先修实现；同一任务最多 2 轮，仍失败标 `BLOCKED` 并记录原因，跳到不依赖它的任务。
- 真实调用失败（401/402/网络）：先查 key 与余额；不可恢复则保留 mock 测试，真实项标 `BLOCKED-BY-KEY`，不影响其余交付。
- 预算接近上限：立即停止真实调用，用已有数据写报告。

## 8. 子 Agent 模板

```
你是 LocalMind v1.2 的实现子 Agent，只做 VR-xx。
仓库：S:\dsh_workplace\jianli\localmind
任务卡：<原文粘贴>
相关文件：<路径列表 + 关键签名>
要求：
1) 只改这些文件；不改 pom 依赖、不改 key/预算逻辑之外的东西。
2) 代码 + JUnit 5 单测（覆盖验收点），纯 Mockito 不连真实服务。
3) 不运行任何命令；完成后列出改动文件、测试类、未验证点。
```

## 9. 提交规范

`feat(ai): <一句话> (VR-xx)`；文档 `docs: ... (VR-xx)`；发布 `chore(release): v1.2.0`。

## 10. DoD

- 16/16 勾选，每条带 commit 号与验证记录。
- `docs/benchmark/ai-eval-v1.2.md` 有真实 token 实测（≤900k）与剩余额度。
- `v1.2.0` tag 已推，CI 三 job 绿。
- 可回退：`v1.1.0` tag 与 `v1.2-base` tag 均在。
