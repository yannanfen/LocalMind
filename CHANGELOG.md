# Changelog

所有重要变更记录在此文件，格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。

## [Unreleased]

### Added

- D2 起：账号权限、商家商品、券/订单/支付。

## [0.1.0] - 2026-12-05

### Added

- Maven 多模块骨架：common / trade / ai / admin / bootstrap。
- 统一返回体 `ApiResponse`、错误码 `ErrorCode`、业务异常 `BizException`、全局异常处理。
- Actuator 健康检查与 Prometheus 端点，`/api/system/info` 冒烟接口。
- `deploy/docker-compose.yml`：MySQL 8 / Redis 7 / Kafka 3.8 / Elasticsearch 8.15。
- GitHub Actions CI（JDK 21 + Maven verify）。
- ADR-001 模块化单体、ADR-002 技术栈。
- MIT License、`.env.example`、`.gitignore`、`.editorconfig`。
