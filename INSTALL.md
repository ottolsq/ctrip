# 安装与本地运行

> 适用环境：Ubuntu 24.04（Linux x86_64），本地开发与演示。CI 不覆盖本文步骤，命令都是手工执行。

## 1. 组件版本与安装

| 组件 | 版本 | 运行方式 |
|---|---|---|
| JDK | OpenJDK 25（Ubuntu 源 25.0.5 LTS）或 Temurin 25 | 本机安装 |
| Node.js | 24 或更高（Vite 6 要求 ≥18） | 本机安装 |
| Docker Engine | 29.x | 本机安装 |
| Docker Compose | v2（2.40+） | 随 `docker-compose-v2` 安装 |
| MySQL | 8.4.13 | 容器 `mysql:8.4.13` |
| Redis | 8.10.3 | 容器 `redis:8.10.3` |
| RabbitMQ | 4.4.1（management 镜像） | 容器 `rabbitmq:4.4.1-management` |
| Maven | Maven Wrapper（3.9.14） | 项目自带，无需另装 |

```bash
sudo apt update
sudo apt install -y docker.io docker-compose-v2 openjdk-25-jdk
sudo systemctl enable --now docker
sudo usermod -aG docker "$USER"    # 重新登录（或重开终端）后生效，之后 docker 不必加 sudo

java -version                      # 期望 openjdk 25.x
docker compose version             # 期望 v2.x
node -v                            # 期望 v24 或更高
```

- 已经在用 NodeSource 装 Node 的机器，`npm` 随 `nodejs` 一起装上，不必再用 apt 的旧版本。
- `usermod -aG docker` 只对新进程生效：改完要重新登录，否则 `docker` 命令报 `permission denied ... /var/run/docker.sock`。
- 中间件版本以 `deploy/docker-compose.dev.yml` 的镜像 tag 为准；升级组件时改 tag 并同步本节表格。

拉镜像依赖可用的 registry 镜像源。部分网络下 Docker Hub 域名解析被污染，`docker pull` 会报 `dial tcp ... i/o timeout`；此时在 `/etc/docker/daemon.json` 里配置 `registry-mirrors` 后重启引擎：

```bash
sudo mkdir -p /etc/docker
sudo tee /etc/docker/daemon.json >/dev/null <<'JSON'
{ "registry-mirrors": ["https://<镜像加速地址>"] }
JSON
sudo systemctl restart docker
```

镜像源只影响拉取路径，不改变镜像名。

没有 sudo 改不了 `daemon.json` 时，也可以直接从镜像站拉取再改回官方 tag，compose 会优先用本地镜像：

```bash
for img in mysql:8.4.13 redis:8.10.3 rabbitmq:4.4.1-management; do
  docker pull "mirror.ccs.tencentyun.com/library/$img"      # 换成你所在网络可用的镜像站
  docker tag  "mirror.ccs.tencentyun.com/library/$img" "$img"
done
```

`docker compose up` 只在本地缺镜像时才去 `docker.io` 拉取，打完本地 tag 就不会再连 Docker Hub。

## 2. 启动与停止中间件

首次启动前准备仓库根目录的 `.env`（已加入 `.gitignore`）：从根目录 `.env.example` 复制，填入 `MYSQL_ROOT_PASSWORD` 与 `DB_PASSWORD`（取同一口令，否则后端连不上）。中间件脚本和后端读同一份文件；变量清单见第 5 节末尾。旧位置 `deploy/.env` 仍被 `deploy/middleware.sh` 识别并提示迁移，但后端只读根目录这份。

```bash
./deploy/middleware.sh up          # 启动，随后打印容器状态
./deploy/middleware.sh status      # 容器状态 + 端口可达性 + Docker 版本
./deploy/middleware.sh logs mysql  # 跟踪某个服务日志
./deploy/middleware.sh down        # 停止，保留数据卷
./deploy/middleware.sh reset       # 停止并清空数据卷（重建库时才用，需输入 yes 确认）
```

脚本会自动带上仓库根目录 `.env`，并做三项前置检查（docker 是否存在、Compose v2 是否可用、守护进程是否连得上）。也可以直接调 docker compose：

```bash
# 根目录 .env 不在 deploy/ 下，手动调用要显式指定
cd deploy
docker compose -f docker-compose.dev.yml --env-file ../.env up -d      # 启动
docker compose -f docker-compose.dev.yml --env-file ../.env ps         # 状态（healthy 才算就绪）
docker compose -f docker-compose.dev.yml --env-file ../.env logs -f mysql   # 初始化日志
docker compose -f docker-compose.dev.yml --env-file ../.env down       # 停止，保留数据卷
docker compose -f docker-compose.dev.yml --env-file ../.env down -v    # 停止并清空数据（重建库时才用）
```

