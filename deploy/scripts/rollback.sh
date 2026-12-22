#!/usr/bin/env bash
# 回滚到上一个 release（保留当前版本目录，只切换软链并重建 app 容器）
# 用法: bash /opt/localmind/shared/rollback.sh
set -euo pipefail

BASE=/opt/localmind
RELEASES="$BASE/releases"

current="$(basename "$(readlink -f "$BASE/current")")"
mapfile -t all < <(ls -1t "$RELEASES")
target=""
for r in "${all[@]}"; do
  if [[ "$r" != "$current" ]]; then target="$r"; break; fi
done
[[ -n "$target" ]] || { echo "没有可回滚的旧版本"; exit 1; }

echo "回滚: $current -> $target"
ln -sfn "$RELEASES/$target" "$BASE/current"
docker compose -p localmind --env-file "$BASE/shared/localmind.conf" -f "$BASE/shared/docker-compose.prod.yml" up -d --force-recreate app

for i in $(seq 1 40); do
  if curl -fsS --max-time 3 http://127.0.0.1:18081/actuator/health 2>/dev/null | grep -q '"status":"UP"'; then
    echo "回滚后健康检查通过（当前：$target）"
    exit 0
  fi
  sleep 3
done
echo "回滚后健康检查未通过" >&2
exit 1
