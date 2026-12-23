# LocalMind 单机演示部署手册

> 状态（2026-12-23）：v1.3.1 已部署到腾讯云轻量服务器 `175.178.217.36`（v1.3.0 数据与知识库丰富版 + 首次安装种子顺序修复，发布记录见第 12 节），`main` 分支已接入 GitHub Actions 自动部署。
> 公网入口走 **80 端口**（云防火墙默认放行），已从开发机完成首页、登录与真实 AI SSE 的端到端验证；`18080` 仅保留为服务器本机备用入口。

- 访问地址：<http://175.178.217.36>
- 部署分支：`main`（`.github/workflows/deploy.yml`，push 到 `main` 或手动触发）
- 当前 release：`224aefdae7cf1be046f564efa0163c42fed7ed3a`（v1.3.1，`/opt/localmind/current` 指向该目录；上一版 `5d6075a94631a09e706e486fb7ba26a234aa266a`、`c715efbd06877e4ceef3b9a822b560ec35a3f653`、`9e2f45fae2f71697ce76a36492c1b5596e09ef0e` 与旧的手工 release `v1.2.0-20261222-1531` 保留用于回滚）
- 主机：Ubuntu 24.04 LTS，2 vCPU / 2 GB 内存 / 50 GB 磁盘，Docker 29 + Compose v2 + Nginx 1.24
- 演示账号：登录页只展示普通用户演示账号；管理员账号与其余凭据由部署者自行设置，只保存在服务器 `/opt/localmind/shared/localmind.conf`（chmod 600，**仓库之外**）

本文所有命令都标注执行位置：`[本机]` 为开发机（Windows PowerShell），`[服务器]` 为通过 SSH 登录后的 bash。

---

## 1. 架构

```text
浏览器
  │  http://175.178.217.36  （80 端口）
  ▼
Nginx（宿主机，监听 80 为公网入口，18080 为本机备用入口）
  ├─ /            → /opt/localmind/current/www（Vue3 构建产物，SPA 回退到 /index.html）
  ├─ /assets/     → 长缓存静态资源
  ├─ /api/        → 反向代理 http://127.0.0.1:18081 （proxy_buffering off，支持 SSE）
  └─ /actuator/ /v3/api-docs /swagger-ui → 404（不对外暴露）
  ▼
Docker Compose 项目 localmind（/opt/localmind/shared/docker-compose.prod.yml）
  ├─ localmind-app    eclipse-temurin:21-jre-jammy，挂载 /opt/localmind/current/app.jar，127.0.0.1:18081→18080
  ├─ localmind-mysql  mysql:8.0，仅容器网络，数据卷 mysql-data
  ├─ localmind-redis  redis:7-alpine，仅容器网络，数据卷 redis-data
  └─ localmind-kafka  apache/kafka:3.8.0（KRaft 单节点），仅容器网络，数据卷 kafka-data
```

资源预算（面向 2 GB 机器）：

| 容器 | mem_limit | JVM / 堆参数 | 实测占用 |
|---|---|---|---|
| app | 760m | `-Xms160m -Xmx448m -XX:MaxMetaspaceSize=192m` | ~420 MiB |
| kafka | 480m | `KAFKA_HEAP_OPTS=-Xms128m -Xmx256m`，关闭 log cleaner | ~203 MiB |
| mysql | 430m | `innodb-buffer-pool-size=96M`、`performance-schema=OFF` | ~199 MiB |
| redis | 96m | `maxmemory 64mb`、`noeviction`、AOF 开启 | ~7 MiB |

宿主机另有 1.9 GB swap（`/swap.img`，系统自带）。

说明：

- **未部署 Elasticsearch**：2 GB 内存放不下。应用以 `VECTOR_STORE=memory` 启动，知识库向量索引在进程内存里（文件与元数据在 MySQL / `kb-data` 卷中持久化）；v1.3.0 起应用启动后由 `DemoKbSeeder` 自动导入/重建 24 篇内置文档的索引。`ES_HEALTH=false`。
- **未部署语音 ASR/TTS**：v1.2 未引入真实语音模型，保持可替换骨架。
- 嵌入模型为确定性 `hash`（线上在运行时配置里显式设置 `LOCALMIND_AI_EMBEDDING_PROVIDER=hash`，`SILICONFLOW_API_KEY` 为占位值）；对话走真实 `deepseek-chat`。配置真实 SiliconFlow Key 后可切 `spring-ai`（BGE-M3）并重建索引。
- `SPRING_PROFILES_ACTIVE=dev`：单机演示需要种子账号，`ProdGuard` 要求 `prod` 必须 `seed=false`，故这里显式用 dev + 全部随机密码 + 随机 JWT 密钥。
- 所有镜像已提前 `docker pull` 到本机，运行时不再依赖 Docker Hub。

