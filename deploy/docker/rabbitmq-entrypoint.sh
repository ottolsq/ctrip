#!/bin/sh
# RabbitMQ 容器启动前，把根目录 .env 里的账号写进 conf.d，保证 Broker 与后端同源。
#
# 为什么不直接用环境变量：RabbitMQ 4.x 官方镜像只保留了镜像内置的 conf.d 配置，
# 不再支持 3.x 的 RABBITMQ_DEFAULT_USER / RABBITMQ_DEFAULT_PASS 自动建号
# （4.4 的 docker-entrypoint.sh 只检查已废弃变量，见 docker-library/rabbitmq）。
# 因此这里生成一份 conf.d 配置，再交回官方 entrypoint 启动。
set -eu

user="${RABBITMQ_USERNAME:-guest}"
pass="${RABBITMQ_PASSWORD:-guest}"

mkdir -p /etc/rabbitmq/conf.d
printf 'default_user = %s\ndefault_pass = %s\n' "$user" "$pass" \
  > /etc/rabbitmq/conf.d/10-local-defaults.conf
chmod 644 /etc/rabbitmq/conf.d/10-local-defaults.conf

exec docker-entrypoint.sh rabbitmq-server