- 端口冲突先查占用：`ss -ltnp | grep -E ':(3306|6379|5672|15672)'`。若此前用 apt 装过 MySQL、Redis、RabbitMQ，先 `sudo systemctl disable --now mysql redis-server rabbitmq-server`，否则容器启动报 `address already in use`。
- 首次 `up` 时 MySQL 容器会等数据卷初始化完成后重启一次，属正常现象；`docker compose ps` 显示 `healthy` 才算就绪。
- 内存小于 4GB 的机器同时跑三个容器 + 后端 + Vite 会吃紧，可在 `docker-compose.dev.yml` 的 mysql 服务里加 `--innodb-buffer-pool-size=128M` 之类参数。

## 3. 数据库

建库与导入由 MySQL 容器在**数据卷首次初始化**时自动完成：`deploy/docker/mysql-init.sh` 按固定顺序导入 `ctrip-backend/docs/SQL` 下 15 个脚本。数据卷已存在时不会重复执行；要重建库用 `./deploy/middleware.sh reset` 后再 `up`。

初始化脚本的 `mysql` 调用固定使用 `utf8mb4`（2026-12 修复）：容器内 `LANG` 为空时客户端默认 `latin1`，会把 UTF-8 的种子 SQL 双重编码成乱码。该设置只对**首次初始化**生效；已有数据卷里的历史乱码不会自动修复，需要按下面「只重建 MySQL 数据卷」重导。

需要往已有的 MySQL 实例手工导入时（仓库根目录执行）：

```bash
export MYSQL_USER=<本地账号>          # 口令由 -p 交互输入
cd ctrip-backend/docs/SQL
for f in ctrip_user.sql ctrip_content.sql ctrip_itinerary.sql ctrip_blindbox.sql \
         ctrip_admin.sql ctrip_p3_compliance.sql ctrip_blindbox_import.sql \
         ctrip_optimistic_lock.sql ctrip_flash_sale_unique.sql \
         ctrip_blindbox_open_outbox.sql \
         ctrip_user_demo_data.sql ctrip_content_demo_data.sql \
         ctrip_itinerary_demo_data.sql ctrip_blindbox_demo_data.sql \
         ctrip_admin_seed.sql; do
  mysql -h 127.0.0.1 -u "$MYSQL_USER" -p ctrip < "$f" || exit 1
done
```

- 库名 `ctrip`，字符集 `utf8mb4`，导入后共 19 张表。
- `ctrip_admin.sql`、`ctrip_blindbox_import.sql`、`ctrip_optimistic_lock.sql`、`ctrip_flash_sale_unique.sql` 是一次性脚本，重复执行会报列/索引已存在。
- `ctrip_p3_compliance.sql` 使用 `CREATE TABLE IF NOT EXISTS`，可重复执行。
- 示例数据含 5 个用户、5 个目的地、6 篇攻略、8 条行程、5 个盲盒模板；`ctrip_admin_seed.sql` 提供 `ADMIN` 与 `CONTENT_OPERATOR` 种子账号，账号口令自行在本地设定，不要写进任何文档或命令。
- 连接串需要 `useSSL=false&allowPublicKeyRetrieval=true`：MySQL 8 默认 `caching_sha2_password`，非 SSL 连接需允许公钥检索（仅开发环境）。

### 只重建 MySQL 数据卷（保留 Redis / RabbitMQ）

`./deploy/middleware.sh reset` 会同时删除 MySQL、Redis、RabbitMQ 三个数据卷。只想重导演示库时按下面执行（会清空 MySQL 里的用户、订单等数据，表与演示数据由脚本重新导入）：

