# Changelog

所有重要变更记录在此文件，格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。

## [Unreleased]

### Added

- 时间线（2026.12 – 2027.01）：账号、商家、店铺、商品域与 JWT + RBAC 鉴权。
- `localmind-common`：`ApiResponse` 带 traceId、`PageResult`、`TraceFilter`/`TraceContext`、
  `BaseEntity` + 审计字段自动填充、JWT 签发校验与认证过滤器、统一 401/403 JSON。
- `localmind-trade`：注册/登录/刷新、商家入驻与审核、店铺与商品 CRUD（乐观锁）、
  状态常量与归属校验。
- `localmind-admin`：商家审核接口（`/api/v1/admin/merchants`）。
- `db/schema.sql` 与幂等种子数据（admin/商家/用户/店铺/商品）。
- 本地便携栈：`scripts/dev-up.ps1`、`scripts/dev-down.ps1`、`docs/dev/local-stack.md`，
  复用本机 MySQL 8.0 二进制在 3307 起独立实例。
- Swagger UI（springdoc 2.8.13）与 CORS 配置。

### Changed

- 快速开始拆分为 Docker Compose 与 Windows 便携栈两种方式。

## [0.1.0] - 2026-12-05

### Added

- Maven 多模块骨架：common / trade / ai / admin / bootstrap。
- 统一返回体 `ApiResponse`、错误码 `ErrorCode`、业务异常 `BizException`、全局异常处理。
- Actuator 健康检查与 Prometheus 端点，`/api/system/info` 冒烟接口。
- `deploy/docker-compose.yml`：MySQL 8 / Redis 7 / Kafka 3.8 / Elasticsearch 8.15。
- GitHub Actions CI（JDK 21 + Maven verify）。
- ADR-001 模块化单体、ADR-002 技术栈。
- MIT License、`.env.example`、`.gitignore`、`.editorconfig`。
