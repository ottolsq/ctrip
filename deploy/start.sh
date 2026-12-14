#!/usr/bin/env bash
# 本地部署演练：后端 jar（8081）+ 用户态 nginx（8088）。见 deploy/DEPLOYMENT.md。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUN_DIR="$ROOT/deploy/run"
DIST="$ROOT/ctrip-frontend/dist"

# JDK：优先 JAVA_HOME，其次 PATH 里的 java
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVA_BIN="$JAVA_HOME/bin/java"
elif command -v java >/dev/null 2>&1; then
    JAVA_BIN="$(command -v java)"
else
    echo "错误：未找到 java。安装 JDK 25 后重试（见 INSTALL.md 第 1 节）。" >&2
    exit 1
fi

shopt -s nullglob
jars=("$ROOT"/ctrip-backend/target/backend-*.jar)
[ ${#jars[@]} -gt 0 ] || { echo "未找到 ctrip-backend/target/backend-*.jar，请先执行：bash deploy/build.sh" >&2; exit 1; }
JAR="${jars[0]}"
[ -d "$DIST" ] || { echo "未找到 ctrip-frontend/dist，请先执行：bash deploy/build.sh" >&2; exit 1; }

mkdir -p "$RUN_DIR"

if curl -sf "http://localhost:8081/api/v1/banners" >/dev/null 2>&1; then
    echo "==> 后端 8081 已在运行"
else
    echo "==> 启动后端 jar（8081）"
    # 上传目录为相对路径 uploads/images，必须从后端模块目录启动
    cd "$ROOT/ctrip-backend"
    nohup "$JAVA_BIN" -jar "$JAR" --server.port=8081 \
        > "$RUN_DIR/backend.log" 2>&1 &
    echo "$!" > "$RUN_DIR/backend.pid"
fi

for _ in $(seq 1 60); do
    if curl -sf "http://localhost:8081/api/v1/banners" >/dev/null 2>&1; then
        break
    fi
    sleep 1
done
if ! curl -sf "http://localhost:8081/api/v1/banners" >/dev/null 2>&1; then
    echo "后端启动失败，日志：$RUN_DIR/backend.log" >&2
    tail -30 "$RUN_DIR/backend.log" >&2 || true
    exit 1
fi

echo "==> 启动 nginx（8088，用户态，无需 sudo）"
bash "$ROOT/deploy/nginx/start-nginx.sh" "$DIST"

for _ in $(seq 1 20); do
    if curl -sf "http://localhost:8088/" >/dev/null 2>&1; then
        break
    fi
    sleep 1
done
if ! curl -sf "http://localhost:8088/" >/dev/null 2>&1 \
    || ! curl -sf "http://localhost:8088/api/v1/banners" >/dev/null 2>&1; then
    echo "nginx 启动失败或 /api 代理不可用" >&2
    exit 1
fi

echo "==> 部署完成"
echo "前端: http://localhost:8088/"
echo "接口: http://localhost:8088/api/v1"
echo "后端: http://localhost:8081/"
