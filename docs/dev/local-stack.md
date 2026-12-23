# 本地依赖（Windows 便携栈）

> 适用：开发机没有 Docker / WSL2 / Hyper-V，也不希望装 Windows 服务。
> 所有依赖都落在仓库内 `.devstack/`（已在 `.gitignore` 中忽略），可随时删掉重来。

## 端口与账号

| 依赖 | 端口 | 数据目录 | 账号 |
|---|---|---|---|
| MySQL | 3307 | `.devstack/mysql/data` | `localmind` / `localmind`（库 `localmind`） |
| Redis | 6379 | `.devstack/redis/data` | 无密码（D5 接入） |
| Kafka | 9092 | `.devstack/kafka/data` | KRaft，无 ZooKeeper（D7 接入） |
| Elasticsearch | 9200 | `.devstack/es/data` | 关闭 security（D11 接入） |

MySQL 的 3307 与机器上已有的 3306 **完全隔离**：独立数据目录、独立端口，不注册服务，不读 `my.ini`。

## 启动 / 停止

```powershell
# 启动 MySQL 3307（幂等；首次自动初始化数据目录并建库建号）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev-up.ps1

# 停止
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev-down.ps1
```

启动后运行应用：

```powershell
mvn -DskipTests package
# 管理员初始账号没有默认值，首次启动前由你设置
$env:SEED_ADMIN_PHONE = '<你的管理员手机号>'
$env:SEED_ADMIN_PASSWORD = '<你的管理员密码>'
java -jar localmind-bootstrap/target/localmind-bootstrap-1.3.0.jar
```

应用默认连 `127.0.0.1:3307`，可用环境变量覆盖：`MYSQL_PORT`、`MYSQL_USER`、`MYSQL_PASSWORD`。

## 表结构

启动时由 Flyway 执行 `localmind-bootstrap/src/main/resources/db/migration/V1__baseline.sql`（`CREATE TABLE IF NOT EXISTS`，空库与老库都可重复执行；老库先写 `baseline 0` 再跑 V1，已有数据不丢）。
首次启动 `DataInitializer` 写入种子数据（检测到管理员手机号即跳过；`SEED_ADMIN_PHONE` / `SEED_ADMIN_PASSWORD` 必填且无默认值；已有旧库请沿用首次种子时的管理员手机号）：

| 角色 | 手机号 | 密码 |
|---|---|---|
| 管理员 | 由你设置：`SEED_ADMIN_PHONE` | 由你设置：`SEED_ADMIN_PASSWORD`（无默认值） |
| 商家 | 13900000001 | Merchant@123 |
| 普通用户 | 13700000001 | User@12345 |

种子店铺「阿香米线（厦门软件园店）」与 3 个商品。

## 重置

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev-down.ps1
Remove-Item -Recurse -Force .devstack\mysql
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev-up.ps1
```

## Redis / Kafka / Elasticsearch（后续阶段）

安装包下载脚本已就绪：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/fetch-devstack.ps1
```

- Redis、Kafka 在 D5/D7 接入时补启动脚本；
- Elasticsearch + IK 在 D11 接入知识库时补；
- 下载慢时可先用华为云镜像（Kafka 已切换），ES 建议后台下载。

## 为什么不用 Docker

本机 `HypervisorPresent=False`、无 Hyper-V 与 WSL2，Docker Desktop 无法启动；
且没有管理员权限。`deploy/docker-compose.yml` 仍保留，用于 Linux/macOS 开发与 CI。