## 2. 服务器目录布局

```text
/opt/localmind/
├─ current -> releases/c715efbd06877e4…          # 当前版本软链（commit SHA），发布/回滚只切它
├─ releases/
│  ├─ c715efbd06877e4ceef3b9a822b560ec35a3f653/  # 当前：移除管理员默认凭据的安全修复
│  ├─ 9e2f45fae2f71697ce76a36492c1b5596e09ef0e/
│  ├─ v1.2.0-20261222-1531/                     # 旧手工发布版本，保留用于回滚
│     ├─ app.jar                                # localmind-bootstrap-1.3.1.jar（fat jar）
│     └─ www/                                   # 前端 dist（index.html + assets/）
├─ incoming/                                    # 上传的 release tgz 暂存
├─ shared/
│  ├─ localmind.conf                            # 运行时配置，chmod 600，含密钥（不入库）
│  ├─ docker-compose.prod.yml
│  ├─ deploy.sh / rollback.sh
│  ├─ healthcheck.sh / backup-mysql.sh
│  └─ localmind.http.conf                       # nginx 站点配置母本
└─ backups/
   ├─ mysql/localmind-YYYYMMDD-HHMMSS.sql.gz    # 每日备份，保留 7 天
   └─ logs/{backup.log,healthcheck.log}
```

- Nginx 站点文件：`/etc/nginx/conf.d/localmind.conf`（由 `shared/localmind.http.conf` 复制）。
- 系统已禁用 `/etc/nginx/sites-enabled/default`，避免默认站点占用 80。
- MySQL / Redis / Kafka 数据在 Docker 命名卷：`localmind_mysql-data`、`localmind_redis-data`、`localmind_kafka-data`、`localmind_kb-data`。

## 3. 运行时配置（服务器 `/opt/localmind/shared/localmind.conf`）

`chmod 600`，属主 `ubuntu`。键名如下，值由部署者在服务器上设置（敏感值不入库，也不写入本文档）：

| 键 | 说明 |
|---|---|
| `MYSQL_ROOT_PASSWORD` | MySQL root 密码（24 位随机） |
| `MYSQL_PASSWORD` | 应用账号 `localmind` 的密码（24 位随机） |
| `JWT_SECRET` | 64 位随机字符串（≥32 字节） |
| `SEED_ADMIN_PHONE` / `SEED_ADMIN_PASSWORD` | **必填**：部署者自选的管理员初始手机号（11 位）与密码（≥8 位），没有默认值；种子只在首次建号时生效 |
| `SEED_MERCHANT_PASSWORD` / `SEED_USER_PASSWORD` | 商家 / 普通用户种子账号的初始密码（可选，有本地演示默认值） |
| `DEEPSEEK_API_KEY` | **由部署者填入自己的 Key**，只写服务器运行时配置或环境变量，不提交到仓库/前端 |
| `DEEPSEEK_BASE_URL` / `DEEPSEEK_MODEL` | `https://api.deepseek.com` / `deepseek-chat` |
| `SILICONFLOW_API_KEY` | `localmind-demo-placeholder`（v1.2 默认 hash 嵌入，不使用） |
| `LOCALMIND_AI_EMBEDDING_PROVIDER` | `hash`（v1.3.0 线上；确定性 1024 维 hash 向量，无外网依赖）。配置真实 `SILICONFLOW_API_KEY` 后改为 `spring-ai` 并重建知识库索引 |

模板见仓库 [deploy/runtime.conf.example](../deploy/runtime.conf.example)。注意：文件名刻意不叫 `.env`。

> 管理员账号没有公开的默认手机号或默认密码。全新部署请自行设置 `SEED_ADMIN_PHONE` / `SEED_ADMIN_PASSWORD`；
> 已有种子数据的环境升级后，把**已存在的管理员手机号**写入 `SEED_ADMIN_PHONE` 即可通过启动校验（不会重复建号）。
> 不要把真实管理员手机号、密码、API Key 写进文档、提交记录或聊天记录。

Compose 使用：

```bash
[服务器] docker compose -p localmind --env-file /opt/localmind/shared/localmind.conf \
           -f /opt/localmind/shared/docker-compose.prod.yml ps
```

## 4. 从零部署 / 手动发布

### 4.1 首次准备服务器（已完成，留档）

