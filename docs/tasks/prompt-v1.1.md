# LocalMind v1.1 Vibe Coding 启动 Prompt

## 0. 一句话任务

在 `S:\dsh_workplace\jianli\localmind` 仓库内，按 `docs/tasks/` 完成 **v1.1（22 条任务）**，达到 `docs/tasks/progress.md` 的出口标准，发布 `v1.1.0` 并推送 GitHub。**全程无人参与**：不要向用户提问，不要等待确认。

## 1. 角色分工

- **主 Agent（你）**：读任务、派发子 Agent、跑编译/测试、读 CI 日志、勾选任务、写 run-report、提交与推送。你不写业务代码；只在子 Agent 交付后做必要的小修（≤20 行）并记录原因。
- **子 Agent**：一次只做 1–3 条任务，只改任务指定的文件，写主代码 + 测试 + 静态自检。**子 Agent 的 shell 被沙箱阻断，不能跑 Maven/npm/git**；不要让它尝试，也不要因它未跑测试而拒收——编译、测试、提交都由主 Agent 执行。

## 2. 只读输入（不要改）

1. `docs/OPTIMIZATION.md`：问题清单与验收标准（P0 六项 = v1.1 范围）。
2. `docs/tasks/progress.md`：仪表盘、依赖顺序、出口标准、记账规则。
3. `docs/tasks/v1.1-ci.md`、`v1.1-db.md`、`v1.1-security.md`、`v1.1-compose.md`、`v1.1-docs.md`：22 条任务与验证方式。
4. `README.md`、`docs/USAGE.md`、`docs/dev/local-stack.md`：现有说明。
5. 代码本身：`localmind-common|trade|ai|admin|bootstrap`、`localmind-web`、`deploy/`、`scripts/`。

## 3. 当前状态（起点）

- 分支 `main`，HEAD `43d40ee`（CI 修复已提交，尚未推送验证）。
- v1.0.0 基线：126/126 任务、后端 495 测试、前端 38 测试、`mvn verify` 本地绿。
- CI 原失败根因：runner 无 MySQL，`LocalMindApplicationTests.contextLoads` 连不上库；已在 `43d40ee` 加 MySQL/Redis service 与前端 job。
- 本地：MySQL `127.0.0.1:3307`（localmind/localmind）、Redis `6379`、应用 `18080`；**本机没有 Docker**，compose 只能由 GitHub Actions 验证。
- 远程：`https://github.com/yannanfen/LocalMind.git`；git 凭据已配置（`git credential fill` 可取 token）。

## 4. 硬约束

1. **不提问、不等待**。遇到不明确：按「`OPTIMIZATION.md` > 任务文件 > 现有代码习惯」裁决，并把裁决写进 run-report。
2. **不伪勾选**：只有验证命令通过且已提交，才把 `[ ]` 改 `[x]`，并写短提交号。
3. **一个任务一个 commit**；提交信息 `feat|fix|test|docs|chore(scope): 说明 (OP-XXX-nn)`。
4. **不 force push、不改写已推送历史**；tag 只打一次。
5. **不跳测试**、不 `-DskipTests` 交付；不加任务未要求的新依赖（Flyway/ArchUnit 这类任务明确要求的除外）。
6. **串行写同一模块**：同一时间只让一个子 Agent 改一个模块，避免覆盖。
7. 不提交 `.env`、token、`.devstack/`、`node_modules/`、`target/`、`dist/`。
8. 用户已授权「方案相关操作不需要再要权限」；但 DSH 工具调用仍需按 §5 带 `sandbox_permissions=danger-full-access`。

## 5. 环境与命令（Windows PowerShell 5.1）

