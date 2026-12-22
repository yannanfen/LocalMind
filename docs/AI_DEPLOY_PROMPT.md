# LocalMind AI 一键部署 Prompt

> 用法：把下面「复制这段 Prompt」的整段内容发给能操作本机终端与 SSH 的 AI 编程助手（Codex、Claude Code、DeepSeek Harness 等）。
> 助手会先向你索取必要信息，再按仓库内 [docs/DEPLOYMENT.md](DEPLOYMENT.md) 与 `deploy/` 目录的脚本完成部署。
> 仓库：<https://github.com/yannanfen/LocalMind>

## 复制这段 Prompt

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

## 你需要先准备

| 项目 | 说明 |
|---|---|
| Linux 服务器 | 建议 Ubuntu 22.04/24.04，≥2 核 / 2 GB 内存 / 30 GB 磁盘；安全组放行 TCP 22、80 |
| SSH 登录信息 | IP、用户名、端口、私钥路径或密码 |
| 管理员初始账号 | 自己设定的 11 位手机号 + 至少 8 位密码（无默认值，首次建号后改环境变量不会修改已有账号） |
| DeepSeek API Key（可选） | 由你填写，只写入服务器运行时配置；不填则 AI 对话不可用，其余功能正常 |
| GitHub 写权限（可选） | 用于配置 GitHub Actions 自动部署的 Secrets 与 Environment |

## 部署完成后你应该看到

- 公网 `http://<服务器IP>/` 返回首页 200，`/actuator/health` 与 `/swagger-ui` 不对外暴露。
- 服务器本机 `http://127.0.0.1:18081/actuator/health` 返回 `{"status":"UP"}`，4 个容器 healthy。
- `scripts/smoke.sh` 全部 PASS。
- 仓库、前端构建产物和 git 历史中没有任何真实 API Key 或管理员默认密码。