```bash
[服务器] sudo apt-get update
[服务器] sudo apt-get install -y docker.io docker-compose-v2 nginx
[服务器] sudo usermod -aG docker ubuntu        # 重新登录后生效
[服务器] sudo systemctl enable --now docker nginx
```

Docker 镜像加速（腾讯云内网镜像源，其余两个为备用；写成合法 JSON 后重启 Docker）：

```json
{
  "registry-mirrors": ["https://mirror.ccs.tencentyun.com", "https://docker.m.daocloud.io", "https://docker.xuanyuan.me"],
  "log-driver": "json-file",
  "log-opts": { "max-size": "10m", "max-file": "3" }
}
```

```bash
[服务器] sudo systemctl restart docker
[服务器] docker pull mysql:8.0 && docker pull redis:7-alpine && docker pull eclipse-temurin:21-jre-jammy && docker pull apache/kafka:3.8.0
```

创建目录与上传运行文件：

```bash
[服务器] mkdir -p /opt/localmind/{releases,incoming,shared,backups/mysql,backups/logs}
[本机]   scp deploy/docker-compose.prod.yml deploy/runtime.conf.example deploy/nginx/localmind.http.conf deploy/scripts/*.sh ubuntu@175.178.217.36:/opt/localmind/shared/
[服务器] chmod +x /opt/localmind/shared/*.sh
[服务器] cp /opt/localmind/shared/localmind.conf（自行创建，模板见 runtime.conf.example）
[服务器] sudo cp /opt/localmind/shared/localmind.http.conf /etc/nginx/conf.d/localmind.conf && sudo nginx -t && sudo systemctl reload nginx
```

### 4.2 构建并发布一个 release

> 首次部署（或已有环境升级到要求管理员显式配置的版本）前，先在服务器 `/opt/localmind/shared/localmind.conf` 写入 `SEED_ADMIN_PHONE` 与 `SEED_ADMIN_PASSWORD`（或确认已有管理员手机号），再启动 app。
> 现在 push 到 `main` 会由第 8 节的 GitHub Actions 自动完成下面 1)–4) 的构建、上传与发布；本节保留为离线/手动发布方式。

```powershell
# [本机] 1) 后端（先停掉本机正在运行的 app，否则 Windows 会锁住 jar）
mvn -B -ntp -DskipTests clean package

# [本机] 2) 前端：构建时注入线上演示账号提示（不要提交密码到仓库）
$env:VITE_DEMO_PHONE='13700000001'; $env:VITE_DEMO_PASSWORD='<线上演示密码>'
cd localmind-web; npm.cmd run build; cd ..

# [本机] 3) 组装 release 并上传
$id = 'v1.3.1-' + (Get-Date -Format 'yyyyMMdd-HHmm')
$dir = ".devstack\release\$id"; New-Item -ItemType Directory -Force "$dir\www" | Out-Null
Copy-Item localmind-bootstrap\target\localmind-bootstrap-1.3.1.jar "$dir\app.jar"
Copy-Item localmind-web\dist\* "$dir\www" -Recurse -Force
tar -czf ".devstack\release\$id.tgz" -C $dir app.jar www
scp -i .ssh\localmind_deploy .devstack\release\$id.tgz ubuntu@175.178.217.36:/opt/localmind/incoming/release-$id.tgz
```

```bash
# [服务器] 4) 解包、切版本、重建 app 容器并等待健康检查（最长 120s，失败自动回滚上一个 release）
mkdir -p /opt/localmind/releases/$id
tar -xzf /opt/localmind/incoming/release-$id.tgz -C /opt/localmind/releases/$id
rm -f /opt/localmind/incoming/release-$id.tgz
bash /opt/localmind/shared/deploy.sh $id
```

`deploy.sh` 只重建 `app` 容器，依赖容器不动；自动清理除当前版本外较旧的 release（保留最近 3 个）。

### 4.3 验证

```bash
[服务器] curl -s http://127.0.0.1:18081/actuator/health          # {"status":"UP"}
[服务器] curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:18080/   # 200（首页）
[服务器] curl -s http://127.0.0.1:18080/api/v1/shops?page=1&size=1          # code=0
[本机]   curl -s -o /dev/null -w '%{http_code}\n' http://175.178.217.36/   # 200（公网 80）
```

完整健康巡检脚本：`bash /opt/localmind/shared/healthcheck.sh`。

## 5. 运维