```bash
# 整段保存为脚本执行（bash temp/reseed-mysql.sh）。任一检查失败即以非零退出，不会继续删除。
SKIP_BACKUP=0   # 确认不需要备份时改成 1

# 1) 备份（建议执行；输出放 temp/，已在 .gitignore 中）
mkdir -p temp
MYSQL_CONTAINER=$(docker compose -f deploy/docker-compose.dev.yml --env-file .env ps -aq mysql)
[ -n "$MYSQL_CONTAINER" ] || { echo "找不到 MySQL 容器（含已停止），中止"; exit 1; }

if [ "$SKIP_BACKUP" = "1" ]; then
  echo "已声明跳过备份"
else
  [ "$(docker inspect -f '{{.State.Running}}' "$MYSQL_CONTAINER")" = "true" ] \
    || { echo "备份需要 MySQL 运行中，先执行 ./deploy/middleware.sh up"; exit 1; }
  if ! docker exec "$MYSQL_CONTAINER" sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 ctrip' > temp/ctrip-backup.sql; then
    echo "备份失败，中止（未删除数据卷）"; exit 1
  fi
  [ -s temp/ctrip-backup.sql ] || { echo "备份为空，中止"; exit 1; }
fi

# 2) 解析同一个 Compose 项目实际使用的卷名，并核对容器挂载的就是它
MYSQL_VOLUME=$(docker compose -f deploy/docker-compose.dev.yml --env-file .env config --format json \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["volumes"]["mysql-data"]["name"])') \
  || { echo "无法解析卷名，中止"; exit 1; }
[ -n "$MYSQL_VOLUME" ] || { echo "卷名为空，中止"; exit 1; }
MOUNTED=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/var/lib/mysql"}}{{.Name}}{{end}}{{end}}' "$MYSQL_CONTAINER")
[ "$MOUNTED" = "$MYSQL_VOLUME" ] || { echo "容器挂载($MOUNTED)与待删卷($MYSQL_VOLUME)不一致，中止"; exit 1; }

# 3) 只停并删除 MySQL 容器与数据卷
docker compose -f deploy/docker-compose.dev.yml --env-file .env stop mysql
docker compose -f deploy/docker-compose.dev.yml --env-file .env rm -f mysql
docker volume rm "$MYSQL_VOLUME"

# 4) 重新初始化（空卷会重跑 mysql-init.sh 导入 15 个脚本）
docker compose -f deploy/docker-compose.dev.yml --env-file .env up -d mysql
```

重建后 `docker compose ... ps` 显示 `healthy`、日志出现 `[init-sql] done` 才表示导入完成。

## 4. Redis 与 RabbitMQ

- Redis：`localhost:6379`，开发环境无密码，`protected-mode no`、`appendonly yes`，数据在命名卷 `redis-data`。
- RabbitMQ：AMQP `localhost:5672`，控制台 `http://localhost:15672`，开发环境账号 `guest` / `guest`（本地默认值，非生产凭据）。
  - 配置来自 `deploy/docker/rabbitmq.conf`：`listeners.tcp.default = 5672`、`management.tcp.port = 15672`、`loopback_users.guest = false`。
  - 账号由 `deploy/docker/rabbitmq-entrypoint.sh` 在容器启动时从根目录 `.env` 的 `RABBITMQ_USERNAME`/`RABBITMQ_PASSWORD` 写入 `conf.d`，与后端同源。
  - 管理命令用 `docker exec ctrip-rabbitmq rabbitmqctl status`，不要用宿主机的 `rabbitmqctl`。
  - 数据在命名卷 `rabbitmq-data`。

## 5. 启动应用

```bash
# 后端（仓库根目录，默认 8080）
cd ctrip-backend
./mvnw -v
./mvnw spring-boot:run
```

```bash
# 前端（另开终端，仓库根目录）
cd ctrip-frontend
npm install
npm run dev
```

开发入口 `http://localhost:3000`（端口以 Vite 输出为准），`/api` 与 `/uploads` 转发到 `8080`。

AI 方案生成走 OpenAI 兼容接口（默认 DeepSeek `deepseek-chat`），配置写在根目录 `.env`：

| 变量 | 默认值 | 说明 |
|---|---|---|
| `AI_BASE_URL` | `https://api.deepseek.com` | OpenAI 兼容端点；OpenAI 官方要带 `/v1`（`https://api.openai.com/v1`） |
| `AI_MODEL` | `deepseek-chat` | 对话模型名，按厂商文档填 |
| `AI_API_KEY` | 空 | 未配置时开盒回退 mock 方案，接口不报错，日志有回退记录 |
| `AI_TIMEOUT_MS` | `60000` | 读超时（毫秒） |
| `AI_MAX_TOKENS` | `8192` | 单次回复最大 token；会输出 reasoning_content 的模型与正式回答共享这份预算，给小了会把 JSON 截断 |
| `AI_FALLBACK_ENABLED` | `true` | AI 失败时是否回退 mock |

换厂商只改这几行：通义兼容模式 `https://dashscope.aliyuncs.com/compatible-mode/v1`、Kimi `https://api.moonshot.cn/v1`、OpenAI `https://api.openai.com/v1`。推理模型（o1/o3/gpt-5 系列）不接受 `temperature`、要求 `max_completion_tokens`，当前实现不兼容，请用 `gpt-4.1`、`gpt-4o` 这类对话模型。使用 `deepseek-flash` 这类会输出 `reasoning_content` 的模型时，推理过程与正式回答共享 `AI_MAX_TOKENS` 预算，出现「AI 输出被截断」就调大它。