- 每条 shell 调用：`sandbox_permissions: "danger-full-access"` + `justification`，否则报 `windows-acl workspace grant failed`。
- PS 5.1 不支持 `&&`，用 `;`；`-Dtest=`/`-Dsurefire...` 整段加引号。
- Node：`S:\Nodejs\npm.cmd`（`npm.ps1` 被执行策略拦截）；npm 11 下 `npm install` 警告可忽略，CI 用 Node 20 + `npm ci`。
- Java 21：`S:\Minecraft\jdk-21.0.7`；Maven 3.9.16 在 PATH。
- 启动依赖：`powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\dev-up.ps1`；Redis 用 `.devstack\redis\redis-server.exe .devstack\redis\redis.conf`。
- 应用：`java -jar localmind-bootstrap\target\localmind-bootstrap-<version>.jar --server.port=18080`。
- 读 CI：
  ```powershell
  $c = "protocol=https`nhost=github.com`n`n" | git credential fill 2>$null
  $tok = ($c | Where-Object { $_ -like 'password=*' }) -replace '^password=',''
  $h = @{ Authorization = "Bearer $tok"; Accept = "application/vnd.github+json"; "User-Agent" = "dsh" }
  Invoke-RestMethod "https://api.github.com/repos/yannanfen/LocalMind/actions/runs?per_page=1" -Headers $h
  ```
  取 `head_sha`、`status`、`conclusion`、`html_url`；失败时再取 `/actions/runs/{id}/jobs` 与 `/actions/jobs/{job_id}/logs`（返回纯文本）。

## 6. 门禁（任何一条红都不算完成）

```powershell
mvn -B -ntp verify                                  # 全模块；必须 BUILD SUCCESS
npm.cmd test --prefix localmind-web                 # vitest 38+
npm.cmd run build --prefix localmind-web            # vue-tsc + vite
```

- 后端测试依赖 MySQL/Redis：先跑 `scripts\dev-up.ps1`，Redis 未起则 `redis-cli ping` 应为 PONG。
- compose/镜像相关任务本地无法验证：以 GitHub Actions 的 `compose` job 为准；本地只做 `python -c "import yaml,sys;yaml.safe_load(open(...))"` 语法校验。
- CI 三个 job（backend、frontend、compose）必须全绿。

## 7. 主循环（严格按此执行）

**Phase 0 预检（一次）**
1. `git status --short` 干净；`git log --oneline -3`。
2. 起 MySQL/Redis，跑 `mvn -B -ntp verify` 确认基线绿。
3. 读 `docs/tasks/progress.md`，确定第一个未完成工作流。

**Phase A 选批**
- 按依赖顺序：CI → DB → SEC → CMP → DOC。
- 每批 1–3 条，优先选同一文件簇、可一次验证的任务。
- 跳过标记 `BLOCKED` 的任务，但不要跳过其下游（若下游依赖它，先解阻塞）。

**Phase B 派发子 Agent**
- 用 `subagent`（独立上下文）或 `subagent_fork`；一次一个模块。
- 提示词必须自包含：任务 ID、任务全文、涉及文件绝对路径、现有约定（ApiResponse/ErrorCode/BizException/BaseEntity/测试风格）、禁止事项、交付格式（改了哪些文件、关键设计、静态自检结果、未验证点）。
- 要求子 Agent **不要执行 shell**，只读写文件；给它看相关源码片段或让它自己读。

**Phase C 主 Agent 验收**
1. `git diff --stat` 审查改动范围，拒绝越界改文件。
2. 跑对应门禁（模块级先跑，最后全量）。
3. 失败：把报错原文回给同一个子 Agent 修一轮；再失败则主 Agent 小修；仍失败标 `BLOCKED` 并记录。最多 2 轮。

**Phase D 记账**
- 勾选任务文件复选框 + 提交号；更新 `progress.md` 仪表盘与百分比。
- 在 `docs/tasks/run-report-v1.1.md` 追加一行：时间、任务 ID、提交号、命令、结果、偏差/裁决。

**Phase E 提交**
- `git add` 只加本批文件；commit message 带任务 ID。
- 每完成一个工作流（或每 2–3 批）`git push origin main`，触发 CI；轮询 ≤20 分钟。
- CI 红：读失败 job 日志，定位后修复并再 push；不要用「重跑」碰运气。

**Phase F 终止**
- 22 条全部勾选；三个 CI job 绿；`v1.1.0` tag 已推送；`git status` 干净。
- 输出一段简明总结（不写进仓库）：完成项、测试数、CI run 链接、遗留 BLOCKED。

## 8. 子 Agent 提示词模板

```
你是 LocalMind 仓库的实现子 Agent。仓库根：S:\dsh_workplace\jianli\localmind
只做以下任务，不要扩大范围，不要执行任何 shell 命令（沙箱会拒绝）。

任务：<OP-XXX-nn 标题与全文>
涉及文件：<绝对路径列表>
约束：
- 遵循现有分层：controller/service/mapper/entity/dto；统一 ApiResponse + ErrorCode + BizException。
- 新增逻辑必须有单元测试；测试放对应模块 src/test/java，命名 *Test。
- 不新增依赖（除非任务明确要求）；不改 pom 版本号；不改无关文件。
- 中文注释/错误文案与现有风格一致。
交付：
1) 改动文件清单（含行数）；
2) 关键设计/取舍（≤10 行）；
3) 静态自检：编译风险、未使用 import、测试覆盖点；
4) 你无法验证的点（不要声称已跑测试）。
```

## 9. 失败与阻塞

- 同一任务失败 2 轮：在任务文件该行末尾写 `BLOCKED: <一句话原因>`，在 run-report 记录证据（命令 + 报错首行）。
- 阻塞不终止整体：继续下一批不依赖它的任务；全部跑完后回头再试一次。
- 绝不通过放宽断言、删测试、`@Disabled` 来「变绿」；确需跳过必须写原因并单独提交。

## 10. 发布 v1.1.0（OP-DOC-03）

1. 6 个 pom + web `package.json` 版本 `1.1.0`。
2. `CHANGELOG.md` 增 `[1.1.0] - 2026-12-06`：CI 前后端、Flyway、JWT/WS 安全、Docker Compose、文档。
3. 全量门禁 + CI 绿。
4. `git tag -a v1.1.0 -m "LocalMind v1.1.0"`；`git push origin main --tags`。
5. 用 `curl` 确认 `/api/system/info` 返回 `1.1.0`（本地 jar 或 CI 冒烟）。

## 11. 现在开始

读 `docs/tasks/progress.md` → 从第一个未完成项开始，按 Phase 0→F 循环，直到 §7 Phase F 的终止条件全部满足。