| 项 | 说明 |
|---|---|
| 每日备份 | `cron`：`0 3 * * * /opt/localmind/shared/backup-mysql.sh >> /opt/localmind/backups/logs/backup.log 2>&1`；`mysqldump --single-transaction` 管道 gzip，保留 7 天 |
| 健康巡检 | `cron`：`*/5 * * * * /opt/localmind/shared/healthcheck.sh >> /opt/localmind/backups/logs/healthcheck.log 2>&1`，记录健康状态、容器、内存/磁盘、容器资源 |
| 回滚 | `bash /opt/localmind/shared/rollback.sh`（切到另一个 release 并重建 app，等待健康检查通过） |
| 查看日志 | `docker logs --tail 200 localmind-app`（`deploy.sh` 健康检查失败时也会打印最后 80 行） |
| 重启栈 | `docker compose -p localmind --env-file /opt/localmind/shared/localmind.conf -f /opt/localmind/shared/docker-compose.prod.yml up -d` |
| 容器开机自启 | 全部 `restart: unless-stopped`，Docker 服务 enabled |
| 手动备份 | 直接运行 `/opt/localmind/shared/backup-mysql.sh`，本次验证产出 `localmind-20261222-160650.sql.gz`（8 KB） |

> 备份恢复未做演练；生产使用前请先在测试环境验证 `gunzip < backup.sql.gz | docker exec -i localmind-mysql mysql -uroot -p...` 流程。

## 6. 演示账号与凭据

| 角色 | 手机号 | 密码 |
|---|---|---|
| 普通用户（登录页展示） | `13700000001`（种子账号，可用 `DEMO_PHONE` 覆盖展示值） | 部署者设置的随机密码；页面自动填充，不入库 |
| 商家 | `13900000001`（种子账号） | 部署者设置的 `SEED_MERCHANT_PASSWORD`，不入库 |
| 管理员 | **由部署者通过 `SEED_ADMIN_PHONE` 自行设置，无默认值** | **由部署者通过 `SEED_ADMIN_PASSWORD` 自行设置，无默认值** |

- 所有密钥与密码只保存在服务器 `/opt/localmind/shared/localmind.conf`（chmod 600）和 GitHub Actions Secrets（仅部署所需的 SSH 私钥与演示账号），不提交到仓库。
- 线上种子密码与本地开发默认密码**不同**；README「使用案例」中的 `User@12345` / `Merchant@123` 仅适用于本地 dev，管理员账号在本地与线上都没有默认值。
- 登录页的演示账号提示来自构建期变量 `VITE_DEMO_PHONE` / `VITE_DEMO_PASSWORD`；不设置时生产构建不显示提示（本地 dev 模式回退到本地默认账号）。构建产物中登录页为独立 chunk `assets/LoginView-*.js`（当前 `LoginView-D94wCC_s.js`）。

## 7. 公网访问与云防火墙

截至 2026-12-22 16:15（Asia/Shanghai）：

- 云防火墙只放行 80/22 等默认端口，`175.178.217.36:18080` 从公网超时（未放行）。
- 按用户提示改用 **80 端口**：Nginx 增加 `listen 80 default_server; listen [::]:80 default_server;`（保留 18080 监听），`nginx -t` 通过并 reload；系统默认站点已禁用，无冲突。
- 开发机公网验证：`GET http://175.178.217.36/` → 200（551 B）；`/seckill` → 200（SPA 回退）；`/assets/index-DUty16Ys.js` → 200（1,155,328 B）；店铺接口 → 200；登录 → `code=0`；`/actuator/health` 与 `/swagger-ui/index.html` 经公网 → 404（被 Nginx 隐藏）。
- 公网 SSE：`POST /api/v1/ai/chat`（演示账号）→ 132 个事件（131 个 `delta` + `done`），真实 DeepSeek 生成商品推荐并调用优惠券工具。
- 登录页演示账号提示：公网 `assets/LoginView-D94wCC_s.js` 含演示手机号与密码，主包引用该 chunk。
- 无需再修改云防火墙；如希望 18080 也可用，可自行在控制台加 TCP 18080 放行规则。

当前为纯 HTTP（80）演示，不提供 HTTPS，不要在演示环境提交真实个人信息。

## 8. CI/CD（GitHub Actions，已启用）

[.github/workflows/deploy.yml](../.github/workflows/deploy.yml)：push 到 `main` 或手动触发（Actions → Deploy → Run workflow）时，
`build-backend` 构建 fat jar、`build-frontend` 构建 dist → `deploy` job 打包并通过 SSH `scp` 上传到服务器 → 解包并调用 `deploy.sh <commit-sha>` → 轮询公网 `http://$DEPLOY_HOST/` 首页 200。