同一份 `.env` 里还有 `MYSQL_ROOT_PASSWORD`、`DB_USERNAME`、`DB_PASSWORD`、`REDIS_HOST`、`REDIS_PORT`、`RABBITMQ_USERNAME`、`RABBITMQ_PASSWORD`、`JWT_SECRET`，未设置的项回落到 `application.properties` 的本地默认值。`RABBITMQ_USERNAME`/`PASSWORD` 同时用于 Broker 与后端：中间件脚本把它们传给容器，容器启动时写入 `conf.d` 建默认账号；这对值只在首次创建数据卷时生效，已有 `rabbitmq-data` 卷改配置不会改账号，需 `reset` 重建卷或进容器用 `rabbitmqctl`。进程环境变量优先级高于 `.env`，两者都不必提交；改动后需重启后端才生效。

- 页面能开但列表加载失败：先确认开发后端在 `8080`，只有部署演练后端 `8081` 不够。
- 不要同时运行共用同一套 RabbitMQ 队列的两个后端实例，也不要把 Vite 暴露到公网。

## 6. 部署演练

`bash deploy/build.sh` → `bash deploy/start.sh`，后端跑在 `8081`、用户态 nginx 跑在 `8088`（下载 nginx 包解包到 `~/.local`，不需要 sudo）。完整步骤见 [deploy/DEPLOYMENT.md](deploy/DEPLOYMENT.md)。

## 7. 依赖下载排障

- **Maven 中央仓库慢或超时**（`wget: Failed to fetch ...apache-maven-3.9.14-bin.zip`、依赖卡住不动）：国内直连 `repo.maven.apache.org` 常常只有几百 KB/s 甚至断流。在 `~/.m2/settings.xml` 里配镜像（实测腾讯云镜像 18MB/s，直连 238KB/s）：

  ```xml
  <settings>
    <mirrors>
      <mirror>
        <id>tencent-cloud</id>
        <url>https://mirrors.cloud.tencent.com/nexus/repository/maven-public/</url>
        <mirrorOf>central</mirrorOf>
      </mirror>
    </mirrors>
  </settings>
  ```

  Wrapper 自己下载 Maven 发行包同样走这里：`MVNW_REPOURL=https://mirrors.cloud.tencent.com/nexus/repository/maven-public ./mvnw test`。
- **不要**把本机的镜像地址、缓存路径写进仓库配置：`pom.xml`、`mvnw` 保持走官方源，镜像只放本机 `~/.m2/settings.xml`。
- **npm 慢**：`npm config set registry https://registry.npmmirror.com`（写进本机 `~/.npmrc`，不要提交）。
- **docker 命令报 permission denied**：当前用户不在 `docker` 组，或加组后没重新登录，见第 1 节。

## 8. 验证

| 范围 | 命令 |
|---|---|
| 后端单元/集成测试 | `cd ctrip-backend && ./mvnw test` |
| 前端业务规则 | `cd ctrip-frontend && npm run test` |
| 前端构建 | `cd ctrip-frontend && npm run build` |
| API 级 E2E | `python3 ctrip-backend/scripts/run_all_e2e.py`（需开发后端在 8080） |
| 单阶段 E2E | `python3 ctrip-backend/scripts/e2e_p0.py`、`e2e_admin_p11.py` … `e2e_admin_p3.py` |
| 秒杀并发 | `python3 ctrip-backend/scripts/stress_blindbox.py`（仅隔离 QA 后端与独立库/vhost/Redis DB） |

E2E 会累积测试用户与订单，跑完用 `cleanup_e2e.py` 清理；脚本逐个核对清理响应，有失败时打印 `CLEANUP FAIL` 明细并以非零退出码结束，看到 `CLEANUP PASS` 才表示清理干净。压测与秒杀失败回归必须在隔离环境跑，不要指向演示库。

Python 用系统自带的 3.12 即可，E2E 脚本只用标准库（`urllib`），没有 pip 依赖。

> **后端测试不是自包含的**：`CtripApplicationTests`、`ObjectMapperConfigTest`、`CacheServiceTest`、`BloomFilterTest`、`FlashSaleServiceTest` 会连 `localhost:6379` 的 Redis，跑测试前先 `./deploy/middleware.sh up`（只想起 Redis：`docker compose -f deploy/docker-compose.dev.yml --env-file .env up -d redis`），否则这些用例报 `Unable to connect to Redis` / 上下文加载失败。MySQL 与 RabbitMQ 不需要，测试用 H2 替代。

## 9. 安全

- `application.properties` 只保留字段名与本地默认值，数据库口令、RabbitMQ 账号、JWT 签名密钥、AI key 通过仓库根目录 `.env`（不入库）或环境变量注入。
- 文档（含示例、截图、历史记录）不写任何具体口令、密钥、Token、验证码、个人联系方式或含用户名的本机路径；保留字段名，用占位符或环境变量名。
- Redis 无密码、`protected-mode no` 仅限本机开发；任何对外暴露前必须改掉。
- 把用户加进 `docker` 组等于给该用户 root 权限；`chmod 666 /var/run/docker.sock` 等于对所有人开放，只允许在一次性开发机上临时使用。
