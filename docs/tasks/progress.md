# LocalMind v1.1 任务总览

> 基线：`v1.0.0`（`70c08da`）→ 目标：`v1.1.0`（可复现与安全）
> 范围来源：`docs/OPTIMIZATION.md` §3 的 v1.1 行：**E1、E3、S1、S2、O1、D2**
> 每个任务 0.5–2h；勾选规则：**验证命令通过 + 已提交** 才打勾，并写提交号。

## 仪表盘

| 工作流 | 任务文件 | 任务数 | 已完成 | 状态 |
|---|---|---|---|---|
| CI/E1 | [`v1.1-ci.md`](v1.1-ci.md) | 4 | 4 | 已完成 |
| 数据库/E3 | [`v1.1-db.md`](v1.1-db.md) | 6 | 6 | 已完成 |
| 安全/S1+S2 | [`v1.1-security.md`](v1.1-security.md) | 4 | 4 | 已完成 |
| 部署/O1 | [`v1.1-compose.md`](v1.1-compose.md) | 5 | 5 | 已完成 |
| 文档/D2 | [`v1.1-docs.md`](v1.1-docs.md) | 3 | 3 | 已完成 |
| **合计** | | **22** | **22** | **100%** |

## 执行顺序（有依赖）

1. **CI**（已修）：后端 services + 前端 job 先绿，后续所有改动才有可信回验。
2. **DB 迁移**：Flyway 接管建表，CI 与本地都走同一套脚本。
3. **安全**：JWT 无默认密钥 + WS 鉴权，依赖 DB 不影响，可与 2 并行。
4. **部署**：Dockerfile + compose + smoke，必须在 2/3 之后（镜像里跑迁移与鉴权）。
5. **文档**：最后统一更新 USAGE/README，再升版本、打 tag。

## v1.1 出口标准（全部满足才算完成）

- [ ] `mvn -B -ntp verify` 本地通过（MySQL 3307 + Redis 6379 起）
- [ ] `npm test` 与 `npm run build` 通过
- [ ] GitHub Actions 两个 job 全绿（后端 + 前端 + compose）
- [ ] `docker compose up -d --build` 一条命令起全栈，`scripts/smoke.sh` 全通过
- [ ] `prod` 档在没有 `JWT_SECRET` 时启动失败；`/ws/voice` 无 token 握手 401
- [ ] 空库启动、已有库升级、重复启动三种场景都成功
- [ ] 版本号 `1.1.0`、CHANGELOG 有 `[1.1.0]`、tag `v1.1.0` 已推送
- [ ] README/USAGE 的 Docker 路径实测可照做

## 记账规则

- 每完成一批（1–3 条）更新对应文件复选框与本页仪表盘。
- 提交信息：`feat|fix|test|docs|chore(scope): 说明 (OP-XXX-nn)`。
- 失败两次仍不通过：在任务行写 `BLOCKED` + 原因，继续不依赖它的任务，不伪勾选。
- 验收记录追加到 `docs/tasks/run-report-v1.1.md`（时间、提交号、命令、结果、偏差）。