首次自动部署记录（2026-12-22）：

- PR #1（`deploy` → `main`）合并为 `9e2f45fae2f71697ce76a36492c1b5596e09ef0e`
- Deploy run `51010514442` ✅：build-backend 08:26:36→08:27:32Z，build-frontend →08:27:11Z；deploy job 08:27:40→09:00:42Z
- 耗时瓶颈：Upload release archive 08:27:49→09:00:11Z，上传约 156 MB 的 release 耗时 **32 分 22 秒**（GitHub runner → 腾讯云约 60–90 KB/s）；服务器内解包、切换软链与健康检查只用了 28 秒
- CI run `51010514320` ✅；服务器 `/opt/localmind/current` → `releases/9e2f45fae2f71697ce76a36492c1b5596e09ef0e`，4 个容器 healthy
- 后续可优化上传体积/缓存依赖以缩短部署时间（未做）

安全修复发布记录（2026-12-22，`c715efb`）：

- 提交 `c715efbd06877e4ceef3b9a822b560ec35a3f653`：移除管理员默认手机号/密码，启用种子数据时必须由部署者提供 `SEED_ADMIN_PHONE` / `SEED_ADMIN_PASSWORD`；新增 `docs/AI_DEPLOY_PROMPT.md` 与 `DataInitializerTest`。
- CI run `51072895937` ✅：backend（`mvn verify`）、frontend（`npm test + build`）、compose（构建 + smoke，使用 CI 随机生成的管理员密码）全部通过。
- Deploy run `51072895838`：`Build backend jar` / `Build frontend dist` 成功；`Upload release archive` 从 13:45:45Z 起约 40 分钟只上传了约 30 MB（约 12 KB/s，前一次为 60–90 KB/s），预计仍需数小时，因此**取消了该 run**（结论 `cancelled`），未产生发布。
- 本次改用本机上传同一提交的归档（135.9 MB `scp` 27.5 秒）并调用服务器上同一个 `deploy.sh` 发布 `c715efb…`：`current` 切换成功，4 个容器 healthy，`/actuator/health` UP。
- 发布前同步了服务器运行时配置（均留下 `*.pre-seed-phone.bak` 备份）：`/opt/localmind/shared/localmind.conf` 增加 `SEED_ADMIN_PHONE`（沿用线上已有管理员手机号，`chmod 600`），`/opt/localmind/shared/docker-compose.prod.yml` 增加 `SEED_ADMIN_PHONE` 映射（Deploy 工作流只上传 `app.jar + www`，不会自动同步 compose，需手动保持一致）。
- 线上验证：使用服务器配置中的现有管理员凭据登录成功（`code=0`、`role=ADMIN`）；旧的默认管理员密码登录返回 HTTP 401；公网首页 200。凭据未写入仓库或文档。
- 待优化：GitHub runner → 腾讯云的上传速度不稳定且当前方案无断点续传；慢时可取消 run 后从本机 `scp` 归档并调用同一 `deploy.sh`，长期可改对象存储/预签名 URL 或服务器拉取制品。

GitHub 仓库 `Settings → Secrets and variables → Actions` 已配置：

| Secret | 说明 |
|---|---|
| `DEPLOY_SSH_KEY` | 部署专用私钥（专用 ed25519 密钥，只存在 GitHub Secrets 与部署者本机，不复用个人 SSH 密钥） |
| `DEPLOY_HOST` | `175.178.217.36` |
| `DEPLOY_USER` | `ubuntu` |
| `DEPLOY_PORT` | 可选，默认 22 |
| `DEMO_PHONE` / `DEMO_PASSWORD` | 前端构建期注入的普通用户演示账号（非管理员） |

已创建 Environment `production`，部署分支限制为仅 `main`。要手动触发：GitHub 仓库 Actions → Deploy → Run workflow（选 `main`）。
回滚见第 5 节；Secrets 轮换：重新生成部署密钥并把新公钥追加到服务器 `~/.ssh/authorized_keys`，更新 `DEPLOY_SSH_KEY` 后移除旧公钥；轮换 `DEMO_PASSWORD` 后重跑 workflow 重新构建前端。

> 推送普通代码改动会重新构建并部署（上传约需半小时）；仅改文档可用带 `[skip ci]` 的 commit message 跳过本次自动部署。

## 9. 本次部署踩过的坑（留档）

