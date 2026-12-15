#!/usr/bin/env bash
# MySQL 容器首次初始化时按固定顺序导入 ctrip 库结构与示例数据。
# 只在数据卷为空（首次创建）时执行；重建方式：docker compose down -v 后再 up。
# 注意：官方镜像对无执行权限的 .sh 采用 source 方式运行，结尾必须恢复 shell 选项。
set -eo pipefail

files=(
  ctrip_user.sql
  ctrip_content.sql
  ctrip_itinerary.sql
  ctrip_blindbox.sql
  ctrip_admin.sql
  ctrip_p3_compliance.sql
  ctrip_blindbox_import.sql
  ctrip_optimistic_lock.sql
  ctrip_flash_sale_unique.sql
  ctrip_blindbox_open_outbox.sql
  ctrip_user_demo_data.sql
  ctrip_content_demo_data.sql
  ctrip_itinerary_demo_data.sql
  ctrip_blindbox_demo_data.sql
  ctrip_admin_seed.sql
)

for f in "${files[@]}"; do
  echo "[init-sql] import $f"
  # 容器内 LANG 为空时客户端默认 latin1，会把 UTF-8 脚本双重编码；必须显式指定 utf8mb4。
  mysql --protocol=socket -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 ctrip < "/init-sql/$f"
done

echo "[init-sql] done"
set +eo pipefail
