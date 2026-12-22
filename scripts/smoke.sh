#!/usr/bin/env bash
#
# LocalMind 跨平台冒烟测试（CI / Linux / macOS 用）。
#
# 覆盖：/actuator/health -> /api/system/info -> /api/v1/shops
#       -> 管理员登录 -> 带 token 的 /api/v1/admin/merchants。
# 任一步失败会打印响应体并以非 0 退出。
#
# 依赖：bash、curl、python3（只用于解析 JSON，不依赖 jq）。
# 用法：
#   bash scripts/smoke.sh [BASE_URL] [MAX_WAIT_SECONDS]
#   BASE_URL=http://127.0.0.1:18080 MAX_WAIT=180 bash scripts/smoke.sh

set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:18080}"
MAX_WAIT="${MAX_WAIT:-120}"

# 位置参数优先于环境变量，方便 CI 直接传地址。
BASE_URL="${1:-$BASE_URL}"
MAX_WAIT="${2:-$MAX_WAIT}"
BASE_URL="${BASE_URL%/}"

# 管理员凭据没有默认值：由调用方通过环境变量 SEED_ADMIN_PHONE / SEED_ADMIN_PASSWORD 提供。
ADMIN_PHONE="${SEED_ADMIN_PHONE:-}"
ADMIN_PASSWORD="${SEED_ADMIN_PASSWORD:-}"

if [[ -z "$ADMIN_PHONE" || -z "$ADMIN_PASSWORD" ]]; then
    echo "[FAIL] 缺少管理员凭据：请设置环境变量 SEED_ADMIN_PHONE 和 SEED_ADMIN_PASSWORD" >&2
    exit 2
fi

if ! [[ "$MAX_WAIT" =~ ^[0-9]+$ ]]; then
    echo "[FAIL] MAX_WAIT 必须是正整数秒数，当前：$MAX_WAIT" >&2
    exit 2
fi

for bin in curl python3; do
    if ! command -v "$bin" >/dev/null 2>&1; then
        echo "[FAIL] 缺少命令：$bin" >&2
        exit 2
    fi
done

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

pass() {
    echo "[PASS] $1${2:+ -> $2}"
}

# 失败时把响应体打到日志里，CI 上可直接定位。
fail() {
    local name="$1"
    local detail="$2"
    local body="${3:-}"

    echo "[FAIL] ${name} -> ${detail}" >&2
    if [[ -n "$body" && -f "$body" ]]; then
        echo "----- response body (${name}) -----" >&2
        # 截断，避免 HTML 错误页或大 JSON 把 CI 日志刷爆。
        head -c 4096 "$body" >&2 || true
        echo "" >&2
        echo "------------------------------------" >&2
    fi
    echo "SMOKE FAIL" >&2
    exit 1
}

# 发请求并只把 HTTP 状态码写到 stdout，响应体写文件。
# 参数：METHOD URL OUTFILE [TOKEN] [BODY_FILE]
request() {
    local method="$1"
    local url="$2"
    local out="$3"
    local token="${4:-}"
    local body="${5:-}"
    local args=(-sS --connect-timeout 5 --max-time 30 -X "$method" -o "$out" -w '%{http_code}')

    if [[ -n "$token" ]]; then
        args+=(-H "Authorization: Bearer ${token}")
    fi
    if [[ -n "$body" ]]; then
        args+=(-H "Content-Type: application/json" --data-binary "@${body}")
    fi

    curl "${args[@]}" "$url"
}

# 从 JSON 文件取字段（点号分隔的路径）；缺失时输出空串。
json_get() {
    local file="$1"
    local path="$2"
    python3 - "$file" "$path" <<'PY' 2>/dev/null || true
import json
import sys

with open(sys.argv[1], encoding="utf-8") as fh:
    value = json.load(fh)

for key in sys.argv[2].split("."):
    if not isinstance(value, dict) or key not in value:
        value = ""
        break
    value = value[key]

if value is None:
    value = ""
print(value)
PY
}

# 断言 code=0；返回 0/1，调用方负责打印响应。
json_code_is_zero() {
    python3 - "$1" <<'PY' 2>/dev/null
import json
import sys

with open(sys.argv[1], encoding="utf-8") as fh:
    data = json.load(fh)
sys.exit(0 if data.get("code") == 0 else 1)
PY
}

