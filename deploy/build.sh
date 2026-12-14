#!/usr/bin/env bash
# 构建部署产物：后端 jar + 前端 dist。见 deploy/DEPLOYMENT.md。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# JDK：优先 JAVA_HOME，其次 PATH 里的 java；都没有直接报错，不做猜测
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVA_HOME="$(cd "$JAVA_HOME" && pwd)"
elif command -v java >/dev/null 2>&1; then
    JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
else
    echo "错误：未找到 java。安装 JDK 25 后重试（见 INSTALL.md 第 1 节）。" >&2
    exit 1
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

echo "==> 使用 JDK：$JAVA_HOME"
echo "==> 打包后端"
cd "$ROOT/ctrip-backend"
./mvnw -q -DskipTests package

echo "==> 构建前端"
cd "$ROOT/ctrip-frontend"
npm ci
npm run build

shopt -s nullglob
jars=("$ROOT"/ctrip-backend/target/backend-*.jar)
if [ ${#jars[@]} -eq 0 ]; then
    echo "错误：未生成 ctrip-backend/target/backend-*.jar" >&2
    exit 1
fi

echo "==> 构建完成"
echo "jar : ${jars[0]}"
echo "dist: $ROOT/ctrip-frontend/dist"
