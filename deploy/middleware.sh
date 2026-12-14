#!/usr/bin/env bash
# 本地开发中间件（MySQL / Redis / RabbitMQ）的 Docker Compose 包装脚本。
#
# 前提：
#   - 本机已安装 Docker Engine 与 Compose v2 插件（安装见 INSTALL.md 第 2 节）
#   - 仓库根目录有 .env（从 .env.example 复制并填写口令）
#
# 用法：
#   deploy/middleware.sh up            启动并显示状态
#   deploy/middleware.sh status        容器状态 + 端口可达性 + Docker 守护进程信息
#   deploy/middleware.sh ps            只看容器状态
#   deploy/middleware.sh logs [服务]   跟踪日志，默认全部服务
#   deploy/middleware.sh restart [服务]
#   deploy/middleware.sh down          停止，保留数据卷
#   deploy/middleware.sh reset [-y]    停止并清空数据卷（重建库时才用）

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="$ROOT/deploy/docker-compose.dev.yml"

die() { printf '错误：%s\n' "$*" >&2; exit 1; }
note() { printf '==> %s\n' "$*"; }

action="${1:-status}"
service="${2:-}"

# help 不依赖 Docker，先处理
if [ "$action" = "-h" ] || [ "$action" = "--help" ] || [ "$action" = "help" ]; then
    sed -n '3,15p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
    exit 0
fi

# ---- .env：优先仓库根目录，兼容旧位置 deploy/.env ----
ENV_FILE="$ROOT/.env"
if [ ! -f "$ENV_FILE" ] && [ -f "$ROOT/deploy/.env" ]; then
    ENV_FILE="$ROOT/deploy/.env"
    printf '提示：正在使用旧位置 %s，建议移到仓库根目录 .env\n' "$ENV_FILE" >&2
fi

# ---- 前置检查 ----
command -v docker >/dev/null 2>&1 \
    || die "未找到 docker。安装步骤见 INSTALL.md 第 2 节（apt 装 docker.io + docker-compose-v2）。"
docker compose version >/dev/null 2>&1 \
    || die "docker compose（Compose v2 插件）不可用，请安装 docker-compose-v2。"
docker info >/dev/null 2>&1 \
    || die "连不上 Docker 守护进程。确认服务已启动（sudo systemctl start docker），且当前用户在 docker 组里（见 INSTALL.md 第 2 节）。"

compose() {
    docker compose -f "$COMPOSE_FILE" --env-file "$ENV_FILE" "$@"
}

probe_port() {
    if (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; then
        echo "reachable"
    else
        echo "unreachable"
    fi
}

print_ports() {
    local port label ok
    while read -r port label; do
        ok="$(probe_port "$port")"
        printf '%-6s %-10s %s\n' "$port" "$label" "$ok"
    done <<'EOF'
3306   mysql
6379   redis
5672   rabbitmq
15672  mq-console
EOF
}

case "$action" in
    up)
        [ -f "$ENV_FILE" ] \
            || die "缺少 $ENV_FILE。先执行：cp .env.example .env，再填 MYSQL_ROOT_PASSWORD / DB_PASSWORD。"
        note "启动中间件容器"
        compose up -d
        compose ps
        ;;
    down)
        note "停止中间件容器（保留数据卷）"
        compose down
        ;;
    reset)
        if [ "$service" != "-y" ] && [ "$service" != "--yes" ]; then
            printf '将执行 docker compose down -v，删除 mysql-data / redis-data / rabbitmq-data 三个数据卷，库与队列数据全部丢失。\n输入 yes 继续：'
            read -r answer
            [ "$answer" = "yes" ] || die "已取消"
        fi
        note "停止中间件容器并删除数据卷"
        compose down -v
        ;;
    ps)
        compose ps
        ;;
    restart)
        if [ -n "$service" ]; then compose restart "$service"; else compose restart; fi
        ;;
    logs)
        if [ -n "$service" ]; then
            compose logs -f --tail 100 "$service"
        else
            compose logs -f --tail 100
        fi
        ;;
    status)
        compose ps
        echo "--- 端口可达性（127.0.0.1）---"
        print_ports
        echo "--- Docker 守护进程 ---"
        docker version --format 'client {{.Client.Version}} / server {{.Server.Version}}' 2>/dev/null \
            || echo "无法读取 Docker 版本"
        ;;
    *)
        die "未知动作：$action（可选 up | status | ps | logs | restart | down | reset）"
        ;;
esac