1. **app 容器起来又退出、无日志**：`eclipse-temurin:21-jre-jammy` 基础镜像默认命令不是 java；compose 中 app 必须显式 `working_dir: /app` + `command: ["java","-jar","/app/app.jar"]`。
2. **Kafka 反复重启，日志 OOM**：`Kafka heap space at SkimpyOffsetMap`。2 GB 机器上设 `KAFKA_HEAP_OPTS=-Xms128m -Xmx256m`、`KAFKA_LOG_CLEANER_ENABLE=false` 即可稳定。
3. **Nginx 首页 403/500**：`deploy.sh` 早期对已存在的 `/opt/localmind/www` 目录执行 `ln -sfn ... www`，生成了 `www/www` 嵌套软链；改为 `root /opt/localmind/current/www`，且 `try_files` 去掉 `$uri/`（`try_files $uri /index.html;`）后首页与 SPA 路由均 200。
4. **Windows PowerShell 引号**：`[string]` 数组拼接、反引号换行经工具层不可靠；写服务器配置优先用 base64 或 scp。
5. **pwsh 需 danger-full-access**：工作区 ACL 授权失败时，主 Agent 的 shell 命令以完整权限运行；子 Agent 无该权限，因此统一由主 Agent 做构建/验证。
6. **jar 被锁**：Windows 上运行中的 fat jar 会让 `mvn package` 的 repackage 失败；先停本机 app。

## 10. 验收记录（服务器本机 127.0.0.1:18080 + 开发机公网 80）

| 检查 | 结果 |
|---|---|
| `GET /`、`GET /seckill` | 200（551 B index + SPA 回退） |
| 静态资源 `/assets/index-DUty16Ys.js` | 200 |
| 演示账号登录 | `code=0`，role=USER |
| `GET /api/v1/shops?page=1&size=1` | `code=0`，total=1（阿香米线） |
| `GET /api/v1/seckill/activities` | `code=0`，total=0（线上未造活动） |
| `GET /api/v1/auth/me` | `code=0` |
| `POST /api/v1/ai/chat`（SSE，经 Nginx） | 121 个 `delta` 事件 + `done`；真实 DeepSeek；调用推荐商品/优惠券工具；总响应 ~10 KB |
| Actuator health（127.0.0.1:18081） | `{"status":"UP"}` |
| 4 个容器 | 全部 healthy（app 启动 ~18 min 后实测） |
| 备份脚本 | 成功，`localmind-20261222-160650.sql.gz` 8 KB |
| **公网 80**：`GET /` | **200**（text/html，551 B） |
| **公网 80**：`GET /seckill` | **200**（SPA 回退） |
| **公网 80**：主包与登录页 chunk | 200（1,155,328 B / 含演示账号提示） |
| **公网 80**：`GET /api/v1/shops?page=1&size=1` | 200，`code=0` |
| **公网 80**：演示账号登录 | `code=0`，role=USER |
| **公网 80**：`POST /api/v1/ai/chat` SSE | 132 事件 = 131 delta + done；真实 DeepSeek 文本 + 工具调用 |
| **公网 80**：`/actuator/health`、`/swagger-ui/index.html` | 404（不对外暴露） |
| **GitHub Actions**：Deploy run `51010514442` | ✅ 成功，线上 release `9e2f45f…`，4 容器 healthy |
| **GitHub Actions**：CI run `51010514320` | ✅ 成功 |
| **GitHub Actions**：CI run `51072895937`（`c715efb`） | ✅ 三个 job 全部成功（含 Compose 随机管理员凭据 smoke） |
| **GitHub Actions**：Deploy run `51072895838`（`c715efb`） | ⚠️ 构建成功，上传过慢被取消；改用本机 `scp` + 同一 `deploy.sh` 成功发布 `c715efb…`，4 容器 healthy |
| **公网 80**：管理员登录（`c715efb`） | `code=0`、`role=ADMIN`（使用部署时配置的现有管理员凭据）；旧默认管理员凭据 401 |

命令行完整输出见 `.devstack` 下的临时脚本（不入库）。

## 11. 待办与已知限制

