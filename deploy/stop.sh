#!/usr/bin/env bash
# 停止本地部署演练：先停 nginx，再停 8081 上的后端进程。见 deploy/DEPLOYMENT.md。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUN_DIR="$ROOT/deploy/run"

echo "==> 停止 nginx"
bash "$ROOT/deploy/nginx/stop-nginx.sh" || true

echo "==> 停止后端 8081"
PID=""
if [ -f "$RUN_DIR/backend.pid" ]; then
    PID="$(cat "$RUN_DIR/backend.pid" 2>/dev/null || true)"
    # pid 文件过期（进程已退出或 PID 被复用）时丢弃
    if [ -n "$PID" ] && ! kill -0 "$PID" 2>/dev/null; then
        PID=""
    fi
fi
if [ -z "$PID" ] && command -v ss >/dev/null 2>&1; then
    PID="$(ss -ltnpH 'sport = :8081' 2>/dev/null | grep -oE 'pid=[0-9]+' | head -1 | cut -d= -f2 || true)"
fi
if [ -z "$PID" ] && command -v pgrep >/dev/null 2>&1; then
    PID="$(pgrep -f 'backend-[0-9.]*-SNAPSHOT\.jar' | head -1 || true)"
fi

if [ -n "$PID" ]; then
    kill "$PID" 2>/dev/null || true
    for _ in $(seq 1 10); do
        kill -0 "$PID" 2>/dev/null || break
        sleep 1
    done
    if kill -0 "$PID" 2>/dev/null; then
        kill -9 "$PID" 2>/dev/null || true
    fi
    rm -f "$RUN_DIR/backend.pid"
    echo "已停止 PID $PID"
else
    echo "8081 未在监听"
fi
