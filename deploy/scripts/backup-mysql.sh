#!/usr/bin/env bash
# LocalMind MySQL 每日备份（服务器 cron 调用）
# 备份到 /opt/localmind/backups/mysql/localmind-<时间>.sql.gz，保留最近 7 天
set -euo pipefail

BASE=/opt/localmind
ENV_FILE="$BASE/shared/localmind.conf"
BACKUP_DIR="$BASE/backups/mysql"
mkdir -p "$BACKUP_DIR"

# localmind.conf 中的密码均为脚本生成的字母数字值，可以直接 source
set -a
# shellcheck disable=SC1090
source "$ENV_FILE"
set +a

stamp="$(date +%Y%m%d-%H%M%S)"
file="$BACKUP_DIR/localmind-$stamp.sql.gz"

docker exec -e MYSQL_PWD="$MYSQL_ROOT_PASSWORD" localmind-mysql \
  mysqldump -uroot --single-transaction --quick --routines --triggers --databases localmind \
  | gzip > "$file.tmp"
mv "$file.tmp" "$file"

find "$BACKUP_DIR" -name 'localmind-*.sql.gz' -mtime +7 -delete
echo "$(date '+%F %T') backup ok: $file ($(du -h "$file" | cut -f1))"