- [x] 公网入口改用云防火墙默认放行的 80 端口，完成首页、登录页与 SSE 公网验证。
- [ ] （可选）如需 `http://175.178.217.36:18080` 也对外可用，在腾讯云控制台额外放行 TCP 18080。
- [x] 配置 GitHub Deploy Secrets 并合并 `deploy` 分支为 `main`；首次自动部署（run `51010514442`）成功。
- [x] 安全修复 `c715efb` 上线：管理员无默认凭据，现有管理员仍可登录，旧默认密码 401。
- [ ] 优化自动部署的 Upload release archive 耗时（首次约 32 分钟；2026-12-22 晚再次运行速度降到约 12 KB/s，已取消并改本机上传）；长期方案：对象存储/预签名 URL/断点续传。
- [ ] 未做 HTTPS / 域名 / 备案；未开放 Elasticsearch（向量走内存，重启后需重建知识库索引）。
- [ ] 备份只做了「产出成功」验证，未做恢复演练。
- [x] v1.3.0 起线上预置 24 篇内置知识库文档（`DemoKbSeeder` 启动自动导入）与 4 家公开信息商家 / 14 个新商品；秒杀活动仍未预置（可按 `docs/USAGE.md` 的商家流程创建）。

## 12. v1.3.0 数据丰富与知识库上线记录（2026-12-23）

### 12.1 本次变更

- 数据模型：Flyway `V3__shop_public_profile.sql` 为 `shop` 增加 `business_hours`、`avg_price`、`signature_dishes`、`source_url`、`source_collected_at`（可空）；`ShopResponse` 与前端店铺详情页展示，并带「公开信息整理，仅供演示参考，以门店实际为准」。
- 数据内容：新增 4 家厦门集美软件园三期一带的公开信息商家（无法出品咖啡、尊宝比萨、西北牛骨汤拉面、老街称盘麻辣烫）、14 个新商品；与初始示例店合计 5 家店、17 个商品。来源、采集日期（2026-12-23）与参考价口径见 `docs/DATA_SOURCES.md`。
- 知识库：24 篇内置 Markdown（5 店 × 4 篇 + 4 篇 `shop_id=0` 平台通用文档）位于 `localmind-bootstrap/src/main/resources/demo/kb/`。
  `DataEnrichmentInitializer` 在 `localmind.seed.enabled=true` 时幂等补齐商家/账号/商品；`DemoKbSeeder` 在应用就绪后按 `(shopId, title)` 逐篇幂等上传（复用已有文档则重新 `process`），同步重建内存索引；任何单篇失败只记日志不阻断启动。
- 检索：memory 模式 BM25 与向量检索把 `shop_id=0` 的平台通用分块并入当前店铺查询结果，按 `chunkId` 去重后取 top limit；跨店隔离与 `shopId=null` 不变。ES 路径本次未改（线上未部署 ES）。
- 安全/配置：线上脚本与仓库 `deploy/docker-compose.prod.yml`、`deploy/runtime.conf.example` 模板补充 `LOCALMIND_AI_EMBEDDING_PROVIDER=hash`；未引入任何真实密钥到仓库。

### 12.2 线上配置变更（发布前完成）

- `/opt/localmind/shared/localmind.conf`：在备份 `localmind.conf.pre-embedding.bak` 后追加 `LOCALMIND_AI_EMBEDDING_PROVIDER=hash`（`chmod 600`，不输出值）。
- `/opt/localmind/shared/docker-compose.prod.yml`：在备份 `docker-compose.prod.yml.pre-embedding.bak` 后，为 app 服务的 `environment` 增加 `LOCALMIND_AI_EMBEDDING_PROVIDER: ${LOCALMIND_AI_EMBEDDING_PROVIDER:-hash}` 映射（Deploy 工作流只上传 `app.jar + www`，compose 需手动保持一致；已同步到仓库模板）。
- GitHub Actions 部署完成后，容器会以 `LOCALMIND_AI_EMBEDDING_PROVIDER=hash` 启动并在初始健康检查通过后自动导入 24 篇文档、重建内存索引。

### 12.3 线上验证结果（2026-12-23 已实测）

