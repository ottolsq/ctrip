# 部署试运行（本机 jar + 用户态 nginx）

> 仅用于本地部署演练/答辩演示，使用本地开发凭据（根目录 `.env` 覆盖 `application.properties` 的默认值），禁止直接用于公网。

## 布局

| 组件 | 位置 | 端口 |
|------|------|------|
| Spring Boot jar | 本机 JDK 25，`ctrip-backend/target/backend-*.jar` | 8081 |
| nginx（用户态，无需 sudo） | `~/.local/ctrip-nginx`（二进制），站点 `~/.local/state/ctrip-deploy` | 8088 |
| 前端静态文件 | `~/.local/state/ctrip-deploy/html`（来自 `ctrip-frontend/dist`） | 由 nginx 托管 |
| MySQL / Redis / RabbitMQ | 本机 Docker 容器，`deploy/docker-compose.dev.yml` | 3306 / 6379 / 5672 |

nginx 将 `/api/`、`/uploads/` 反代到 `127.0.0.1:8081`，其余路径走 SPA `index.html`。

RabbitMQ 的默认账号由 `deploy/docker/rabbitmq-entrypoint.sh` 在容器启动时从根目录 `.env` 的 `RABBITMQ_USERNAME`/`RABBITMQ_PASSWORD` 写入 `conf.d`，与后端读同一对值。这对值只在首次创建数据卷时生效：已有 `rabbitmq-data` 卷要改账号，需 `./deploy/middleware.sh reset` 重建卷，或进容器用 `rabbitmqctl` 手工处理。

## 前置条件

- 本机装了 JDK 25（`java -version` 能看到 25.x），`JAVA_HOME` 可选——脚本会先看它，再退回 `PATH` 里的 `java`。
- Node/npm、Maven Wrapper 可用。
- 能 `apt-get download`（首次会下载 nginx 1.24 的 deb 包，解包到 `~/.local`，不需要 sudo；要求 apt 列表已更新过）。
- 8081、8088 未被占用：`ss -ltnp | grep -E ':(8081|8088)'`。
- 仓库根目录有 `.env`（从 `.env.example` 复制，与 `./deploy/middleware.sh` 共用）；`start.sh` 会切到 `ctrip-backend` 目录启动 jar，因此读到的是 `../.env`。不配也能起，但用的是 `application.properties` 的本地默认值。
- 种子数据的字符集修复只对数据卷首次初始化生效；已有数据卷里的历史乱码不会因升级自动修复，需先停后端再整体重建数据卷，步骤见[安装与本地运行](../INSTALL.md)第 3 节「已有数据卷：重导演示库」。

## 构建

```bash
# 在仓库根目录执行
bash deploy/build.sh
```

产物：`ctrip-backend/target/backend-*.jar`、`ctrip-frontend/dist/`。构建脚本会先解析 `JAVA_HOME`（未设置时从 `PATH` 的 `java` 推导），再 `./mvnw -DskipTests package`、`npm ci`、`npm run build`。

## 启动

启动新版后端前，先在目标 MySQL 库应用 `ctrip-backend/docs/SQL/ctrip_blindbox_open_outbox.sql`；旧库和新库均需执行。
`blind_box_open_outbox` 存放待投递开盒请求，只有 RabbitMQ 确认并且消息可路由后才填写 `published_at`。
保留 `application.properties` 的 `spring.rabbitmq.publisher-confirm-type=correlated`、`spring.rabbitmq.publisher-returns=true` 和 `spring.rabbitmq.template.mandatory=true`，否则无法安全确认投递。
已有卡在 `PROCESSING` 且未记录的历史订单可由管理员重试；回滚应用版本时保留该表及未投递记录，待新版恢复后继续发送。

```bash
bash deploy/start.sh
```

成功后访问：

- 前端：<http://localhost:8088/>
- 接口：<http://localhost:8088/api/v1/banners>
- 后端直连：<http://localhost:8081/>

## 验证

```bash
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8088/
curl -s -o /dev/null -w "%{http_code}\n" http://localhost:8088/api/v1/banners
curl -s -o /dev/null -w "%{http_code}\n" \
  http://localhost:8088/uploads/images/0ad2d6a7-883e-450f-949e-f4cb68f59833.jpg
BASE_URL=http://127.0.0.1:8088/api/v1 python3 -I ctrip-backend/scripts/e2e_admin_p14.py
```

> Python/urllib 访问 `localhost` 时可能先尝试 IPv6 并等待约 20 秒再回退，
> 脚本/压测请显式使用 `127.0.0.1`；浏览器访问 `localhost` 不受影响。

## 停止

```bash
bash deploy/stop.sh
```

先停 nginx，再按 `deploy/run/backend.pid`（回退到 `ss -ltnp` 查 8081）停后端进程。

## 日志与排查

- 后端：`deploy/run/backend.log`；进程号在 `deploy/run/backend.pid`
- nginx：`~/.local/state/ctrip-deploy/logs/{access,error}.log`
- 8081 被占用：`ss -ltnp | grep 8081`，或先执行 `bash deploy/stop.sh`。
- nginx 未启动：执行 `bash deploy/nginx/setup-nginx.sh` 检查 deb 下载；确认 `~/.local/ctrip-nginx/usr/sbin/nginx -v` 可用。
- nginx 起不来且日志报 `bind() to 0.0.0.0:8088 failed`：端口已被别的进程占用，先查 `ss -ltnp | grep 8088`。
- 前端深链接 404：检查 nginx 配置中的 `try_files $uri $uri/ /index.html`。
