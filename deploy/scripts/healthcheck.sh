#!/usr/bin/env bash
# LocalMind 健康检查与资源概览（在服务器上执行）
set -uo pipefail

echo "== 应用健康 =="
curl -fsS --max-time 5 http://127.0.0.1:18081/actuator/health; echo
echo "== Nginx（本机 18080）=="
curl -fsS -o /dev/null -w "HTTP %{http_code}，耗时 %{time_total}s\n" --max-time 5 http://127.0.0.1:18080/
echo "== 容器 =="
docker ps -a --filter 'name=^localmind-' --format 'table {{.Names}}\t{{.Status}}\t{{.Ports}}'
echo "== 内存 / 磁盘 =="
free -m | head -2
df -h / | tail -1
echo "== 容器资源 =="
docker stats --no-stream --format 'table {{.Name}}\t{{.MemUsage}}\t{{.MemPerc}}' $(docker ps -q --filter 'name=^localmind-') 2>/dev/null || true