| 检查 | 结果 |
|---|---|
| GitHub Actions Deploy run `51219228590`（push `5d6075a`，<https://github.com/yannanfen/LocalMind/actions/runs/51219228590>） | ✅ success。Build frontend 01:32:34Z、Build backend 01:33:03Z 完成；Deploy job 01:33:11Z→01:42:33Z，其中 Upload release archive 01:33:21Z→01:42:05Z（≈8 分 44 秒），Deploy on server 01:42:05Z→01:42:32Z（≈27 秒），Verify public endpoint 成功 |
| 服务器 release 与容器 | `/opt/localmind/current` → `/opt/localmind/releases/5d6075a94631a09e706e486fb7ba26a234aa266a`；localmind-app / mysql / redis / kafka 四个容器全部 Up（healthy） |
| Flyway 与数据量 | `flyway_schema_history` 最大版本 3；`shop=5`、`product=17`；`kb_document` 全部 `READY` 共 24 篇（`shop_id=0` 4 篇、`shop_id=1..5` 各 4 篇），`kb_chunk=53` |
| 启动日志 | `DataEnrichmentInitializer - 演示数据丰富完成：涉及店铺=5，新增商品=14，知识库 READY=24/24`；`DemoKbSeeder` 逐篇导入（文档 id 至 24）；app 容器 healthy |
| 公网 `GET /api/system/info` | `code=0`，`version=1.3.0`，`name=localmind`，`modules=common,trade,ai,admin` |
| 公网 `GET /api/v1/shops?page=1&size=20` | `code=0`，`total=5`；逐店 `GET /api/v1/shops/{id}/products` 商品数合计 17；新店返回 `businessHours`、`avgPrice`、`sourceCollectedAt=2026-12-23`，初始示例店（id=1）这些新字段为空 |
| 公网演示账号登录 / `GET /api/v1/auth/me` | `code=0`，`role=USER`（使用登录页公开展示的演示账号） |
| 公网 `POST /api/v1/ai/chat`（SSE，`shopId=2`，问无法出品咖啡的饮品/价格/营业时间） | HTTP 200，≈1.9 s；156 个 `delta` + `done`；正文 245 字，出现 `[1]` 等引用标记；`done.citations=3`（chunk 17/11/15 → doc 8/5/7，source=RRF），内容覆盖 4 款饮品参考价与 07:30–20:00，并提示以门店实际为准 |
| 公网 `POST /api/v1/ai/chat`（SSE，`shopId=2`，问「LocalMind 的秒杀活动规则是什么？」） | HTTP 200，≈1.3 s；350 个 `delta` + `done`；正文 558 字带引用；`done.citations=3` 为 chunk 49/50（doc 23《LocalMind 秒杀活动规则》，`shop_id=0` 平台文档）+ chunk 43（doc 21），证明平台通用文档已并入店铺检索且引用可见 |
| Actuator / Swagger 公网 | Nginx 只反向代理应用 API（`/actuator` 不在公网 nginx 路由内，实测 404）；容器 healthcheck（127.0.0.1:18081 `/actuator/health`）为 healthy |
| 本地门禁 | `mvn -B -ntp verify` BUILD SUCCESS（575 测试：common 7 / trade 248 / ai 281 / bootstrap 39）；`npm test` 38 通过；`npm run build` 成功 |

> 说明：线上嵌入为确定性 `hash` 向量（`LOCALMIND_AI_EMBEDDING_PROVIDER=hash`），检索质量由 BM25 + hash 向量 RRF 融合保证；真实对话模型为 DeepSeek `deepseek-chat`。回答中的引用编号由模型生成，可能多于或少于 `done.citations` 实际条目，引用卡片以 `done.citations` 为准。

### 12.4 v1.3.1 补丁发布记录（2026-12-23）

- 变更：`DataInitializer` 增加 `@Order(0)`（先于 `@Order(100)` 的 `DataEnrichmentInitializer`）；`deploy/docker-compose.yml` 的 app 环境增加 `LOCALMIND_AI_EMBEDDING_PROVIDER: ${LOCALMIND_AI_EMBEDDING_PROVIDER:-hash}`；CI 失败时只转储 app 最近 500 行日志；新增 `SeedInitializerOrderTest`。
- 修复的问题：CI run `51219228544`（v1.3.0）的 compose smoke 在 `admin-login` 步骤 HTTP 401。根因是 dev compose 未把 `.env` 中的 hash 开关传入容器，容器默认用占位 `SILICONFLOW_API_KEY` 调 SiliconFlow 逐篇重试 401，24 篇文档导入阻塞在管理员种子写入之前超过 30 秒。本地用默认 `spring-ai` 模式复现；修复后全新库验证：DataInitializer 先写入管理员，DataEnrichment 后补齐 5 店 / 17 商品 / 24 篇 READY（含示例店 4 篇）。
- 发布：commit `224aefd`、tag `v1.3.1`；CI run `51226191974` 成功、Deploy run `51226192111` 成功。Actions 记录（UTC）：Deploy job 02:16:33 → 02:52:54；其中 Upload release archive 02:16:47 → 02:52:11（35 分 24 秒，仍为主要耗时），Deploy on server 02:52:11 → 02:52:51（40 秒），Verify public endpoint 成功。公网 `GET /api/system/info` 返回 `version=1.3.1`，`mvn -B -ntp verify` 576 个测试通过（common 7 / trade 248 / ai 281 / bootstrap 40）。
