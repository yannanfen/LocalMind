# LocalMind 后端镜像：多阶段构建（Maven 编译 -> JRE 运行）
#
# 构建：docker build -t localmind:test .
# 运行：docker run --rm -p 18080:18080 \
#         -e JWT_SECRET=... -e MYSQL_HOST=... -e REDIS_HOST=... localmind:test
#
# 说明：运行阶段默认使用 prod profile；docker-compose 演示环境会覆盖为 dev，
# 因为 prod 档的 ProdGuard 强制要求 seed=false，而演示需要种子账号。

# ---------------------------------------------------------------- 构建阶段
FROM maven:3.9-eclipse-temurin-21 AS build

WORKDIR /workspace

# 先只复制 POM，利用 Docker 层缓存把“下载依赖”和“编译源码”分开。
# 注意：模块名变化时要同步这里的 COPY 列表。
COPY pom.xml ./
COPY localmind-common/pom.xml localmind-common/pom.xml
COPY localmind-trade/pom.xml localmind-trade/pom.xml
COPY localmind-ai/pom.xml localmind-ai/pom.xml
COPY localmind-admin/pom.xml localmind-admin/pom.xml
COPY localmind-bootstrap/pom.xml localmind-bootstrap/pom.xml

# 依赖预热。多模块 reactor 里兄弟模块尚未 install 时 go-offline 可能部分失败，
# 这里显式忽略失败并继续：真正构建时会补齐缺失依赖（首次联网会慢一些）。
RUN mvn -B -ntp -q -DskipTests dependency:go-offline \
    || echo "[build] dependency:go-offline 未完全成功，继续构建并在线补齐依赖"

# 再复制各模块源码（不复制前端，避免把 node_modules 带进构建上下文）。
COPY localmind-common/src localmind-common/src
COPY localmind-trade/src localmind-trade/src
COPY localmind-ai/src localmind-ai/src
COPY localmind-admin/src localmind-admin/src
COPY localmind-bootstrap/src localmind-bootstrap/src

RUN mvn -B -ntp -DskipTests package

# ---------------------------------------------------------------- 运行阶段
FROM eclipse-temurin:21-jre-jammy

# 非 root 运行：应用只需要读 /app/app.jar 和写临时目录。
RUN groupadd --system localmind \
    && useradd --system --gid localmind --home-dir /app --shell /usr/sbin/nologin localmind \
    && mkdir -p /app \
    && chown localmind:localmind /app

WORKDIR /app

# Spring Boot 插件产出可执行 jar；*.jar 不会匹配到 .jar.original。
COPY --from=build --chown=localmind:localmind \
    /workspace/localmind-bootstrap/target/localmind-bootstrap-*.jar /app/app.jar

ENV SPRING_PROFILES_ACTIVE=prod \
    SERVER_PORT=18080

EXPOSE 18080

# 不额外安装 curl：直接用 bash 的 /dev/tcp 探测 18080 是否可连接。
# 只证明端口已监听，HTTP 语义由 compose 的 /actuator/health 冒烟覆盖。
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=20 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/18080"]

USER localmind

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
