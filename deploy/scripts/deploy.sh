#!/usr/bin/env bash
# LocalMind 服务器端发布脚本（在服务器上执行；CI/CD 与手动部署共用）
# 用法: bash /opt/localmind/shared/deploy.sh <release-id>
# 约定: /opt/localmind/releases/<release-id>/{app.jar,www/index.html}
set -euo pipefail

BASE=/opt/localmind
RELEASES="$BASE/releases"
SHARED="$BASE/shared"
COMPOSE_FILE="$SHARED/docker-compose.prod.yml"
ENV_FILE="$SHARED/localmind.conf"
KEEP=3

log() { printf '[%s] %s\n' "$(date '+%F %T')" "$*"; }
die() { log "ERROR: $*" >&2; exit 1; }

release="${1:-}"
[[ -n "$release" ]] || die "用法: deploy.sh <release-id>"
[[ -d "$RELEASES/$release" ]] || die "release 目录不存在: $RELEASES/$release"
[[ -f "$RELEASES/$release/app.jar" ]] || die "release 缺少 app.jar"
[[ -f "$RELEASES/$release/www/index.html" ]] || die "release 缺少 www/index.html"
[[ -f "$COMPOSE_FILE" ]] || die "缺少 $COMPOSE_FILE"
[[ -f "$ENV_FILE" ]] || die "缺少 $ENV_FILE"

previous=""
if [[ -L "$BASE/current" ]]; then
  previous="$(basename "$(readlink -f "$BASE/current")")"
fi

switch_to() {
  ln -sfn "$RELEASES/$1" "$BASE/current"
}

wait_healthy() {
  local i
  for i in $(seq 1 40); do
    if curl -fsS --max-time 3 http://127.0.0.1:18081/actuator/health 2>/dev/null | grep -q '"status":"UP"'; then
      return 0
    fi
    sleep 3
  done
  return 1
}

log "切换 current -> $release"
switch_to "$release"

log "重建并启动 app 容器"
docker compose -p localmind --env-file "$ENV_FILE" -f "$COMPOSE_FILE" up -d --force-recreate app

log "等待应用健康检查（最多 120 秒）"
if ! wait_healthy; then
  log "健康检查失败，最近 80 行应用日志："
  docker logs --tail 80 localmind-app || true
  if [[ -n "$previous" && "$previous" != "$release" ]]; then
    log "自动回滚 -> $previous"
    switch_to "$previous"
    docker compose -p localmind --env-file "$ENV_FILE" -f "$COMPOSE_FILE" up -d --force-recreate app || true
  fi
  exit 1
fi

log "发布成功: $release"

# 清理旧版本：只保留最近 KEEP 个 release 目录
mapfile -t all < <(ls -1t "$RELEASES" 2>/dev/null || true)
current="$(basename "$(readlink -f "$BASE/current")")"
for ((i=KEEP; i<${#all[@]}; i++)); do
  old="${all[$i]}"
  [[ -z "$old" || "$old" == "$current" ]] && continue
  log "清理旧版本: $old"
  rm -rf "${RELEASES:?}/$old" || true
done