echo ""
echo "LocalMind smoke test -> ${BASE_URL} (max wait ${MAX_WAIT}s)"
echo ""

# ---------------------------------------------------------------- 1. health
health_file="${TMP_DIR}/health.json"
deadline=$(( $(date +%s) + MAX_WAIT ))
health_up="false"

while :; do
    : > "$health_file"
    if curl -fsS --connect-timeout 3 --max-time 5 -o "$health_file" \
        "${BASE_URL}/actuator/health" 2>/dev/null; then
        if [[ "$(json_get "$health_file" status)" == "UP" ]]; then
            health_up="true"
            break
        fi
    fi

    if (( $(date +%s) >= deadline )); then
        break
    fi
    sleep 3
done

if [[ "$health_up" != "true" ]]; then
    fail "actuator/health" "等待 ${MAX_WAIT}s 仍未返回 status=UP" "$health_file"
fi
pass "actuator/health" "status=UP"

# ----------------------------------------------------------- 2. system-info
system_file="${TMP_DIR}/system-info.json"
if ! status="$(request GET "${BASE_URL}/api/system/info" "$system_file")"; then
    fail "system-info" "curl 请求失败" "$system_file"
fi
if [[ "$status" != "200" ]]; then
    fail "system-info" "HTTP ${status}" "$system_file"
fi
if ! grep -q '"version"' "$system_file"; then
    fail "system-info" "响应缺少 version 字段" "$system_file"
fi
pass "system-info" "HTTP 200，含 version"

# --------------------------------------------------------- 3. public shops
shops_file="${TMP_DIR}/shops.json"
if ! status="$(request GET "${BASE_URL}/api/v1/shops?page=1&size=5" "$shops_file")"; then
    fail "public-shops" "curl 请求失败" "$shops_file"
fi
if [[ "$status" != "200" ]]; then
    fail "public-shops" "HTTP ${status}" "$shops_file"
fi
if ! grep -q '"records"' "$shops_file"; then
    fail "public-shops" "响应缺少 records 字段" "$shops_file"
fi
pass "public-shops" "HTTP 200，含 records"

# ------------------------------------------------------------ 4. admin login
# DataInitializer 是 ApplicationRunner：health 变 UP 时种子数据可能还在写，
# 因此这里对登录做短暂重试（只在失败时重试，成功一次即结束）。
login_body="${TMP_DIR}/login.json"
login_file="${TMP_DIR}/login-response.json"
printf '%s' "{\"phone\":\"${ADMIN_PHONE}\",\"password\":\"${ADMIN_PASSWORD}\"}" > "$login_body"

token=""
login_deadline=$(( $(date +%s) + 30 ))
while :; do
    : > "$login_file"
    status="$(request POST "${BASE_URL}/api/v1/auth/login" "$login_file" "" "$login_body" || true)"
    if [[ "$status" == "200" ]] && json_code_is_zero "$login_file"; then
        token="$(json_get "$login_file" data.accessToken)"
        if [[ -n "$token" ]]; then
            break
        fi
    fi

    if (( $(date +%s) >= login_deadline )); then
        break
    fi
    sleep 2
done

if [[ -z "$token" ]]; then
    fail "admin-login" "30s 内未拿到 accessToken（HTTP ${status:-000}）" "$login_file"
fi
pass "admin-login" "已获取 accessToken（长度 ${#token}）"

# --------------------------------------------------- 5. admin merchants list
merchants_file="${TMP_DIR}/admin-merchants.json"
if ! status="$(request GET "${BASE_URL}/api/v1/admin/merchants?page=1&size=5" \
    "$merchants_file" "$token")"; then
    fail "admin-merchants" "curl 请求失败" "$merchants_file"
fi
if [[ "$status" != "200" ]]; then
    fail "admin-merchants" "HTTP ${status}" "$merchants_file"
fi
if ! json_code_is_zero "$merchants_file"; then
    fail "admin-merchants" "业务 code 非 0" "$merchants_file"
fi
pass "admin-merchants" "HTTP 200，code=0"

echo ""
echo "SMOKE PASS"
